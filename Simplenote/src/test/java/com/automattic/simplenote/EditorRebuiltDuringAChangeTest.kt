package com.automattic.simplenote

import android.content.Intent
import android.os.Bundle
import android.os.Parcel
import com.simperium.storage.StorageProvider.BucketStore
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** A change from another device that arrives while an editor built from its saved state reads its note. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorRebuiltDuringAChangeTest {
    private val app = SyncedEditor()

    @After
    fun close() = app.close()

    // The change is stored after the read and before what was read is shown.
    @Test
    fun aChangeStoredRightAfterTheReadIsShownAndKept() {
        app.open(NOTE)
        rebuild(changeAfterReads = 2) { app.changeElsewhere(editTitle) }
        app.waitUntilReceived()
        app.settle()

        assertEquals("shown", EDITED, app.text())
    }

    @Test
    fun typingAfterAChangeThatWasStoredRightAfterTheReadKeepsBoth() {
        app.open(NOTE)
        rebuild(changeAfterReads = 2) { app.changeElsewhere(editTitle) }
        app.waitUntilReceived()
        app.settle()
        app.type(" Mine.")
        app.settle()

        val both = "$EDITED Mine."
        assertEquals("stored and server", both to both, app.storedContent() to app.serverContent())
    }

    // The editor hears of changes from onResume() on, but reads its note in onCreateView().
    @Test
    fun aChangeStoredBetweenTheReadAndOnResumeIsShown() {
        app.open(NOTE)
        rebuildWithAChangeBeforeOnResume()

        assertEquals("shown", EDITED, app.text())
    }

    @Test
    fun typingAfterAChangeThatWasStoredBetweenTheReadAndOnResumeKeepsBoth() {
        app.open(NOTE)
        rebuildWithAChangeBeforeOnResume()
        app.type(" Mine.")
        app.settle()

        val both = "$EDITED Mine."
        assertEquals("stored and server", both to both, app.storedContent() to app.serverContent())
        assertEquals(emptyList<String>(), app.otherNotes())
    }

    // As a normal opening can go: typing starts while the note is read a second time.
    @Test
    fun typingWhileTheNoteIsReadAgainMakesNoCopy() {
        app.open(NOTE)
        val bundle = leave()
        val editor = createAndStartWithTheReadOnItsWay(bundle)
        app.changesToEditor.isHolding = true
        editor.restoreInstanceState(bundle).postCreate(bundle).resume().visible()
        app.waitUntil("the editor shows the note") { app.editor().text.toString().isNotEmpty() }
        check(ReflectionHelpers.getField(app.pane(), "mIsCheckingStoredNote")) { "the note is not read again" }

        app.type(" Mine.")
        app.pane().saveNoteNow()
        app.settle()

        val typed = "$NOTE Mine."
        assertEquals("stored and server", typed to typed, app.storedContent() to app.serverContent())
        assertEquals(emptyList<String>(), app.otherNotes())
    }

    private fun rebuildWithAChangeBeforeOnResume() {
        val bundle = leave()
        val editor = createAndStartWithTheReadOnItsWay(bundle)
        app.changeElsewhere(editTitle)
        waitWithoutMain("the change is stored") { app.storedContent()?.startsWith("Big") == true }
        editor.restoreInstanceState(bundle).postCreate(bundle).resume().visible()
        app.waitUntilReceived()
        app.settle()
    }

    /**
     * An editor built from [bundle] that has read its note, which has yet to reach the main thread. The read is held
     * until the editor is started: one that ends before the main thread has suspended for it is shown right there.
     */
    private fun createAndStartWithTheReadOnItsWay(bundle: Bundle): ActivityController<NoteEditorActivity> {
        val reads = AtomicInteger()
        watchReads { reads.incrementAndGet() }
        val editor = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent())
        app.controller = editor
        app.changesToEditor.isHolding = true
        editor.create(bundle).start()
        // On another thread, so that what was read is posted to the main thread and waits there.
        thread { app.changesToEditor.runHeld() }.join()
        app.changesToEditor.release()
        check(reads.get() > 0) { "the note is not read" }
        return editor
    }

    private fun waitWithoutMain(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting until $what" }
            Thread.sleep(5)
        }
    }

    private fun editorIntent() = Intent(app.application, NoteEditorActivity::class.java)
        .putExtra(NoteEditorFragment.ARG_ITEM_ID, SyncedEditor.KEY)

    private fun rebuild(changeAfterReads: Int?, change: () -> Unit) {
        val bundle = leave()
        val editor = Robolectric.buildActivity(NoteEditorActivity::class.java, editorIntent())
        if (changeAfterReads != null) afterReads(changeAfterReads) {
            change()
            val deadline = System.currentTimeMillis() + 5_000
            while (app.storedContent()?.startsWith("Big") != true) {
                check(System.currentTimeMillis() < deadline) { "the change was not stored" }
                Thread.sleep(5)
            }
            // The event reaches the main thread's queue before the read does.
            Thread.sleep(200)
        }
        app.controller = editor
        editor.setup(bundle)
        app.waitUntil("the editor shows the note") {
            app.editor().text.toString().isNotEmpty() &&
                !ReflectionHelpers.getField<Boolean>(app.pane(), "mIsLoadingNote")
        }
    }

    private fun leave(): Bundle {
        val state = Bundle()
        app.controller.pause().stop().saveInstanceState(state).destroy()
        app.settleStore()
        val parcel = Parcel.obtain()
        parcel.writeBundle(state)
        val bytes = parcel.marshall()
        val restored = Parcel.obtain()
        restored.unmarshall(bytes, 0, bytes.size)
        restored.setDataPosition(0)
        return restored.readBundle(app.application.classLoader)!!
    }

    private fun SyncedEditor.settleStore() = waitUntil("the text is stored") { storedContent() != null }

    // Holds up every read of the note from the [count]th on, so that all of them got the old note.
    private fun afterReads(count: Int, action: () -> Unit) {
        val reads = AtomicInteger()
        watchReads { if (reads.incrementAndGet() == count) action() }
    }

    private fun watchReads(onRead: () -> Unit) {
        val store = ReflectionHelpers.getField<Any>(app.notes, "mStorage")
        val watched = Proxy.newProxyInstance(
            store.javaClass.classLoader,
            arrayOf<Class<*>>(BucketStore::class.java)
        ) { _, method, args ->
            val result = method.invoke(store, *args.orEmpty())
            val isEditorRead = method.name == "get" &&
                Thread.currentThread().stackTrace.any { it.className.contains("SimperiumNotesRepository") }
            if (isEditorRead) onRead()
            result
        }
        ReflectionHelpers.setField(app.notes, "mStorage", watched)
    }

    private companion object {
        const val NOTE = "Title\n\nFirst paragraph.\n\nLast paragraph."
        val editTitle: (String) -> String = { it.replace("Title", "Big title") }
        const val EDITED = "Big title\n\nFirst paragraph.\n\nLast paragraph."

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
