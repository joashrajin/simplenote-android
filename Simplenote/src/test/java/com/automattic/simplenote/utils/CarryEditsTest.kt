package com.automattic.simplenote.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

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
    fun bothFillingAnEmptyLineKeepsBothLinesAndThisSideFirst() {
        assertEquals("a\nmine\ntheirs", carryEdits("a\n", "a\nmine", "a\ntheirs"))
        assertEquals("a\nmine\ntheirs\nb", carryEdits("a\n\nb", "a\nmine\nb", "a\ntheirs\nb"))
        assertEquals("- [ ] milk\n- [ ] bread", carryEdits("- [ ] ", "- [ ] milk", "- [ ] bread"))
        assertEquals("- [x] milk\n- [ ] bread", carryEdits("- [ ] ", "- [x] milk", "- [ ] bread"))
        assertEquals("a\none\ntwo\ntheirs", carryEdits("a\n", "a\none\ntwo", "a\ntheirs"))
    }

    // The empty line is one of several that a side replaced, so where the other side's words belong can't be told.
    @Test
    fun anEmptyLineRewrittenWithItsNeighboursIsAConflict() {
        assertNull(carryEdits("Work\n\nHome", "Work\nHome list\n- [ ] b", "Work\n- [ ] call boss\nHome"))
        assertNull(carryEdits("\negs", "One.\nTwo.\neggs", "Theirs.\negs"))
    }

    @Test
    fun aBoxWithNothingInItIsALineWithoutText() {
        // Kept as two lines, this would leave an empty checkbox behind.
        assertNull(carryEdits("", "milk", "- [] "))
        assertEquals("- [ ] milk", carryEdits("- [] ", "- [ ] ", "- [] milk"))
    }

    @Test
    fun linesBothWroteWhereThereWasNoTextStayOnce() {
        assertEquals("- [ ] milk\n- [ ] eggs", carryEdits("- [ ] ", "- [ ] milk", "- [ ] milk\n- [ ] eggs"))
        assertEquals("milk\neggs", carryEdits("", "milk\neggs", "milk"))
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
        assertEquals("Groceries\nbread\neggs", carryEdits("Groceries\n", "Groceries\nbread", "Groceries\neggs"))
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
    fun whatBothSidesAddAtOnePlaceIsNotRunOntoOneLine() {
        assertEquals("- [ ] a\nmilk\n- [ ] eggs", carryEdits("- [ ] a\n", "- [ ] a\nmilk", "- [ ] a\n- [ ] eggs"))
        assertEquals("Notes\ncall mom.\nbuy milk.", carryEdits("Notes\n", "Notes\ncall mom.", "Notes\nbuy milk."))
        assertEquals("Log\nparty \uD83C\uDF89\neggs", carryEdits("Log\n", "Log\nparty \uD83C\uDF89", "Log\neggs"))
        assertEquals("a\nmilk\n- eggs", carryEdits("a\n", "a\nmilk", "a\n\n- eggs"))
    }

    @Test
    fun twoChangesToOneNumberOrTimeAreAConflict() {
        assertNull(carryEdits("meet 10:00", "meet 11:00", "meet 10:30"))
        assertNull(carryEdits("price 3.50 ok", "price 4.50 ok", "price 3.75 ok"))
        assertNull(carryEdits("due 12/03", "due 13/03", "due 12/04"))
    }

    @Test
    fun aTickStaysOnItsItemWhenTheOtherSideAddsALineBeforeIt() {
        assertEquals(
            "- [ ] milk\n- [ ] bread\n- [x] eggs",
            carryEdits("- [ ] milk\n- [ ] eggs", "- [ ] milk\n- [x] eggs", "- [ ] milk\n- [ ] bread\n- [ ] eggs")
        )
    }

    @Test
    fun aTickOnAnItemThatTheOtherSideRemovesIsAConflict() {
        val base = "- [ ] milk\n- [ ] bread\n- [ ] eggs"
        assertNull(carryEdits(base, "- [ ] milk\n- [x] bread\n- [ ] eggs", "- [ ] milk\n- [ ] eggs"))
    }

    @Test
    fun differentWordsOfTextWithoutSpacesBothStay() {
        assertEquals(
            "\u4E70\u8C46\u5976\u548C\u9E21\u86CB\u9762\u5305",
            carryEdits(
                "\u4E70\u725B\u5976\u548C\u9E21\u86CB",
                "\u4E70\u725B\u5976\u548C\u9E21\u86CB\u9762\u5305",
                "\u4E70\u8C46\u5976\u548C\u9E21\u86CB"
            )
        )
    }

    @Test
    fun whatIsTypedOnALineStaysOnItWhenTheOtherSideAddsALineBelow() {
        assertEquals(
            "- [ ] milk (oat)\n- [ ] eggs",
            carryEdits("- [ ] milk", "- [ ] milk\n- [ ] eggs", "- [ ] milk (oat)")
        )
        assertEquals(
            "Call mom today\nCall dad today",
            carryEdits("Call mom", "Call mom today", "Call mom\nCall dad today")
        )
        assertEquals(
            "- [ ] b tea\n- [ ] green tea",
            carryEdits("- [ ] b", "- [ ] b tea", "- [ ] b\n- [ ] green tea")
        )
    }

    @Test
    fun aLineAddedByOneSideDoesNotTakeWhatTheOtherTypesOnTheNextOne() {
        assertEquals(
            "Shopping\neggs\noat milk",
            carryEdits("Shopping\nmilk", "Shopping\noat milk", "Shopping\neggs\nmilk")
        )
        assertEquals("bread\noat milk\nrice", carryEdits("milk\nrice", "bread\nrice", "milk\noat milk\nrice"))
        assertEquals("bread\noat milk", carryEdits("milk", "bread", "milk\noat milk"))
    }

    @Test
    fun aLineSplitInTwoDoesNotTakeWhatTheOtherSideAddsAtItsEnd() {
        assertNull(carryEdits("hello world", "hello\nworld", "hello world!"))
    }

    @Test
    fun aVeryLongWordDoesNotCutOffTheNote() {
        val blob = "a".repeat(600_000)
        val merged = carryEdits("intro $blob end", "Intro $blob end", "intro $blob end remote")
        assertEquals("Intro $blob end remote", merged)
    }

    @Test
    fun aTickGoesToTheLineThatTheTickedOneBecame() {
        assertEquals("- [ ] jam\n- [x] bread", carryEdits("- [ ] bred", "- [ ] jam\n- [ ] bread", "- [x] bred"))
        assertNull(
            carryEdits(
                "- [ ] milk\n- [ ] eggs\n- [ ] bred",
                "- [ ] milk\n- [ ] bread",
                "- [ ] milk\n- [x] eggs\n- [ ] bred"
            )
        )
        assertNull(carryEdits("- [x] bread\n- [ ] milk", "- [x] sourdough bread\n- [ ] milk", "- [x] milk"))
    }

    @Test
    fun aTickOrAWordDoesNotMoveToALineThatReplacedItsOwn() {
        assertNull(carryEdits("- [ ] eggs", "- [ ] jam", "- [x] eggs"))
        assertNull(carryEdits("- [ ] eggs", "- [x] eggs", "- [ ] bread"))
    }

    @Test
    fun aTickStaysOnItsLineWhenTheOtherSideLengthensItAndAddsOneBeforeIt() {
        assertEquals(
            "- [ ] Call dad\n- [x] Call mum about the trip on Saturday\n- [ ] Pay rent",
            carryEdits(
                "- [ ] Call mum\n- [ ] Pay rent",
                "- [x] Call mum\n- [ ] Pay rent",
                "- [ ] Call dad\n- [ ] Call mum about the trip on Saturday\n- [ ] Pay rent"
            )
        )
    }

    @Test
    fun aTickDoesNotMoveToAnotherItemOfAListThatTheOtherSideReworked() {
        val base = "- [ ] Buy milk\n- [ ] Buy eggs"
        val ticked = "- [ ] Buy milk\n- [x] Buy eggs"
        assertNull(carryEdits(base, ticked, "- [ ] Buy eggs (12)\n- [ ] Buy jam"))
        assertNull(carryEdits(base, ticked, "- [ ] Buy eggs x6\n- [ ] Buy jam\n- [ ] Buy tea"))
    }

    @Test
    fun aTickAndAShorterLineBothStay() {
        val merged = carryEdits("- [ ] Buy milk and eggs", "- [x] Buy milk and eggs", "- [ ] Buy milk")
        assertEquals("- [x] Buy milk", merged)
    }

    @Test
    fun whatTheOtherSideAddsDoesNotLandInsideASplitLine() {
        assertEquals(
            "Buy milk\nand eggs\nCall mom\nabout the trip",
            carryEdits(
                "Buy milk and eggs\nCall mom about the trip",
                "Buy milk and eggs\nCall mom\nabout the trip",
                "Buy milk\nand eggs\nCall mom about the trip"
            )
        )
        assertNull(
            carryEdits(
                "- [ ] call mom about the big trip",
                "- [ ] call mom\n- [ ] about the big trip",
                "- [x] call mom about the big trip"
            )
        )
    }

    @Test
    fun aWordStaysOnItsItemInALongListThatTheOtherSideRewrote() {
        val base = (0 until 250).map { "- [ ] item$it" }
        val ticked = listOf("- [ ] first") + base.map { it.replace("[ ]", "[x]") }
        val noted = base.map { if (it == "- [ ] item100") "$it oat" else it }

        val merged = carryEdits(base.joinToString("\n"), ticked.joinToString("\n"), noted.joinToString("\n"))

        assertEquals(ticked.map { if (it == "- [x] item100") "$it oat" else it }.joinToString("\n"), merged)
    }

    // The merge runs on the main thread.
    @Test(timeout = 5_000)
    fun aVeryLongParagraphAgainstThousandsOfLinesDoesNotHoldTheMergeUp() {
        val paragraph = String(CharArray(200_000) { '\u4E00' + it * 7919 % 20_011 })
        val lines = (0 until 30_000).joinToString("\n") { "line $it" }

        assertNull(carryEdits(paragraph, "$paragraph more", lines))
    }

    // Each side changes lines of its own and adds lines, so every line has to come out whole.
    @Test
    fun editsToDifferentLinesBothStayWhicheverLinesTheyAre() {
        val random = Random(489)
        val pool = listOf("- [ ] milk", "- [ ] oat milk", "Call mom", "", "Call dad today", "- [ ] tea", "Notes")
        repeat(5_000) { round ->
            val base = pool.shuffled(random).take(random.nextInt(1, pool.size))
            val ours = ArrayList<String>()
            val theirs = ArrayList<String>()
            val both = ArrayList<String>()
            fun add(side: String, at: Int, lines: List<String>) {
                if (random.nextInt(4) == 0) {
                    val line = listOf("- [ ] new $side$at", "milk $side$at", "$side$at")[random.nextInt(3)]
                    (lines as MutableList).add(line)
                    both.add(line)
                }
            }
            base.forEachIndexed { at, line ->
                add("a", at, ours)
                add("b", at, theirs)
                val owner = random.nextInt(3)
                val changed = when (random.nextInt(4)) {
                    0 -> "$line more$at".trim()
                    1 -> if ("[ ]" in line) line.replace("[ ]", "[x]") else "$line?".trim()
                    2 -> null
                    else -> line
                }
                ours.addAll(listOfNotNull(if (owner == 1) changed else line))
                theirs.addAll(listOfNotNull(if (owner == 2) changed else line))
                both.addAll(listOfNotNull(if (owner == 0) line else changed))
            }
            add("a", base.size, ours)
            add("b", base.size, theirs)

            // A text of no lines can't be told apart from one empty line.
            if (ours.isEmpty() || theirs.isEmpty() || both.isEmpty()) {
                return@repeat
            }

            val texts = listOf(base, ours, theirs).map { it.joinToString("\n") }
            val merged = carryEdits(texts[0], texts[1], texts[2])
            assertEquals("round $round $texts", both.sorted(), merged?.split("\n")?.sorted())
        }
    }

    @Test
    fun charactersOfTwoCharsStayWhole() {
        assertEquals("😁 and 😂", carryEdits("😀 and 😀", "😁 and 😀", "😀 and 😂"))
    }
}
