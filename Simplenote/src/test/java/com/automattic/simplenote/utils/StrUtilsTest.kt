package com.automattic.simplenote.utils

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Robolectric supplies the real TextUtils; the stubbed android.jar would return false for isEmpty(null).
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class StrUtilsTest {
    @Test
    fun spaceStringIsASingleSpace() {
        assertEquals(" ", StrUtils.SPACE_STRING)
    }

    @Test
    fun isEmailAcceptsWellFormedAddresses() {
        assertTrue(StrUtils.isEmail("user@example.com"))
        assertTrue(StrUtils.isEmail("first.last+tag@sub.example.co"))
    }

    @Test
    fun isEmailRejectsNullAndEmpty() {
        assertFalse(StrUtils.isEmail(null))
        assertFalse(StrUtils.isEmail(""))
    }

    @Test
    fun isEmailRejectsMalformedAddresses() {
        assertFalse(StrUtils.isEmail("not-an-email"))
        assertFalse(StrUtils.isEmail("user@"))
        assertFalse(StrUtils.isEmail("@example.com"))
        assertFalse(StrUtils.isEmail("user@example"))
        assertFalse(StrUtils.isEmail("user @example.com"))
        assertFalse(StrUtils.isEmail(" user@example.com"))
    }

    @Test
    fun notNullStrMapsNullToEmpty() {
        assertEquals("", StrUtils.notNullStr(null))
    }

    @Test
    fun notNullStrReturnsTheSameInstanceOtherwise() {
        val value = "abc"
        assertSame(value, StrUtils.notNullStr(value))
        assertEquals("", StrUtils.notNullStr(""))
    }

    @Test
    fun strToIntParsesSignedIntegers() {
        assertEquals(42, StrUtils.strToInt("42", 0))
        assertEquals(-7, StrUtils.strToInt("-7", 0))
        assertEquals(5, StrUtils.strToInt("+5", 0))
        assertEquals(Int.MAX_VALUE, StrUtils.strToInt("2147483647", 0))
        assertEquals(Int.MIN_VALUE, StrUtils.strToInt("-2147483648", 0))
    }

    @Test
    fun strToIntRejectsWhatIntegerParsingRejects() {
        assertEquals(3, StrUtils.strToInt("", 3))
        assertEquals(3, StrUtils.strToInt("1.5", 3))
        assertEquals(3, StrUtils.strToInt(" 1", 3))
        assertEquals(3, StrUtils.strToInt("2147483648", 3))
        assertEquals(3, StrUtils.strToInt("-2147483649", 3))
    }

    @Test
    fun strToIntWithDefaultReturnsTheDefaultOnFailure() {
        assertEquals(9, StrUtils.strToInt(null, 9))
        assertEquals(-1, StrUtils.strToInt("x", -1))
        assertEquals(3, StrUtils.strToInt("99999999999", 3))
        assertEquals(12, StrUtils.strToInt("12", 9))
        assertEquals(0, StrUtils.strToInt("0", 9))
    }

    @Test
    fun isSameStrHandlesNulls() {
        assertTrue(StrUtils.isSameStr(null, null))
        assertFalse(StrUtils.isSameStr(null, "a"))
        assertFalse(StrUtils.isSameStr("a", null))
    }

    @Test
    fun isSameStrComparesByValueAndCase() {
        assertTrue(StrUtils.isSameStr("a", String(charArrayOf('a'))))
        assertTrue(StrUtils.isSameStr("", ""))
        assertFalse(StrUtils.isSameStr("a", "A"))
        assertFalse(StrUtils.isSameStr("a", "b"))
    }
}
