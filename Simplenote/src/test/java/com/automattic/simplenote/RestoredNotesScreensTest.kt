package com.automattic.simplenote

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Looper
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.authentication.SimplenoteAuthenticationActivity
import com.automattic.simplenote.authentication.SimplenoteSignupActivity
import com.automattic.simplenote.compose.AuthTags
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.AuthUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.RestoredNotes
import com.simperium.android.AndroidClient
import com.simperium.android.AsyncAuthClient.USER_ACCESS_TOKEN_PREFERENCE
import com.simperium.android.AsyncAuthClient.USER_EMAIL_PREFERENCE
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.wordpress.passcodelock.PasscodePreferenceStore
import java.time.Duration
import java.util.Calendar

/**
 * What the screens and widgets do with notes that a restore left waiting for their account. The real app, its database
 * and its backup agent, without a network.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RestoredNotesScreensTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Simplenote>()
    private val controllers = mutableListOf<ActivityController<*>>()

    @Before
    @Suppress("DEPRECATION")
    fun setUp() {
        val connectivity = application.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(connectivity).setActiveNetworkInfo(null)
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit(commit = true) {
            putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
        }
    }

    @After
    fun tearDown() {
        controllers.asReversed().forEach { runCatching { it.pause().stop().destroy() } }
        AuthUtils.logOut(application)
        PasscodePreferenceStore.resetPendingCleanupForTesting()
    }

    // Settings from before 1.5.6 have no pref_key_account_required.
    @Test
    fun anInstallWithoutTheAccountSettingGetsTheLoginScreen() {
        restoreSignedOut(accountRequired = false)

        val list = build(NotesActivity::class.java).setup()

        assertTrue(SimplenoteAuthenticationActivity::class.java.name in started(list.get()))
    }

    @Test
    fun anInstallWithoutTheAccountSettingKeepsANoteLinkClosed() {
        restoreSignedOut(accountRequired = false)
        val note = Intent(Intent.ACTION_VIEW, Uri.parse("simplenote://note/$NOTE_KEY"))

        val link = build(DeepLinkActivity::class.java, note).setup()
        settle()

        assertFalse(NoteEditorActivity::class.java.name in started(link.get()))
    }

    @Test
    fun anotherAccountNeverSeesTheRowsOfTheFirst() {
        restoreSignedOut()
        val list = build(NotesActivity::class.java).setup()
        settle()
        list.pause().stop()

        logIn(OTHER)
        list.restart().start().resume()

        assertFalse(rows(list.get()).toString(), NOTE_TITLE in rows(list.get()))
    }

    @Test
    fun theSameAccountSeesItsRows() {
        restoreSignedOut()
        val list = build(NotesActivity::class.java).setup()
        settle()
        list.pause().stop()

        logIn(OWNER)
        list.restart().start().resume()

        waitUntil("the rows show") { NOTE_TITLE in rows(list.get()) }
        assertEquals(View.VISIBLE, list.get().findViewById<View>(R.id.drawer_layout).visibility)
    }

    @Test
    fun aListWidgetHasNoRowsWhileTheNotesWait() {
        restoreSignedOut()
        val factory = NoteListWidgetFactory(application, Intent())

        Thread { factory.onDataSetChanged() }.apply { start() }.join(TIMEOUT_MILLIS)

        assertEquals(0, factory.count)
    }

    @Test
    fun theLoginScreensSayWhichAccountKeepsTheNotes() {
        restoreSignedOut()
        val expected = application.getString(R.string.restored_notes_notice, "o•••@example.com")

        assertEquals(expected, noticeOn(build(SimplenoteAuthenticationActivity::class.java)))
        assertEquals(expected, noticeOnEmailScreen())
    }

    @Test
    fun withoutAKnownEmailTheLoginScreensDoNotNameAnAccount() {
        restoreSignedOut(email = null)
        val expected = application.getString(R.string.restored_notes_notice_no_email)

        assertEquals(expected, noticeOn(build(SimplenoteAuthenticationActivity::class.java)))
        assertEquals(expected, noticeOnEmailScreen())
    }

    @Test
    fun withoutWaitingNotesTheLoginScreensSayNothing() {
        assertNull(noticeOn(build(SimplenoteAuthenticationActivity::class.java)))
        assertNull(noticeOnEmailScreen())
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp-port")
    fun onASmallScreenWithLargeTextTheNoticeLeavesTheButtonsInPlace() {
        assertTheNoticeFitsAboveTheButtons()
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun onASmallScreenInLandscapeTheNoticeLeavesTheButtonsInPlace() {
        assertTheNoticeFitsAboveTheButtons()
    }

    private fun assertTheNoticeFitsAboveTheButtons() {
        RuntimeEnvironment.setFontScale(2f)
        restoreSignedOut()

        val screen = build(SimplenoteAuthenticationActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()

        val notice = screen.findViewById<TextView>(R.id.restored_notes_notice)
        val scroll = notice.parent as ScrollView
        val height = screen.resources.displayMetrics.heightPixels
        val buttons = listOf(com.simperium.R.id.button_signup, com.simperium.R.id.button_login)
            .map { screen.findViewById<View>(it) }
        assertTrue("no room for a line: ${scroll.height}", scroll.height >= notice.lineHeight)
        buttons.forEach {
            assertTrue("covered: ${bottomOf(scroll)} ${topOf(it)}", bottomOf(scroll) <= topOf(it))
            assertTrue("off screen: ${bottomOf(it)} of $height", it.height > 0 && bottomOf(it) <= height)
        }
        // A layout that doesn't clip its children would draw the rest of the line below its place.
        val frame = screen.findViewById<View>(com.simperium.R.id.activity_authentication_root)
        val drawn = drawingOfBelow(frame, bottomOf(scroll) - topOf(frame))
        scroll.visibility = View.INVISIBLE
        assertTrue("the line is drawn over the buttons", drawn.sameAs(drawingOfBelow(frame, bottomOf(scroll) - topOf(frame))))
    }

    private fun drawingOfBelow(view: View, from: Int): Bitmap {
        val whole = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(whole))
        return Bitmap.createBitmap(whole, 0, from, view.width, view.height - from)
    }

    private fun topOf(view: View) = IntArray(2).also { view.getLocationOnScreen(it) }[1]

    private fun bottomOf(view: View) = topOf(view) + view.height

    private fun emailScreen() = build(
        SimplenoteSignupActivity::class.java,
        Intent(application, SimplenoteSignupActivity::class.java)
            .putExtra(SimplenoteSignupActivity.KEY_IS_LOGIN, true),
    )

    private fun noticeOn(screen: ActivityController<out Activity>): String? {
        val activity = screen.setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        val notice = activity.findViewById<TextView>(R.id.restored_notes_notice)
        return notice?.takeIf { it.visibility == View.VISIBLE }?.text?.toString()
    }

    private fun noticeOnEmailScreen(): String? {
        emailScreen().setup()
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()
        return composeRule.onAllNodesWithTag(AuthTags.NOTICE).fetchSemanticsNodes().singleOrNull()
            ?.config?.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
    }

    /** A note that the server never got, then what the backup agent does when a restore ends with a passcode. */
    private fun restoreSignedOut(accountRequired: Boolean = true, email: String? = OWNER) {
        saveNote()
        PreferenceManager.getDefaultSharedPreferences(application).edit(commit = true) {
            if (accountRequired) putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, true)
        }
        AndroidClient.sharedPreferences(application).edit(commit = true) {
            putString(USER_ACCESS_TOKEN_PREFERENCE, "token")
        }
        application.getSharedPreferences("backup_login", Context.MODE_PRIVATE).edit(commit = true) {
            putString(USER_EMAIL_PREFERENCE, email)
        }
        // With no email anywhere, the account setting is what says that there is an account.
        assertTrue(PasscodePreferenceStore.from(application).setPasswordHmac("encoded-passcode"))
        object : SimplenoteBackupAgent() {
            init {
                attachBaseContext(application)
            }
        }.onRestoreFinished()
        assertTrue(RestoredNotes.isAwaitingSignIn(application))
    }

    private fun saveNote() {
        val note: Note = application.mBuckets.notes.newObject(NOTE_KEY)
        note.content = "$NOTE_TITLE\nbody"
        note.creationDate = Calendar.getInstance()
        note.modificationDate = note.creationDate
        note.save()
        waitUntil("the note is stored") { runCatching { application.mBuckets.notes.get(NOTE_KEY) }.isSuccess }
    }

    private fun logIn(account: String) =
        AccountStreams.logInWithToken(AccountStreams.accountRepository(application), account, "token-of-$account")

    private fun <T : Activity> build(type: Class<T>, intent: Intent? = null): ActivityController<T> =
        Robolectric.buildActivity(type, intent).also { controllers += it }

    private fun rows(activity: NotesActivity): List<String> {
        val adapter = activity.findViewById<RecyclerView>(android.R.id.list)?.adapter as? NoteListAdapter
        return adapter?.currentList.orEmpty().map { it.item.title }
    }

    private fun started(activity: Activity): List<String> =
        generateSequence { shadowOf(activity).nextStartedActivity }.map { it.component?.className.orEmpty() }.toList()

    private fun settle() {
        val deadline = System.currentTimeMillis() + SETTLE_MILLIS
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(STEP_MILLIS))
            Thread.sleep(STEP_MILLIS / 5)
        }
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(STEP_MILLIS))
            if (condition()) return
            Thread.sleep(STEP_MILLIS / 5)
        }
        throw AssertionError("Timed out waiting until $what")
    }

    companion object {
        private const val OWNER = "owner@example.com"
        private const val OTHER = "other@example.com"
        private const val NOTE_KEY = "11111111111111111111111111111111"
        private const val NOTE_TITLE = "Waiting note"
        private const val SETTLE_MILLIS = 1_500L
        private const val TIMEOUT_MILLIS = 10_000L
        private const val STEP_MILLIS = 100L
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
