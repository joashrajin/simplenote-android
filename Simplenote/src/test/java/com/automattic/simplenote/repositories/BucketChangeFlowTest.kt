package com.automattic.simplenote.repositories

import com.automattic.simplenote.models.Tag
import com.simperium.client.Bucket
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.same
import org.mockito.kotlin.verify

@OptIn(ExperimentalCoroutinesApi::class)
class BucketChangeFlowTest {

    private val bucket: Bucket<Tag> = mock()

    @Test
    fun changeFlowRegistersListenersInOrderBeforeOnAttachAndInitialValueAndRemovesExactInstancesOnCancel() = runTest {
        val events = mutableListOf<String>()
        val emissions = mutableListOf<String>()
        val job = backgroundScope.launch {
            bucket.changeFlow(
                onSave = { tag -> "saved:${tag.simperiumKey}" },
                onDelete = { tag -> "deleted:${tag.simperiumKey}" },
                onNetworkChange = { type, key -> "network:$type:$key" },
                initialValue = "initial",
                onAttach = { events.add("attach") },
                onDetach = { events.add("detach") },
            ).collect { value ->
                events.add("emit:$value")
                emissions.add(value)
            }
        }
        runCurrent()

        inOrder(bucket).apply {
            verify(bucket).addOnSaveObjectListener(any())
            verify(bucket).addOnDeleteObjectListener(any())
            verify(bucket).addOnNetworkChangeListener(any())
        }
        assertEquals(listOf("attach", "emit:initial"), events)
        assertEquals(listOf("initial"), emissions)

        val saveListener = argumentCaptor<Bucket.OnSaveObjectListener<Tag>>().run {
            verify(bucket).addOnSaveObjectListener(capture())
            firstValue
        }
        val deleteListener = argumentCaptor<Bucket.OnDeleteObjectListener<Tag>>().run {
            verify(bucket).addOnDeleteObjectListener(capture())
            firstValue
        }
        val networkListener = argumentCaptor<Bucket.OnNetworkChangeListener<Tag>>().run {
            verify(bucket).addOnNetworkChangeListener(capture())
            firstValue
        }

        saveListener.onSaveObject(bucket, Tag("t1"))
        deleteListener.onDeleteObject(bucket, Tag("t2"))
        networkListener.onNetworkChange(bucket, Bucket.ChangeType.MODIFY, "t3")
        runCurrent()

        assertEquals(
            listOf("initial", "saved:t1", "deleted:t2", "network:MODIFY:t3"),
            emissions,
        )

        verify(bucket, never()).removeOnSaveObjectListener(any())
        job.cancel()
        runCurrent()

        inOrder(bucket).apply {
            verify(bucket).removeOnSaveObjectListener(same(saveListener))
            verify(bucket).removeOnDeleteObjectListener(same(deleteListener))
            verify(bucket).removeOnNetworkChangeListener(same(networkListener))
        }
        assertEquals("detach", events.last())
    }

    @Test
    fun changeFlowDropsCallbacksWhoseMapperReturnsNull() = runTest {
        val emissions = mutableListOf<String>()
        val job = backgroundScope.launch {
            bucket.changeFlow(
                onSave = { tag -> if (tag.simperiumKey == "keep") "saved:keep" else null },
                onDelete = { tag -> if (tag.simperiumKey == "keep") "deleted:keep" else null },
                onNetworkChange = { _, key -> if (key == "keep") "network:keep" else null },
            ).collect { emissions.add(it) }
        }
        runCurrent()

        val saveListener = argumentCaptor<Bucket.OnSaveObjectListener<Tag>>().run {
            verify(bucket).addOnSaveObjectListener(capture())
            firstValue
        }
        val deleteListener = argumentCaptor<Bucket.OnDeleteObjectListener<Tag>>().run {
            verify(bucket).addOnDeleteObjectListener(capture())
            firstValue
        }
        val networkListener = argumentCaptor<Bucket.OnNetworkChangeListener<Tag>>().run {
            verify(bucket).addOnNetworkChangeListener(capture())
            firstValue
        }

        saveListener.onSaveObject(bucket, Tag("ignore"))
        deleteListener.onDeleteObject(bucket, Tag("ignore"))
        networkListener.onNetworkChange(bucket, Bucket.ChangeType.MODIFY, null)
        networkListener.onNetworkChange(bucket, Bucket.ChangeType.MODIFY, "ignore")
        runCurrent()
        assertEquals(emptyList<String>(), emissions)

        saveListener.onSaveObject(bucket, Tag("keep"))
        deleteListener.onDeleteObject(bucket, Tag("keep"))
        networkListener.onNetworkChange(bucket, Bucket.ChangeType.INSERT, "keep")
        runCurrent()
        assertEquals(listOf("saved:keep", "deleted:keep", "network:keep"), emissions)

        job.cancel()
        runCurrent()
    }

    @Test
    fun changeFlowInvokesOnDetachAfterRemovingAllListeners() = runTest {
        var detached = false
        val onDetach = {
            verify(bucket).removeOnSaveObjectListener(any())
            verify(bucket).removeOnDeleteObjectListener(any())
            verify(bucket).removeOnNetworkChangeListener(any())
            detached = true
        }

        val firstValue = bucket.changeFlow(
            initialValue = "ready",
            onDetach = onDetach,
        ).first()

        assertEquals("ready", firstValue)
        assertEquals(true, detached)
    }

    @Test
    fun changeSignalsEmitsConfiguredValueForAllListenersAndOptionalInitialEmission() = runTest {
        val lifecycle = mutableListOf<String>()
        val emissions = mutableListOf<Boolean>()
        val job = backgroundScope.launch {
            bucket.changeSignals(
                value = true,
                emitInitial = true,
                onAttach = { lifecycle.add("attach") },
                onDetach = { lifecycle.add("detach") },
            ).collect { emissions.add(it) }
        }
        runCurrent()

        val saveListener = argumentCaptor<Bucket.OnSaveObjectListener<Tag>>().run {
            verify(bucket).addOnSaveObjectListener(capture())
            firstValue
        }
        val deleteListener = argumentCaptor<Bucket.OnDeleteObjectListener<Tag>>().run {
            verify(bucket).addOnDeleteObjectListener(capture())
            firstValue
        }
        val networkListener = argumentCaptor<Bucket.OnNetworkChangeListener<Tag>>().run {
            verify(bucket).addOnNetworkChangeListener(capture())
            firstValue
        }

        saveListener.onSaveObject(bucket, Tag("t1"))
        deleteListener.onDeleteObject(bucket, Tag("t2"))
        networkListener.onNetworkChange(bucket, Bucket.ChangeType.INDEX, null)
        runCurrent()

        assertEquals(listOf(true, true, true, true), emissions)

        job.cancel()
        runCurrent()
        assertEquals(listOf("attach", "detach"), lifecycle)
    }

    @Test
    fun changeSignalsDoesNotEmitInitiallyByDefault() = runTest {
        val emissions = mutableListOf<Unit>()
        val job = backgroundScope.launch {
            bucket.changeSignals(Unit).collect { emissions.add(it) }
        }
        runCurrent()

        assertEquals(emptyList<Unit>(), emissions)

        val saveListener = argumentCaptor<Bucket.OnSaveObjectListener<Tag>>().run {
            verify(bucket).addOnSaveObjectListener(capture())
            firstValue
        }
        saveListener.onSaveObject(bucket, Tag("t1"))
        runCurrent()

        assertEquals(listOf(Unit), emissions)
        job.cancel()
        runCurrent()
    }
}
