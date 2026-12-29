package com.automattic.simplenote

import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.view.View
import android.widget.TextView
import com.automattic.simplenote.models.getNewest
import com.automattic.simplenote.models.unsavedKeys
import com.automattic.simplenote.repositories.SyncStatusRepository
import com.simperium.android.PersistentStore
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/** The editor and the note list while the app's own database has no room for a note. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FullStorageEditorTest {
    private val app = SyncedEditor()

    @After
    fun close() = app.close()

    @Test
    fun theEditorSaysSoUntilTheTextIsSavedAndNeverShowsItAsSynced() {
        app.open(NOTE)
        database().fill()

        typeMoreThanFits()

        assertEquals(View.VISIBLE, banner().visibility)
        assertEquals(app.screen.getString(R.string.not_saved_this_note), banner().text.toString())
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, banner().accessibilityLiveRegion)
        assertEquals(View.GONE, chip().visibility)
        assertFalse(isNoteSynced())
        assertEquals(NOTE, app.storedContent())
        assertEquals(NOTE, app.serverContent())

        app.idleFor(Duration.ofMinutes(2))
        assertEquals(View.VISIBLE, banner().visibility)
        assertEquals(View.GONE, chip().visibility)

        database().makeRoom()
        waitAsTimePasses("the text reaches the server") { app.serverContent() == NOTE + TOO_MUCH_TEXT }

        app.waitUntil("the note counts as synced") { isNoteSynced() && banner().visibility == View.GONE }
    }

    @Test
    fun comingBackToTheNoteShowsTheTypedTextAndSaysItOnlyOnceOutLoud() {
        app.open(NOTE)
        database().fill()
        typeMoreThanFits()

        app.destroy()
        val intent = Intent(app.application, NoteEditorActivity::class.java)
            .putExtra(NoteEditorFragment.ARG_ITEM_ID, SyncedEditor.KEY)
        app.controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()

        app.waitUntil("the editor shows the note") { app.text() == NOTE + TOO_MUCH_TEXT }
        waitUntilBannerShows()
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, banner().accessibilityLiveRegion)
    }

    @Test
    fun ourOwnChangeIsNotTypedInAgainAfterItsSyncedCopyFoundNoRoom() {
        app.open(NOTE)
        app.server.holdsAnswers = true
        app.type(TOO_MUCH_TEXT + "mil")
        app.pane().saveNoteNow()
        app.waitUntil("the server has the change") { app.serverContent() == NOTE + TOO_MUCH_TEXT + "mil" }
        app.type("k")
        app.pane().saveNoteNow()
        app.waitUntil("the rest is stored") { app.storedContent() == NOTE + TOO_MUCH_TEXT + "milk" }

        database().fillCompletely()
        app.server.await {
            app.server.holdsAnswers = false
            app.server.sendHeldAnswers()
        }
        Thread.sleep(1_000)
        app.idle()
        database().makeRoom()
        app.idleFor(Duration.ofSeconds(31))
        app.reconnect()
        app.waitUntilReceived()
        app.settle()

        assertEquals(NOTE + TOO_MUCH_TEXT + "milk", app.text())
        assertEquals(NOTE + TOO_MUCH_TEXT + "milk", app.serverContent())
        assertEquals(emptyList<String>(), app.otherNotes())
    }

    @Test
    fun comingBackToTheAppTriesAgainAtOnce() {
        app.open(NOTE)
        database().fill()
        typeMoreThanFits()
        database().makeRoom()

        app.controller.pause().resume()

        app.waitUntil("the text is stored") { app.storedContent() == NOTE + TOO_MUCH_TEXT }
    }

    @Test
    fun theNoteListSaysSoToo() {
        app.openList(NOTE)
        database().fill()

        app.notes.getNewest(SyncedEditor.KEY).apply { content = TOO_MUCH_TEXT }.save()
        app.waitUntil("the save fails") { app.notes.unsavedKeys.value.isNotEmpty() }
        waitUntilBannerShows()

        assertEquals(View.VISIBLE, banner().visibility)
    }

    @Test
    fun tappingTheListBannerOpensANewNoteThatIsNotInTheList() {
        app.openList(NOTE)
        database().fill()
        createUnsaved()

        assertEquals(app.screen.getString(R.string.not_saved_a_note), banner().text.toString())
        banner().performClick()
        app.idle()

        assertEquals(NEW_KEY, shadowOf(app.screen).nextStartedActivity.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
    }

    @Test
    fun overASavedNoteTheBannerSpeaksOfAnotherOneAndOpensIt() {
        app.open(NOTE)
        database().fill()
        createUnsaved()

        assertEquals(app.screen.getString(R.string.not_saved_a_note), banner().text.toString())
        banner().performClick()
        val intent = shadowOf(app.screen).nextStartedActivity
        assertEquals(NEW_KEY, intent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))

        app.destroy()
        app.controller = Robolectric.buildActivity(NoteEditorActivity::class.java, intent).setup()
        app.waitUntil("the editor shows the note") { app.text() == TOO_MUCH_TEXT }
        app.waitUntil("the banner is about this note") {
            banner().text.toString() == app.screen.getString(R.string.not_saved_this_note)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun theBannerHasRoomForAllItsTextOnATallScreen() {
        app.open(NOTE)

        assertEquals(5, banner().maxLines)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun theBannerTakesOneLineWhereTheScreenIsShort() {
        app.open(NOTE)

        assertEquals(1, banner().maxLines)
    }

    @Test
    fun aNewTagWithNoRoomIsDroppedAndSaidSo() {
        app.open(NOTE)
        database().fillCompletely()

        val tags = app.application.mBuckets.tags
        repeat(20) { tags.newObject("tag$it").apply { setProperty("name", TOO_MUCH_TEXT) }.save() }
        app.waitUntil("the user is told") {
            ShadowToast.getTextOfLatestToast() == app.application.getString(R.string.not_saved_change)
        }
    }

    private fun createUnsaved() {
        app.notes.newObject(NEW_KEY).apply { content = TOO_MUCH_TEXT }.save()
        app.waitUntil("the save fails") { NEW_KEY in app.notes.unsavedKeys.value }
        waitUntilBannerShows()
    }

    @Test
    fun loggingOutIsStillWarnedAbout() {
        app.open(NOTE)
        database().fill()
        typeMoreThanFits()

        app.waitUntil("the check is done") {
            runBlocking { repository().hasUnsyncedNotes() }
        }
    }

    private fun typeMoreThanFits() {
        app.type(TOO_MUCH_TEXT)
        app.idleFor(Duration.ofSeconds(3))
        app.waitUntil("the save fails") { SyncedEditor.KEY in app.notes.unsavedKeys.value }
        waitUntilBannerShows()
    }

    // The next try is posted only once the save before it has failed, on a thread that takes its own time, so the
    // clock has to go on after that.
    private fun waitAsTimePasses(what: String, condition: () -> Boolean) = app.waitUntil(what) {
        app.idleFor(Duration.ofSeconds(1))
        condition()
    }

    // unsavedKeys can have the key before the banner's collector has been handed to the main thread.
    private fun waitUntilBannerShows() =
        app.waitUntil("the banner shows") { banner().visibility == View.VISIBLE }

    private fun database(): SQLiteDatabase {
        val guarded = ReflectionHelpers.getField<Any>(app.notes, "mStorage")
        val dataStore = ReflectionHelpers.getField<Any>(guarded, "\$\$delegate_0")
        val store = ReflectionHelpers.getField<PersistentStore>(dataStore, "this$0")
        return ReflectionHelpers.getField(store, "mDatabase")
    }

    private fun repository() = EntryPointAccessors.fromApplication(
        app.application,
        NotesRepositoryEntryPoint::class.java,
    ).notesRepository()

    private fun isNoteSynced(): Boolean =
        ReflectionHelpers.getField<SyncStatusRepository>(
            app.screen,
            "syncStatusRepository",
        ).isNoteSynced(SyncedEditor.KEY)

    private fun banner(): TextView = app.screen.findViewById(R.id.not_saved_banner)

    private fun chip(): View = app.screen.findViewById(R.id.editor_sync_status_chip)

    companion object {
        private const val NOTE = "Title\n\nFirst paragraph.\n\n"
        private const val NEW_KEY = "new-note"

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
