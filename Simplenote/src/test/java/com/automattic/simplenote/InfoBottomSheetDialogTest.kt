package com.automattic.simplenote

import android.view.View
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.RecyclerView
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteReference
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.viewmodels.InfoBottomSheetViewModel
import com.automattic.simplenote.viewmodels.ReferenceState
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.util.Calendar
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class InfoBottomSheetDialogTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private lateinit var defaultTimeZone: TimeZone

    @Before
    fun setUp() {
        defaultTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("GMT"))
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(defaultTimeZone)
    }

    @Test
    fun showPopulatesCountsDatesAndHidesSyncedWhenNotSynced() {
        ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false).use { scenario ->
            scenario.onActivity { activity ->
                val note = sampleNote()
                val dialog = InfoBottomSheetDialog()
                dialog.show(activity.supportFragmentManager, note)

                val shown = activity.supportFragmentManager.findFragmentByTag(InfoBottomSheetDialog.TAG)
                    as InfoBottomSheetDialog
                val view = shown.requireView()

                assertEquals("11", view.findViewById<TextView>(R.id.count_characters).text.toString())
                assertEquals("2", view.findViewById<TextView>(R.id.count_words).text.toString())
                assertEquals(
                    DateTimeUtils.getDateTextString(activity, note.creationDate),
                    view.findViewById<TextView>(R.id.date_time_created).text.toString(),
                )
                assertEquals(
                    DateTimeUtils.getDateTextString(activity, note.modificationDate),
                    view.findViewById<TextView>(R.id.date_time_modified).text.toString(),
                )
                assertEquals(View.GONE, view.findViewById<View>(R.id.date_time_synced_layout).visibility)
            }
        }
    }

    @Test
    fun referenceStateLoadedPopulatesAndEmptyHidesReferencesAndDismissClearsRequest() {
        ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false).use { scenario ->
            scenario.onActivity { activity ->
                val note = sampleNote()
                val dialog = InfoBottomSheetDialog()
                dialog.show(activity.supportFragmentManager, note)
                ScreenshotHarness.settle()

                val view = dialog.requireView()
                val referencesLayout = view.findViewById<View>(R.id.references_layout)
                val referencesList = view.findViewById<RecyclerView>(R.id.references)
                val requestId = ReflectionHelpers.getField<Long>(dialog, "referenceRequest")

                val viewModel = ViewModelProvider(activity)[InfoBottomSheetViewModel::class.java]
                val liveData = ReflectionHelpers.getField<androidx.lifecycle.MutableLiveData<ReferenceState>>(
                    viewModel,
                    "_referenceState",
                )

                val refs = listOf(
                    NoteReference(
                        key = "other-note",
                        title = "Linked Note",
                        date = calendarAt(2024, Calendar.MARCH, 1, 10, 0),
                        count = 2,
                    ),
                )
                // Stale request id is ignored.
                liveData.value = ReferenceState.Loaded(requestId + 99, "info-note-1", refs)
                assertEquals(View.GONE, referencesLayout.visibility)

                // Matching request id renders references.
                liveData.value = ReferenceState.Loaded(requestId, "info-note-1", refs)
                assertEquals(View.VISIBLE, referencesLayout.visibility)
                assertNotNull(referencesList.adapter)
                assertEquals(1, referencesList.adapter!!.itemCount)

                // Empty loaded state hides references and clears adapter.
                liveData.value = ReferenceState.Loaded(requestId, "info-note-1", emptyList())
                assertEquals(View.GONE, referencesLayout.visibility)
                assertNull(referencesList.adapter)

                dialog.dismissNow()
                assertNull(ReflectionHelpers.getField<String?>(dialog, "noteKey"))
            }
        }
    }

    @Test
    fun tappingReferenceRowDismissesSheetAndOpensLinkedNote() {
        ScreenshotHarness.launchSettled(TagsActivity::class.java, AppStyle.DEFAULT, darkMode = false).use { scenario ->
            scenario.onActivity { activity ->
                val note = sampleNote()
                val dialog = InfoBottomSheetDialog()
                dialog.show(activity.supportFragmentManager, note)
                ScreenshotHarness.settle()

                val view = dialog.requireView()
                val referencesList = view.findViewById<RecyclerView>(R.id.references)
                val requestId = ReflectionHelpers.getField<Long>(dialog, "referenceRequest")
                val viewModel = ViewModelProvider(activity)[InfoBottomSheetViewModel::class.java]
                val liveData = ReflectionHelpers.getField<androidx.lifecycle.MutableLiveData<ReferenceState>>(
                    viewModel,
                    "_referenceState",
                )

                val refs = listOf(
                    NoteReference(
                        key = "other-note",
                        title = "Linked Note",
                        date = calendarAt(2024, Calendar.MARCH, 1, 10, 0),
                        count = 1,
                    ),
                )
                liveData.value = ReferenceState.Loaded(requestId, "info-note-1", refs)
                referencesList.measure(
                    View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.AT_MOST),
                )
                referencesList.layout(0, 0, 500, 500)

                mockStatic(SimplenoteLinkify::class.java).use { linkify ->
                    referencesList.findViewHolderForAdapterPosition(0)!!.itemView.performClick()
                    ScreenshotHarness.settle()

                    assertNull(activity.supportFragmentManager.findFragmentByTag(InfoBottomSheetDialog.TAG))
                    linkify.verify { SimplenoteLinkify.openNote(activity, "other-note") }
                }
            }
        }
    }

    private fun sampleNote(): Note = Note("info-note-1").apply {
        content = "Hello world"
        creationDate = calendarAt(2024, Calendar.JANUARY, 15, 9, 30)
        modificationDate = calendarAt(2024, Calendar.FEBRUARY, 2, 18, 45)
    }

    private fun calendarAt(year: Int, month: Int, day: Int, hour: Int, minute: Int): Calendar =
        Calendar.getInstance(TimeZone.getTimeZone("GMT")).apply {
            clear()
            set(year, month, day, hour, minute, 0)
        }
}
