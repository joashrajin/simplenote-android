package com.automattic.simplenote.repositories

import com.simperium.client.Bucket
import com.simperium.client.BucketObject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

internal fun <T : BucketObject, E : Any> Bucket<T>.changeFlow(
    onSave: (T) -> E? = { null },
    onDelete: (T) -> E? = { null },
    onNetworkChange: (Bucket.ChangeType, String?) -> E? = { _, _ -> null },
    initialValue: E? = null,
    onAttach: (() -> Unit)? = null,
    onDetach: (() -> Unit)? = null,
): Flow<E> = callbackFlow {
    val onSaveListener = Bucket.OnSaveObjectListener<T> { _, obj ->
        onSave(obj)?.let(::trySend)
    }
    val onDeleteListener = Bucket.OnDeleteObjectListener<T> { _, obj ->
        onDelete(obj)?.let(::trySend)
    }
    val onNetworkChangeListener = Bucket.OnNetworkChangeListener<T> { _, type, key ->
        onNetworkChange(type, key)?.let(::trySend)
    }

    addOnSaveObjectListener(onSaveListener)
    addOnDeleteObjectListener(onDeleteListener)
    addOnNetworkChangeListener(onNetworkChangeListener)
    onAttach?.invoke()
    if (initialValue != null) {
        trySend(initialValue)
    }

    awaitClose {
        removeOnSaveObjectListener(onSaveListener)
        removeOnDeleteObjectListener(onDeleteListener)
        removeOnNetworkChangeListener(onNetworkChangeListener)
        onDetach?.invoke()
    }
}

internal fun <T : BucketObject, E : Any> Bucket<T>.changeSignals(
    value: E,
    emitInitial: Boolean = false,
    onAttach: (() -> Unit)? = null,
    onDetach: (() -> Unit)? = null,
): Flow<E> = changeFlow(
    onSave = { value },
    onDelete = { value },
    onNetworkChange = { _, _ -> value },
    initialValue = if (emitInitial) value else null,
    onAttach = onAttach,
    onDetach = onDetach,
)
