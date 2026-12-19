package com.automattic.simplenote.utils

import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.View
import android.widget.AdapterView
import android.widget.LinearLayout.LayoutParams
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.utils.TagsMultiAutoCompleteTextView.OnTagAddedListener
import com.simperium.client.Bucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TagsMultiAutoCompleteTextViewTest {
    @Test
    fun enterSequenceNotifiesOnceAfterInputIsCleared() {
        val input = createInput("tag")

        assertTrue(input.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        assertTrue(input.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 1)))
        assertTrue(input.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)))

        assertEquals(listOf("tag"), input.notifications)
    }

    @Test
    fun typingSpaceSavesTagAndNotifiesCanonicalName() {
        val listener = mock<OnTagAddedListener>()
        val input = createPlainInput("tag")
        input.setBucketTag(canonicalBucket("tag", "canonical"))
        input.setOnTagAddedListener(listener)

        input.append(" ")

        verify(listener).onTagAdded("canonical")
    }

    @Test
    fun tooLongTagTrimsTextAndDelegatesToListenerWithoutBlockingDialog() {
        val listener = mock<OnTagAddedListener>()
        val longTag = "a".repeat(MAX_ENCODED_TAG_LENGTH + 1)
        val input = createPlainInput(" $longTag")
        input.setOnTagAddedListener(listener)

        assertTrue(input.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))

        assertEquals(longTag, input.text.toString())
        assertEquals(longTag.length, input.selectionEnd)
        verify(listener).onTagAdded(longTag)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(ShadowDialog.getLatestDialog())
    }

    @Test
    fun emptyAndNonEmptyTextToggleLayoutParams() {
        val input = createPlainInput("")

        assertEquals(LayoutParams.MATCH_PARENT, input.layoutParams.width)
        assertEquals(LayoutParams.WRAP_CONTENT, input.layoutParams.height)

        input.setText("tag")

        assertEquals(LayoutParams.WRAP_CONTENT, input.layoutParams.width)
        assertEquals(LayoutParams.WRAP_CONTENT, input.layoutParams.height)
    }

    @Test
    fun onItemClickNotifiesListenerWithCanonicalTag() {
        val listener = mock<OnTagAddedListener>()
        val input = createPlainInput("tag")
        input.setBucketTag(canonicalBucket("tag", "canonical"))
        input.setOnTagAddedListener(listener)

        input.onItemClick(mock<AdapterView<*>>(), mock<View>(), 0, 0)

        verify(listener).onTagAdded("canonical")
    }

    @Test
    fun nullCanonicalTagReachesListenerWithoutThrowing() {
        val listener = mock<OnTagAddedListener>()
        val input = createPlainInput("tag")
        input.setBucketTag(canonicalBucket("tag", null))
        input.setOnTagAddedListener(listener)

        input.onItemClick(mock<AdapterView<*>>(), mock<View>(), 0, 0)

        verify(listener).onTagAdded(null)
    }

    @Test
    fun clearingTagAddedListenerStopsNotifications() {
        val listener = mock<OnTagAddedListener>()
        val input = createPlainInput("tag")
        input.setOnTagAddedListener(listener)

        input.setOnTagAddedListener(null)
        input.notifyTagsChanged("tag")

        verify(listener, never()).onTagAdded(any())
    }

    private fun createInput(text: String): RecordingTagInput {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return RecordingTagInput(ContextThemeWrapper(context, R.style.Theme_Simplestyle)).apply {
            setText(text)
        }
    }

    private fun createPlainInput(text: String): TagsMultiAutoCompleteTextView {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return TagsMultiAutoCompleteTextView(ContextThemeWrapper(context, R.style.Theme_Simplestyle)).apply {
            setText(text)
        }
    }

    private fun canonicalBucket(lexical: String, canonical: String?): Bucket<Tag> {
        val bucket = mock<Bucket<Tag>>()
        val tag = mock<Tag>()
        whenever(bucket.getObject(TagUtils.hashTag(lexical))).thenReturn(tag)
        whenever(tag.name).thenReturn(canonical)
        return bucket
    }

    private class RecordingTagInput(context: Context) : TagsMultiAutoCompleteTextView(context) {
        val notifications = mutableListOf<String>()

        override fun notifyTagsChanged() {
            notifications += text.toString().trim()
            setText("")
        }
    }

    private companion object {
        const val MAX_ENCODED_TAG_LENGTH = 256
    }
}
