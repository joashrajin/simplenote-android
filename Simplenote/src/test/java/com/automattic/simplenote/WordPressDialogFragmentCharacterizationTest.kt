package com.automattic.simplenote

import android.app.Application
import android.view.View
import android.widget.Button
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentFactory
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.PrefUtils
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WordPressDialogFragmentCharacterizationTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun dialogTagIsStablePublicConstant() {
        assertEquals("wordpress_dialog", WordPressDialogFragment.DIALOG_TAG)
    }

    @Test
    fun defaultFactoryCanInstantiateFragment() {
        val fragment = FragmentFactory().instantiate(
            WordPressDialogFragment::class.java.classLoader!!,
            WordPressDialogFragment::class.java.name,
        )

        assertTrue(fragment is WordPressDialogFragment)
    }

    @Test
    fun setNoteStoresNoteForLaterUse() {
        val fragment = WordPressDialogFragment()
        assertNull(ReflectionHelpers.getField<Note?>(fragment, "mNote"))

        val note = mock<Note>()
        fragment.setNote(note)

        assertEquals(note, ReflectionHelpers.getField<Note?>(fragment, "mNote"))
    }

    @Test
    fun loadSitesFromPreferencesReturnsFalseWhenFragmentDetached() {
        val fragment = WordPressDialogFragment()

        val result = ReflectionHelpers.callInstanceMethod<Boolean>(fragment, "loadSitesFromPreferences")

        assertFalse(result)
    }

    @Test
    fun saveSitesToPreferencesIsSafeWhenFragmentDetached() {
        val fragment = WordPressDialogFragment()

        ReflectionHelpers.callInstanceMethod<Unit>(fragment, "saveSitesToPreferences")
    }

    @Test
    fun saveSitesToPreferencesPersistsSitesUnderTheWordPressSitesKey() {
        // The activity is only created, never started, so the fragment stays below onResume and
        // the lateinit dialog views are never touched.
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).create().get()
        val fragment = WordPressDialogFragment()
        activity.supportFragmentManager.beginTransaction().add(fragment, "test").commitNow()

        val sites = JSONArray().put("https://example.com")
        ReflectionHelpers.setField(fragment, "mSitesArray", sites)

        ReflectionHelpers.callInstanceMethod<Unit>(fragment, "saveSitesToPreferences")

        val saved = PreferenceManager.getDefaultSharedPreferences(activity)
            .getString(PrefUtils.PREF_WORDPRESS_SITES, null)
        assertEquals(sites.toString(), saved)
    }

    @Test
    fun connectStatusShowsConnectSectionAndConnectButtonLabel() {
        val fixture = DialogStatusFixture()

        fixture.applyStatus("CONNECT")

        assertEquals(View.VISIBLE, fixture.connectSection.visibility)
        assertEquals(View.GONE, fixture.fieldsSection.visibility)
        assertEquals(View.GONE, fixture.postingSection.visibility)
        assertEquals(View.GONE, fixture.successSection.visibility)
        assertEquals(View.VISIBLE, fixture.cancelButton.visibility)
        assertEquals(View.VISIBLE, fixture.postButton.visibility)
        assertEquals(
            context.getString(R.string.connect_with_wordpress),
            fixture.postButton.text.toString()
        )
    }

    @Test
    fun fieldsStatusShowsFieldsSectionAndSendPostLabel() {
        val fixture = DialogStatusFixture()

        fixture.applyStatus("FIELDS")

        assertEquals(View.GONE, fixture.connectSection.visibility)
        assertEquals(View.VISIBLE, fixture.fieldsSection.visibility)
        assertEquals(View.GONE, fixture.postingSection.visibility)
        assertEquals(View.GONE, fixture.successSection.visibility)
        assertEquals(View.VISIBLE, fixture.cancelButton.visibility)
        assertEquals(View.VISIBLE, fixture.postButton.visibility)
        assertEquals(
            context.getString(R.string.send_post),
            fixture.postButton.text.toString()
        )
    }

    @Test
    fun postingStatusHidesBothButtonsAndShowsPostingSection() {
        val fixture = DialogStatusFixture()

        fixture.applyStatus("POSTING")

        assertEquals(View.GONE, fixture.connectSection.visibility)
        assertEquals(View.GONE, fixture.fieldsSection.visibility)
        assertEquals(View.VISIBLE, fixture.postingSection.visibility)
        assertEquals(View.GONE, fixture.successSection.visibility)
        assertEquals(View.GONE, fixture.cancelButton.visibility)
        assertEquals(View.GONE, fixture.postButton.visibility)
    }

    @Test
    fun successStatusShowsSuccessSectionAndDoneLabel() {
        val fixture = DialogStatusFixture()

        fixture.applyStatus("SUCCESS")

        assertEquals(View.GONE, fixture.connectSection.visibility)
        assertEquals(View.GONE, fixture.fieldsSection.visibility)
        assertEquals(View.GONE, fixture.postingSection.visibility)
        assertEquals(View.VISIBLE, fixture.successSection.visibility)
        assertEquals(View.GONE, fixture.cancelButton.visibility)
        assertEquals(View.VISIBLE, fixture.postButton.visibility)
        assertEquals(context.getString(R.string.done), fixture.postButton.text.toString())
    }

    private inner class DialogStatusFixture {
        val connectSection: View = View(context)
        val postingSection: View = View(context)
        val fieldsSection: View = View(context)
        val successSection: View = View(context)
        val postButton: Button = Button(context)
        val cancelButton: Button = Button(context)
        private val fragment = WordPressDialogFragment()

        init {
            ReflectionHelpers.setField(fragment, "mConnectSection", connectSection)
            ReflectionHelpers.setField(fragment, "mPostingSection", postingSection)
            ReflectionHelpers.setField(fragment, "mFieldsSection", fieldsSection)
            ReflectionHelpers.setField(fragment, "mSuccessSection", successSection)
            ReflectionHelpers.setField(fragment, "mPostButton", postButton)
            ReflectionHelpers.setField(fragment, "mCancelButton", cancelButton)
        }

        fun applyStatus(statusName: String) {
            val statusClass = Class.forName("com.automattic.simplenote.WordPressDialogFragment\$DialogStatus")
            val status = statusClass.enumConstants?.first { it.toString() == statusName }
                ?: error("Missing DialogStatus.$statusName")
            ReflectionHelpers.callInstanceMethod<Unit>(
                fragment,
                "setDialogStatus",
                ReflectionHelpers.ClassParameter.from(statusClass, status)
            )
        }
    }
}
