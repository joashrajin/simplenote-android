package com.automattic.simplenote.utils

import android.content.ContentProvider
import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SharedNoteFileTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val authority = "${context.packageName}.sharednotes"
    private val directory = File(context.cacheDir, "shared_notes")

    // FileProvider remembers the folders of the first test's app.
    @Before
    fun forgetOtherTestsFolders() {
        ReflectionHelpers.getStaticField<MutableMap<String, Any>>(FileProvider::class.java, "sCache").clear()
    }

    @Test
    fun aSecondShareLeavesTheFirstOneAsItWas() {
        val first = SharedNoteFile.write(context, "first note")
        val second = SharedNoteFile.write(context, "second note")

        assertNotEquals(first, second)
        assertEquals("first note", read(first))
        assertEquals("second note", read(second))
        assertEquals("note.txt", first.lastPathSegment)
        assertEquals("note.txt", second.lastPathSegment)
    }

    @Test
    fun sharingDeletesWhatWasSharedOverADayAgo() {
        SharedNoteFile.write(context, "old")
        age(TimeUnit.HOURS.toMillis(25))
        val recent = SharedNoteFile.write(context, "recent")
        age(TimeUnit.HOURS.toMillis(23), except = "old")

        SharedNoteFile.write(context, "new")

        assertEquals(listOf("new", "recent"), texts())
        assertEquals("recent", read(recent))
    }

    // A receiver that reads a file can be what starts the app.
    @Test
    fun startingTheAppDeletesOnlyWhatWasSharedOverADayAgo() {
        SharedNoteFile.write(context, "old")
        SharedNoteFile.write(context, "recent")
        age(TimeUnit.HOURS.toMillis(25), except = "recent")

        startProvider()

        assertEquals(listOf("recent"), texts())
    }

    @Test
    fun loggingOutDeletesEverythingShared() {
        SharedNoteFile.write(context, "one")
        SharedNoteFile.write(context, "two")

        SharedNoteFile.clear(context)

        assertEquals(emptyList<String>(), texts())
    }

    @Test
    fun onlyTheSharedNotesCanBeHandedOut() {
        val other = File(context.cacheDir, "other.txt").apply { writeText("not shared") }

        assertThrows(IllegalArgumentException::class.java) {
            FileProvider.getUriForFile(context, authority, other)
        }
    }

    private fun read(uri: Uri): String =
        context.contentResolver.openInputStream(uri)!!.use { it.reader().readText() }

    private fun files(): List<File> = directory.walk().filter { it.isFile }.toList()

    private fun texts(): List<String> = files().map { it.readText() }.sorted()

    // Makes every file and its folder that old, but for those with the given text.
    private fun age(millis: Long, except: String? = null) {
        val then = System.currentTimeMillis() - millis
        files().filter { it.readText() != except }.forEach {
            it.setLastModified(then)
            it.parentFile!!.setLastModified(then)
        }
    }

    // As the system does when the app's process starts.
    private fun startProvider() {
        val info = context.packageManager.resolveContentProvider(authority, 0)!!
        Robolectric.buildContentProvider(Class.forName(info.name).asSubclass(ContentProvider::class.java))
            .create(info)
    }

    companion object {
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
