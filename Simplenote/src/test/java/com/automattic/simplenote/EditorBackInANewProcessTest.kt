package com.automattic.simplenote

import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageInfo
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.util.Base64
import android.view.View
import android.widget.MultiAutoCompleteTextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.utils.BrowserUtils
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WordPressUtils
import com.automattic.simplenote.widgets.NoteEditorViewPager
import com.automattic.simplenote.widgets.SimplenoteEditText
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.anyOrNull
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import org.robolectric.shadows.ShadowWebView
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/**
 * Each case is two tests. The first leaves a screen the way Home does and hands on its saved state as bytes. The second
 * builds the screen from them. The two run on different SDKs, so Robolectric loads the app's classes again for the
 * second: no static, singleton, view model or Hilt object of the first is left, as in a new process. Only the saved
 * state and the stored note go over, in system properties.
 */
@RunWith(RobolectricTestRunner::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditorBackInANewProcessTest {
    private lateinit var application: Simplenote
    private lateinit var controller: ActivityController<out AppCompatActivity>

    @Before
    fun startApp() {
        application = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(application)
        PreferenceManager.getDefaultSharedPreferences(application).edit()
            .putBoolean(PrefUtils.PREF_FIRST_LAUNCH, false)
            .putBoolean(PrefUtils.PREF_ACCOUNT_REQUIRED, false)
            .commit()
        BrowserUtils.resetIsWebViewInstalledForTesting()
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { packageName = "com.google.android.webview" })
    }

    @After
    fun closeApp() {
        if (::controller.isInitialized) runCatching { controller.pause().stop().destroy() }
        ShadowWebView.setCurrentWebViewPackage(null)
        BrowserUtils.resetIsWebViewInstalledForTesting()
    }

    // Typed text, the cursor and the focus, in a long note

    @Test
    @Config(sdk = [34])
    fun case01aTypeInALongNoteAndPressHome() {
        store(KEY, LONG)
        openEditor()
        type(at = 5_000, TYPED)
        leave("01")

        assertEquals(LONG.take(5_000) + TYPED + LONG.drop(5_000), storedContent(KEY))
        assertTrue("saved state is ${stateSize("01")} bytes", stateSize("01") < 40_000)
    }

    @Test
    @Config(sdk = [35])
    fun case01bTheTypedTextAndTheCursorAreBack() {
        returnToEditor("01")

        assertEquals(LONG.take(5_000) + TYPED + LONG.drop(5_000), editor().plainTextContent)
        assertEquals(5_000 + TYPED.length, editor().selectionStart)
        assertTrue("the text has the focus", editor().hasFocus())
        settle()
        assertEquals(LONG.take(5_000) + TYPED + LONG.drop(5_000), storedContent(KEY))
    }

    // The cursor below a checklist

    @Test
    @Config(sdk = [34])
    fun case02aPutTheCursorBelowAChecklistAndPressHome() {
        store(KEY, CHECKLIST)
        openEditor()
        editor().requestFocus()
        editor().setSelection(editor().text!!.indexOf("milk"))
        leave("02")
    }

    @Test
    @Config(sdk = [35])
    fun case02bTheCursorIsBeforeTheSameWord() {
        returnToEditor("02")

        val text = editor().text!!
        assertEquals("milk", text.substring(editor().selectionStart).take(4))
    }

    // A tag typed but not added yet

    @Test
    @Config(sdk = [34])
    fun case03aTypeHalfATagAndPressHome() {
        store(KEY, "Note")
        openEditor()
        tagInput().requestFocus()
        tagInput().setText("grocer")
        leave("03")
    }

    @Test
    @Config(sdk = [35])
    fun case03bTheHalfTypedTagIsBack() {
        returnToEditor("03")

        settle()
        assertEquals("field, tags ${application.mBuckets.notes.get(KEY).tags}", "grocer", tagInput().text.toString())
    }

    // Home again before the note is read

    @Test
    @Config(sdk = [34])
    fun case04aTypeAndPressHome() {
        store(KEY, LONG)
        openEditor()
        type(at = 5_000, TYPED)
        leave("04")
    }

    @Test
    @Config(sdk = [35])
    fun case04bHomeAgainBeforeTheNoteIsReadKeepsTheCursor() {
        storeAsLeft("04")
        val state = stateOf("04")
        val editorController = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent()).create(state)
        controller = editorController
        val streams = holdLoads(editorFragment())
        editorController.start().restoreInstanceState(state).postCreate(state).resume().visible()
        settle()
        assertEquals("", editor().text.toString())
        leave("04again")
        streams.complete(Unit)
        controller.destroy()

        returnToEditor("04again")
        assertEquals(5_000 + TYPED.length, editor().selectionStart)
    }

    // The Preview tab of a phone

    @Test
    @Config(sdk = [34])
    fun case05aOpenPreviewAndPressHome() {
        store(KEY, MARKDOWN) { it.isMarkdownEnabled = true }
        openEditor(isMarkdown = true)
        pager().currentItem = 1
        settle()
        leave("05")
    }

    @Test
    @Config(sdk = [35])
    fun case05bPreviewIsBackWithItsText() {
        returnToEditor("05", isMarkdown = true)

        assertEquals(1, pager().currentItem)
        settle()
        val preview = controller.get().supportFragmentManager.fragments.filterIsInstance<NoteMarkdownFragment>().single()
        val html = shadowOf(preview.requireView().findViewById<android.webkit.WebView>(R.id.markdown))
            .lastLoadDataWithBaseURL?.data.orEmpty()
        assertTrue(html, html.contains("Heading"))
        assertTrue(application.mBuckets.notes.get(KEY).isPreviewEnabled)
    }

    // The dialog that posts a note to WordPress

    @Test
    @Config(sdk = [34])
    fun case06aOpenTheWordPressDialogAndPressHome() = withWordPress {
        store(KEY, "Note to post")
        openEditor()
        ReflectionHelpers.setField(editorFragment(), "mShareSheetNoteKey", KEY)
        editorFragment().onWordPressPostClicked()
        idle()
        postButton().performClick()
        idle()
        assertEquals(application.getString(R.string.select_site), ShadowToast.getTextOfLatestToast())
        leave("06")
    }

    @Test
    @Config(sdk = [35])
    fun case06bItsButtonStillWorks() = withWordPress {
        returnToEditor("06")

        assertTrue(wordPressDialog()!!.requireDialog().isShowing)
        postButton().performClick()
        idle()
        assertEquals(application.getString(R.string.select_site), ShadowToast.getTextOfLatestToast())
    }

    // The Preview in the pane of a tablet

    @Test
    @Config(sdk = [34], qualifiers = "large-land")
    fun case07aOpenPreviewInThePaneAndPressHome() {
        storeTwoNotes()
        openNotes()
        selectSecondNote()
        ReflectionHelpers.callInstanceMethod<Any?>(
            controller.get(),
            "togglePreview",
            ReflectionHelpers.ClassParameter.from(android.view.MenuItem::class.java, previewItem())
        )
        settle()
        assertEquals(View.VISIBLE, panePreview().visibility)
        assertTrue(application.mBuckets.notes.get(KEY).isPreviewEnabled)
        leave("07")
    }

    @Test
    @Config(sdk = [35], qualifiers = "large-land")
    fun case07bThePaneStillShowsPreview() {
        storeTwoNotes(leftIn = "07")
        returnToNotes("07")

        assertEquals(MARKDOWN, storedContent(KEY))
        assertTrue("the note's own setting", application.mBuckets.notes.get(KEY).isPreviewEnabled)
        val menuKnows = ReflectionHelpers.getField<Boolean>(controller.get(), "mIsShowingMarkdown")
        assertEquals("Preview is visible, and the menu knows", true to true,
            (panePreview().visibility == View.VISIBLE) to menuKnows)
    }

    // A tag typed but not added yet, when the screen is only rebuilt

    @Test
    @Config(sdk = [35])
    fun case08TheHalfTypedTagSurvivesARebuild() {
        store(KEY, "Note")
        openEditor()
        tagInput().requestFocus()
        tagInput().setText("grocer")

        controller.recreate()
        waitForEditor("Note")
        settle()

        val tags = application.mBuckets.notes.get(KEY).tags
        assertEquals("the tags are $tags", "grocer", tagInput().text.toString())
        assertEquals(emptyList<String>(), tags)
    }

    // A long note with many search matches

    @Test
    @Config(sdk = [35])
    fun case09TheStateOfASearchWithManyMatches() {
        val content = "word ".repeat(10_000)
        store(KEY, content)
        val offsets = (0 until 10_000).joinToString(" ") { "0 0 ${it * 5} 4" }
        controller = Robolectric.buildActivity(
            NoteEditorActivity::class.java,
            editorIntent().putExtra(NoteEditorFragment.ARG_MATCH_OFFSETS, offsets)
        ).setup()
        waitForEditor(content)
        leave("09")

        val launch = Parcel.obtain().let { parcel ->
            parcel.writeString(offsets)
            parcel.dataSize().also { parcel.recycle() }
        }
        assertTrue("the offsets take $launch bytes, the saved state ${stateSize("09")}", stateSize("09") < launch + 60_000)
    }

    // Text typed in the pane of a tablet

    @Test
    @Config(sdk = [34], qualifiers = "large-land")
    fun case10aTypeInThePaneAndPressHome() {
        storeTwoNotes()
        openNotes()
        selectSecondNote()
        type(at = 9, TYPED)
        leave("10")
        assertEquals(MARKDOWN.take(9) + TYPED + MARKDOWN.drop(9), storedContent(KEY))
    }

    @Test
    @Config(sdk = [35], qualifiers = "large-land")
    fun case10bThePaneShowsTheNoteWithTheTypedText() {
        storeTwoNotes(leftIn = "10")
        returnToNotes("10")

        assertEquals(MARKDOWN.take(9) + TYPED + MARKDOWN.drop(9), editor().plainTextContent)
        assertEquals(9 + TYPED.length, editor().selectionStart)
        assertEquals("First note", storedContent("first-note"))
    }

    // The note is gone when the user returns

    @Test
    @Config(sdk = [34])
    fun case11aOpenANoteAndPressHome() {
        store(KEY, "Note")
        openEditor()
        leave("11")
    }

    @Test
    @Config(sdk = [35])
    fun case11bTheEditorSaysSoAndCloses() {
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent()).setup(stateOf("11"))
        settle()

        assertTrue(controller.get().isFinishing)
        assertEquals(application.getString(R.string.open_note_error), ShadowToast.getTextOfLatestToast())
        assertNull(storedContent(KEY))
    }

    // The place in a long note, away from the cursor

    @Test
    @Config(sdk = [34])
    fun case12aScrollAwayFromTheCursorAndPressHome() {
        store(KEY, LONG)
        openEditor()
        editor().requestFocus()
        editor().setSelection(100)
        settle()
        editorFragment().requireView().scrollTo(0, 6_000)
        settle()
        assertEquals(6_000, scroll())
        leave("12")
        System.setProperty("${PREFIX}12.scroll", savedScroll().toString())
    }

    @Test
    @Config(sdk = [35])
    fun case12bThePlaceIsBack() {
        application.getSharedPreferences(Simplenote.SCROLL_POSITION_PREFERENCES, 0).edit()
            .putInt(KEY, System.getProperty("${PREFIX}12.scroll")!!.toInt()).commit()
        returnToEditor("12")
        settle()

        assertEquals("scroll, stored ${savedScroll()}", 6_000, scroll())
        assertEquals(100, editor().selectionStart)
    }

    private fun scroll() = editorFragment().requireView().scrollY

    private fun savedScroll() =
        application.getSharedPreferences(Simplenote.SCROLL_POSITION_PREFERENCES, 0).getInt(KEY, -1)

    private fun withWordPress(action: () -> Unit) = mockStatic(WordPressUtils::class.java).use { utils ->
        utils.`when`<Boolean> { WordPressUtils.hasWPToken(anyOrNull()) }.thenReturn(true)
        action()
    }

    private fun wordPressDialog() = controller.get().supportFragmentManager
        .findFragmentByTag(WordPressDialogFragment.DIALOG_TAG) as? WordPressDialogFragment

    private fun postButton() = (wordPressDialog()!!.requireDialog() as AlertDialog).getButton(Dialog.BUTTON_POSITIVE)

    private fun previewItem(): android.view.MenuItem {
        val popup = android.widget.PopupMenu(controller.get(), View(controller.get()))
        return popup.menu.add(0, R.id.menu_markdown_preview, 0, "Preview").setIcon(R.drawable.ic_mail_24dp)
    }

    private fun panePreview(): View = ReflectionHelpers.getField(editorFragment(), "mMarkdown")

    private fun holdLoads(editor: NoteEditorFragment): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        val repository = object : NotesRepository by editor.notesRepository {
            override suspend fun getNote(key: String): Note? {
                gate.await()
                return editor.notesRepository.getNote(key)
            }
        }
        ReflectionHelpers.setField(editor, "mNoteEditorStreams", NoteEditorStreams(repository, editor.lifecycleScope))
        return gate
    }

    private fun storeTwoNotes(leftIn: String? = null) {
        store("first-note", "First note")
        if (leftIn != null) {
            storeAsLeft(leftIn)
        } else {
            store(KEY, MARKDOWN) {
                it.isMarkdownEnabled = true
                it.modificationDate = java.util.Calendar.getInstance().apply { add(java.util.Calendar.HOUR, -1) }
            }
        }
        settle()
    }

    private fun openNotes() {
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup()
        waitUntil("the pane shows a note") { paneKey() != null }
        settle()
    }

    private fun selectSecondNote() {
        (controller.get() as NotesActivity).onNoteSelected(KEY, null, isMarkdownEnabled = true, isPreviewEnabled = false)
        waitUntil("the pane shows the note") { paneKey() == KEY }
        settle()
    }

    private fun returnToNotes(name: String) {
        controller = Robolectric.buildActivity(NotesActivity::class.java).setup(stateOf(name))
        waitUntil("the pane shows the note") { paneKey() == KEY }
        settle()
    }

    private fun paneKey(): String? = ReflectionHelpers.getField<Note?>(editorFragment(), "mNote")?.simperiumKey

    private fun openEditor(isMarkdown: Boolean = false) {
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent(isMarkdown)).setup()
        waitForEditor(storedContent(KEY)!!)
        settle()
    }

    private fun returnToEditor(name: String, isMarkdown: Boolean = false) {
        val content = storeAsLeft(name)
        controller = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent(isMarkdown))
            .setup(stateOf(name))
        waitForEditor(content)
    }

    private fun waitForEditor(content: String) = waitUntil("the editor shows the note") {
        editorFragment().view != null && editor().plainTextContent == content
    }

    private fun editorIntent(isMarkdown: Boolean = false) = Intent(application, NoteEditorActivity::class.java)
        .putExtra(NoteEditorFragment.ARG_ITEM_ID, KEY)
        .putExtra(NoteEditorFragment.ARG_MARKDOWN_ENABLED, isMarkdown)

    private fun type(at: Int, typed: String) {
        editor().requestFocus()
        editor().setSelection(at)
        editor().text!!.insert(at, typed)
    }

    /** Home, then the system ends the process: nothing that waits on the main thread runs any more. */
    private fun leave(name: String) {
        val state = Bundle()
        controller.pause().stop().saveInstanceState(state)
        RobolectricTestSync.awaitQuiet(runMainLooper = false)
        val parcel = Parcel.obtain()
        parcel.writeBundle(state)
        System.setProperty("$PREFIX$name.state", Base64.encodeToString(parcel.marshall(), Base64.NO_WRAP))
        parcel.recycle()
        System.setProperty("$PREFIX$name.note", application.mBuckets.notes.get(KEY).properties.toString())
    }

    private fun stateOf(name: String): Bundle {
        val bytes = Base64.decode(System.getProperty("$PREFIX$name.state")!!, Base64.NO_WRAP)
        val parcel = Parcel.obtain()
        parcel.unmarshall(bytes, 0, bytes.size)
        parcel.setDataPosition(0)
        return parcel.readBundle(application.classLoader)!!.also { parcel.recycle() }
    }

    private fun stateSize(name: String) =
        Base64.decode(System.getProperty("$PREFIX$name.state")!!, Base64.NO_WRAP).size

    private fun storeAsLeft(name: String): String {
        val left = JSONObject(System.getProperty("$PREFIX$name.note")!!)
        val note: Note = application.mBuckets.notes.newObject(KEY)
        left.keys().forEach { note.setProperty(it, left.get(it)) }
        note.save()
        val content = left.getString(Note.CONTENT_PROPERTY)
        waitUntil("the note is stored") { storedContent(KEY) == content }
        return content
    }

    private fun store(key: String, content: String, change: (Note) -> Unit = {}) {
        val note: Note = application.mBuckets.notes.newObject(key)
        note.content = content
        change(note)
        note.save()
        waitUntil("the note is stored") { storedContent(key) == content }
        settle()
    }

    private fun storedContent(key: String) = runCatching { application.mBuckets.notes.get(key).content }.getOrNull()

    private fun editorFragment(): NoteEditorFragment =
        controller.get().supportFragmentManager.fragments.filterIsInstance<NoteEditorFragment>().single()

    private fun editor(): SimplenoteEditText = ReflectionHelpers.getField(editorFragment(), "mContentEditText")

    private fun tagInput(): MultiAutoCompleteTextView = ReflectionHelpers.getField(editorFragment(), "mTagInput")

    private fun pager(): NoteEditorViewPager = controller.get().findViewById(R.id.pager)

    private fun settle() = RobolectricTestSync.settle(Duration.ofSeconds(5))

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError("Timed out waiting until $what")
    }

    private companion object {
        const val PREFIX = "back-in-a-new-process."
        const val KEY = "left-note"
        const val TYPED = "typed just now "
        const val CHECKLIST = "Shopping\n- [ ] bread\n- [x] butter\n- [ ] eggs\n- [ ] flour\nand some milk for the cat"
        const val MARKDOWN = "# Heading\n\nSome text"
        val LONG = (0 until 1_000).joinToString("\n") { "Line $it of a long note with enough words in it to wrap" }

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty("org.bouncycastle.bks.enable_v1", "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty("org.bouncycastle.bks.enable_v1")
        }
    }
}
