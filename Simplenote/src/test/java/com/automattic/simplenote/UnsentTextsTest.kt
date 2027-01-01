package com.automattic.simplenote

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class UnsentTextsTest {
    private val database = SQLiteDatabase.create(null)
    private val texts = UnsentTexts(database)

    @After
    fun close() = database.close()

    @Test
    fun theTableIsMadeAgainAfterTheTransactionThatMadeItWasRolledBack() {
        database.beginTransaction()
        texts.add(unsent("lost with the transaction"))
        database.endTransaction()

        database.beginTransaction()
        texts.add(unsent("typed"))
        database.setTransactionSuccessful()
        database.endTransaction()

        assertEquals(listOf("typed"), all().map { it.text })
    }

    @Test
    fun aRecordThatIsLongerThanACursorCanHoldIsRead() {
        // Characters of two and four bytes, split between the pieces that are read.
        val text = "a" + "é".repeat(1_200_000) + "\u0000" + "\uD83D\uDE00".repeat(300_000)
        val base = "b".repeat(1_900_000)

        texts.add(Unsent(ACCOUNT, "key", text, base, "{}"))

        val read = all().single()
        assertEquals(text, read.text)
        assertEquals(base, read.base)
        assertEquals("{}", read.note)
    }

    @Test
    fun aRecordThatCannotBeReadLeavesTheOthers() {
        texts.add(unsent("typed"))
        database.execSQL(
            "INSERT INTO unsent_texts VALUES (?, 'bad', 'hash', x'00', x'00', x'00')",
            arrayOf("a".repeat(3_000_000)),
        )
        texts.add(unsent("typed later"))

        val ids = texts.ids()

        assertEquals(3, ids.size)
        assertNull(texts.read(ids[1]))
        assertEquals("typed", texts.read(ids[0])?.text)
        assertEquals("typed later", texts.read(ids[2])?.text)
    }

    @Test
    fun onlyTheFirstRecordOfATextCounts() {
        texts.add(unsent("typed", base = "first"))
        texts.add(unsent("typed", base = "second"))

        assertEquals(listOf("first"), all().map { it.base })
    }

    @Test
    fun recordsGoOneByOneByNoteOrAllAtOnce() {
        texts.add(unsent("one"))
        texts.add(unsent("two"))
        texts.add(unsent("three", key = "other"))

        texts.remove(all().first())
        assertEquals(listOf("two", "three"), all().map { it.text })
        texts.removeAll("key")
        assertEquals(listOf("three"), all().map { it.text })
        texts.clear()
        assertEquals(emptyList<Unsent>(), all())
    }

    private fun all() = texts.ids().mapNotNull(texts::read)

    private fun unsent(text: String, key: String = "key", base: String = "base") =
        Unsent(ACCOUNT, key, text, base, "{}")

    private companion object {
        const val ACCOUNT = "me"
    }
}
