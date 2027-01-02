package com.automattic.simplenote

import android.content.BroadcastReceiver
import com.automattic.simplenote.search.NoteFilter
import com.automattic.simplenote.search.NoteSearchProjection
import com.automattic.simplenote.search.SortOrder
import com.automattic.simplenote.utils.PrefUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class WidgetStreamsTest {

    @Test
    fun aFailedWidgetUpdateIsNotLeftUncaughtAndFinishesTheBroadcast() {
        val finished = CountDownLatch(1)
        val pendingResult = mock<BroadcastReceiver.PendingResult> { on { finish() } doAnswer { finished.countDown() } }
        val uncaught = AtomicReference<Throwable>()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, exception -> uncaught.set(exception) }

        try {
            WidgetStreams.runAsync(pendingResult) { throw IllegalStateException("database") }
            assertTrue(finished.await(10, TimeUnit.SECONDS))
            // The handler hears of it after the coroutine's finally.
            Thread.sleep(200)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }

        assertNull(uncaught.get())
    }

    @Test
    fun widgetListRequestReproducesTheLegacyWidgetQueryShape() {
        val request = WidgetStreams.widgetListRequest(PrefUtils.DATE_MODIFIED_DESCENDING)

        assertEquals(NoteFilter.AllNotes, request.filter)
        assertNull(request.rawSearch)
        assertEquals(SortOrder.MODIFIED_DESC, request.sort)
        assertTrue(request.pinnedFirst)
        assertEquals(NoteSearchProjection.FULL, request.projection)
        assertNull(request.limit)
    }

    @Test
    fun widgetListRequestPropagatesOptionalLimit() {
        val bounded = WidgetStreams.widgetListRequest(PrefUtils.DATE_MODIFIED_DESCENDING, limit = 100)
        assertEquals(100, bounded.limit)
    }

    @Test
    fun widgetListRequestMapsEverySortPreference() {
        assertEquals(SortOrder.MODIFIED_DESC, WidgetStreams.widgetListRequest(PrefUtils.DATE_MODIFIED_DESCENDING).sort)
        assertEquals(SortOrder.MODIFIED_ASC, WidgetStreams.widgetListRequest(PrefUtils.DATE_MODIFIED_ASCENDING).sort)
        assertEquals(SortOrder.CREATED_DESC, WidgetStreams.widgetListRequest(PrefUtils.DATE_CREATED_DESCENDING).sort)
        assertEquals(SortOrder.CREATED_ASC, WidgetStreams.widgetListRequest(PrefUtils.DATE_CREATED_ASCENDING).sort)
        assertEquals(SortOrder.CONTENT_ASC, WidgetStreams.widgetListRequest(PrefUtils.ALPHABETICAL_ASCENDING).sort)
        assertEquals(SortOrder.CONTENT_DESC, WidgetStreams.widgetListRequest(PrefUtils.ALPHABETICAL_DESCENDING).sort)
    }

    @Test
    fun widgetListRequestIncludesRawSearchWhenProvided() {
        val request = WidgetStreams.widgetListRequest(PrefUtils.DATE_MODIFIED_DESCENDING, "groceries")

        assertEquals(NoteFilter.AllNotes, request.filter)
        assertEquals("groceries", request.rawSearch)
        assertEquals(SortOrder.MODIFIED_DESC, request.sort)
        assertTrue(request.pinnedFirst)
        assertEquals(NoteSearchProjection.FULL, request.projection)
    }

    @Test
    fun widgetPickerRequestUsesLightweightProjectionAndPreservesSearchAndSort() {
        val request = WidgetStreams.widgetPickerRequest(PrefUtils.ALPHABETICAL_ASCENDING, "groceries")

        assertEquals(NoteFilter.AllNotes, request.filter)
        assertEquals("groceries", request.rawSearch)
        assertEquals(SortOrder.CONTENT_ASC, request.sort)
        assertTrue(request.pinnedFirst)
        assertEquals(NoteSearchProjection.TITLE_AND_PREVIEW, request.projection)
    }
}
