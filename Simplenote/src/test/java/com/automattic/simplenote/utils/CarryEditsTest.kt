package com.automattic.simplenote.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarryEditsTest {
    @Test
    fun editsInDifferentPlacesBothStay() {
        val merged = carryEdits("Title\n\nText.", "Title\n\nText. Mine.", "Big title\n\nText.")
        assertEquals("Big title\n\nText. Mine.", merged)
    }

    @Test
    fun aChangeOfOnlyOneSideIsThatSide() {
        assertEquals("theirs", carryEdits("base", "base", "theirs"))
        assertEquals("mine", carryEdits("base", "mine", "base"))
    }

    @Test
    fun bothTypingAtTheEndKeepsBothAndThisSideFirst() {
        assertEquals("One. Mine. Theirs.", carryEdits("One.", "One. Mine.", "One. Theirs."))
    }

    @Test
    fun aWordBothSidesTypedOnceStaysOnce() {
        assertEquals("milk eggs bread", carryEdits("milk", "milk eggs", "milk eggs bread"))
        assertEquals("a b\nc d", carryEdits("a\nc", "a b\nc", "a b\nc d"))
    }

    @Test
    fun typingOnAfterWordsTheOtherSideAddedAfter() {
        assertEquals("wording more", carryEdits("word", "wording", "word more"))
    }

    @Test
    fun theSameWordChangedByBothIsAConflict() {
        assertNull(carryEdits("at 3pm", "at 4pm", "at 5pm"))
        assertNull(carryEdits("Meet Bob", "Meet Bobby", "Meet Alice"))
        assertNull(carryEdits("buy mil", "buy milk", "buy "))
    }

    @Test
    fun typingInRemovedTextIsAConflict() {
        assertNull(
            carryEdits(
                "Pack the tent and the stove.\n\nBook the ferry.",
                "Pack the tent and the small stove.\n\nBook the ferry.",
                "Book the ferry."
            )
        )
    }

    @Test
    fun aRepeatThatGoesFurtherIsNotDoubled() {
        assertEquals("Hello world!", carryEdits("Hello", "Hello world", "Hello world!"))
        assertEquals("milk eggs", carryEdits("", "milk", "milk eggs"))
    }

    @Test
    fun wordsBothSidesAddAtOnePlaceAreNotRunTogether() {
        assertNull(carryEdits("Groceries\n", "Groceries\nbread", "Groceries\neggs"))
    }

    @Test
    fun wordsAddedAtTheEdgeOfRemovedOnesAreAConflict() {
        assertNull(carryEdits("- eggs\n- milk\n- tea", "- eggs\n- oat milk\n- tea", "- eggs\n- tea"))
        assertNull(carryEdits("Groceries\nmilk", "Groceries\nmilk 2L", "Groceries"))
    }

    @Test
    fun aWordIsNotRunIntoOneThatTheOtherSideLeftWithoutItsSpace() {
        assertNull(carryEdits("hello ", "hello world", "hello"))
        assertNull(carryEdits("- milk\n", "- milk\neggs", "- milk"))
    }

    @Test
    fun charactersOfTwoCharsStayWhole() {
        assertEquals("😁 and 😂", carryEdits("😀 and 😀", "😁 and 😀", "😀 and 😂"))
    }
}
