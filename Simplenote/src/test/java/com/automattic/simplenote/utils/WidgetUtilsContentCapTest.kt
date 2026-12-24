package com.automattic.simplenote.utils

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The single-note widgets send their body through [WidgetUtils.capWidgetContent], so a huge note can't push the
 * RemoteViews update past the binder transaction limit.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WidgetUtilsContentCapTest {
    private val max = WidgetUtils.MAX_WIDGET_CONTENT_CHARS

    @Test
    fun shortBodyIsSentWhole() {
        val content = "- [ ] Buy milk\n- [x] Ship release\nSome notes"

        assertEquals(content, WidgetUtils.capWidgetContent(content))
    }

    @Test
    fun bodyExactlyAtTheCapIsSentWhole() {
        val content = "a".repeat(max)

        assertEquals(content, WidgetUtils.capWidgetContent(content))
    }

    @Test
    fun hugeBodyIsCutToItsStart() {
        val visible = "- [ ] Buy milk\nSecond line\n"
        val content = visible + "x".repeat(1_000_000)

        val capped = WidgetUtils.capWidgetContent(content)

        assertEquals(max, capped.length)
        assertTrue(capped.startsWith(visible))
        assertEquals(content.substring(0, max), capped)
    }

    @Test
    fun cutNeverSplitsASurrogatePair() {
        val emoji = "😀"
        val content = "a".repeat(max - 1) + emoji + "b".repeat(100)

        val capped = WidgetUtils.capWidgetContent(content)

        assertEquals(max - 1, capped.length)
        assertFalse(Character.isHighSurrogate(capped.last()))
    }

    @Test
    fun cutKeepsAWholeSurrogatePairThatEndsAtTheCap() {
        val emoji = "😀"
        val content = "a".repeat(max - 2) + emoji + "b".repeat(100)

        val capped = WidgetUtils.capWidgetContent(content)

        assertEquals(max, capped.length)
        assertTrue(capped.endsWith(emoji))
    }
}
