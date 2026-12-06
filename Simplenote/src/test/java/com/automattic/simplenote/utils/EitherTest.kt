package com.automattic.simplenote.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test

class EitherTest {
    @Test
    fun `fold on Left calls only the left function with the left value`() {
        val calls = mutableListOf<String>()

        val result = Either.Left("problem").fold(
            fnL = { calls += "left:$it"; 42 },
            fnR = { calls += "right:$it"; 0 }
        )

        assertEquals(42, result)
        assertEquals(listOf("left:problem"), calls)
    }

    @Test
    fun `fold on Right calls only the right function with the right value`() {
        val calls = mutableListOf<String>()

        val result = Either.Right(7).fold(
            fnL = { calls += "left:$it"; 0 },
            fnR = { calls += "right:$it"; it * 2 }
        )

        assertEquals(14, result)
        assertEquals(listOf("right:7"), calls)
    }

    @Test
    fun `map on Right applies the function and wraps its result in Right`() {
        assertEquals(Either.Right(4), Either.Right("note").map { it.length })
    }

    @Test
    fun `map on Left returns the same Left without calling the function`() {
        val left = Either.Left("error")

        val mapped = left.map { throw AssertionError("Left must not be mapped") }

        assertSame(left, mapped)
    }

    @Test
    fun `left and right expose their values through component accessors`() {
        assertEquals("error", Either.Left("error").l)
        assertEquals(9, Either.Right(9).r)
    }

    @Test
    fun `instances with the same side and value are equal`() {
        assertEquals(Either.Left("error"), Either.Left("error"))
        assertEquals(Either.Right(3), Either.Right(3))
        assertEquals(Either.Left("error").hashCode(), Either.Left("error").hashCode())
    }

    @Test
    fun `instances with different sides or values are not equal`() {
        assertNotEquals(Either.Left("error"), Either.Right("error"))
        assertNotEquals(Either.Left("a"), Either.Left("b"))
    }
}
