package com.automattic.simplenote

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NoteQueryResult
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.screenshottest.AppStyle
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.screenshottest.ScreenshotHarness
import com.automattic.simplenote.screenshottest.ScreenshotNotesRepository
import com.automattic.simplenote.search.NoteSearchRequest
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.client.Bucket
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** The first rows of the note list show in full in their first frame, and later changes animate. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class NoteListFirstRowsTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Volatile
    private var rows = emptyList<String>()
    private val gate = CompletableDeferred<Unit>()
    private lateinit var controller: ActivityController<NotesActivity>

    private class Frame(val alphas: List<Float>, val isAnimating: Boolean)

    @Before
    fun setUp() {
        NoteListAdapter.setDiffExecutorForTesting(Executor(Runnable::run))
        ScreenshotDataOverrides.notesRepository = object : NotesRepository by ScreenshotNotesRepository() {
            override suspend fun search(request: NoteSearchRequest): NoteQueryResult {
                gate.await()
                return NoteQueryResult.Notes(cursorOf(rows), request.rawSearch)
            }
        }
        hiltRule.inject()
        ScreenshotHarness.applyStyle(AppStyle.DEFAULT, darkMode = false)
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext<Context>()).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
    }

    @After
    fun tearDown() {
        if (::controller.isInitialized) controller.destroy()
        ScreenshotDataOverrides.notesRepository = null
        NoteListAdapter.setDiffExecutorForTesting(null)
    }

    @Test
    fun theFirstRowsOfAShortListDoNotFadeIn() {
        assertFirstRowsShowAtOnce(noteKeys(3))
    }

    @Test
    fun theFirstRowsOfALongListDoNotFadeIn() {
        assertFirstRowsShowAtOnce(noteKeys(600))
    }

    @Test
    fun theFirstRowsAfterTheLoadingTextDoNotFadeIn() {
        rows = noteKeys(3)
        launch()
        // Long enough for the loading text to take the list's place.
        ScreenshotHarness.settle()
        assertEquals(View.INVISIBLE, recycler().visibility)

        assertShownAtOnce(frameShowing("note0") { gate.complete(Unit) })
    }

    @Test
    fun aNoteAddedAfterTheFirstRowsFadesIn() {
        rows = noteKeys(3)
        launch()
        val animator = recycler().itemAnimator
        assertNotNull(animator)
        frameShowing("note0") { gate.complete(Unit) }
        ScreenshotHarness.settle()
        assertSame(animator, recycler().itemAnimator)

        rows = listOf("added") + rows
        val frame = frameShowing("added") { controller.get().onNotesChanged() }

        assertTrue("${frame.alphas}", frame.alphas.any { it < 1f })
        assertSame(animator, recycler().itemAnimator)
    }

    @Test
    fun notesThatArriveAfterAnEmptyListShow() {
        launch()
        gate.complete(Unit)
        ScreenshotHarness.settle()
        assertEquals(0, adapter().itemCount)

        rows = noteKeys(3)
        frameShowing("note0") { controller.get().onNotesChanged() }
        ScreenshotHarness.settle()

        assertEquals(rows, shownKeys())
        assertEquals(View.VISIBLE, recycler().visibility)
        assertEquals(listOf(1f, 1f, 1f), alphas())
    }

    private fun assertFirstRowsShowAtOnce(keys: List<String>) {
        rows = keys
        launch()
        // The screen has had its layout without rows.
        assertTrue(recycler().isLaidOut)
        assertEquals(0, adapter().itemCount)

        assertShownAtOnce(frameShowing("note0") { gate.complete(Unit) })
    }

    private fun assertShownAtOnce(frame: Frame) {
        assertEquals(List(frame.alphas.size) { 1f }, frame.alphas)
        assertFalse(frame.isAnimating)
    }

    private fun noteKeys(count: Int) = (0 until count).map { "note$it" }

    // Without moving the clock on, which would show the loading text.
    private fun launch() {
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
    }

    // The rows as the first frame that has [key] draws them.
    private fun frameShowing(key: String, change: () -> Unit): Frame {
        val recycler = recycler()
        var frame: Frame? = null
        val listener = ViewTreeObserver.OnPreDrawListener {
            val position = shownKeys().indexOf(key)
            if (frame == null && position >= 0 && recycler.findViewHolderForAdapterPosition(position) != null) {
                frame = Frame(alphas(), recycler.itemAnimator?.isRunning == true)
            }
            true
        }
        recycler.viewTreeObserver.addOnPreDrawListener(listener)
        change()
        val deadline = System.currentTimeMillis() + 5_000
        while (frame == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
        recycler.viewTreeObserver.removeOnPreDrawListener(listener)
        return checkNotNull(frame) { "$key was never drawn" }
    }

    private fun recycler(): RecyclerView =
        controller.get().getNoteListFragment().requireView().findViewById(android.R.id.list)

    private fun adapter() = controller.get().getNoteListFragment().mNotesAdapter

    private fun shownKeys() = adapter().currentList.map { it.item.simperiumKey }

    private fun alphas(): List<Float> {
        val list = recycler()
        return (0 until list.childCount).map { list.getChildAt(it).alpha }
    }

    private fun cursorOf(keys: List<String>): Bucket.ObjectCursor<Note> {
        val objects = keys.map { key ->
            mock<Note> {
                on { simperiumKey } doReturn key
                on { title } doReturn key
            }
        }
        var position = -1
        return mock {
            on { count } doReturn keys.size
            on { getColumnIndex(any()) } doReturn -1
            on { moveToNext() } doAnswer { ++position < keys.size }
            on { simperiumKey } doAnswer { keys[position] }
            on { getObject() } doAnswer { objects[position] }
        }
    }
}
