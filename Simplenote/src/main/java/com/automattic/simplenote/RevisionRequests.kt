package com.automattic.simplenote

import com.simperium.client.Bucket
import com.simperium.client.Channel
import com.simperium.client.Syncable
import org.json.JSONObject
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Lets several loads of note versions be open at once. Simperium keeps them in a list, goes through it for each answer
 * and takes a finished load out while doing so, which throws for the next one. It also asks for each version once per
 * load, and puts an answer that no load takes in the bucket.
 */
internal class RevisionRequests {
    private class Load(val key: String, val sinceVersion: Int) {
        private val answered = ConcurrentHashMap<Int, Boolean>()

        fun setAnswered(version: Int) {
            answered[version] = true
        }

        // As Simperium decides whether a load takes an answer.
        fun isMissing(key: String, version: Int) =
            key == this.key && version < sinceVersion && !answered.containsKey(version)
    }

    // What is known of a load, by what Simperium keeps in a list for it. A load is open only while that is in the list,
    // which Simperium can also empty at once, so an entry here doesn't say so. It goes when the list lets go of it.
    private val loads = Collections.synchronizedMap(WeakHashMap<Any, Load>())
    private val lists = CopyOnWriteArrayList<List<Any>>()

    // The load that this thread is starting. Simperium sends all of a load's requests from the thread that starts it.
    private val starting = ThreadLocal<Load>()

    private inner class Loads : CopyOnWriteArrayList<Any>() {
        // Known before it is in the list, so it is never there as a stranger.
        override fun add(element: Any): Boolean {
            starting.get()?.let { loads[element] = it }

            return super.add(element)
        }
    }

    private fun openLoads(): List<Load> = lists.flatMap { list -> list.mapNotNull { loads[it] } }

    /** [channel], or as it is if Simperium's list can't be replaced, and then nothing here applies to it. */
    fun guard(channel: Bucket.Channel): Bucket.Channel {
        val isReplaced = channel is Channel && runCatching {
            val field = Channel::class.java.getDeclaredField(LOADS_FIELD)
            field.isAccessible = true
            val list = Loads()
            field.set(channel, list)
            lists.add(list)
        }.isSuccess

        if (!isReplaced) return channel

        return object : Bucket.Channel by channel {
            override fun getRevisions(
                key: String,
                sinceVersion: Int,
                max: Int,
                callbacks: Bucket.RevisionsRequestCallbacks<Syncable>,
            ) {
                val load = Load(key, sinceVersion)
                starting.set(load)

                try {
                    channel.getRevisions(key, sinceVersion, max, noting(load, callbacks))
                } finally {
                    starting.remove()
                }
            }
        }
    }

    private fun noting(load: Load, callbacks: Bucket.RevisionsRequestCallbacks<Syncable>) =
        object : Bucket.RevisionsRequestCallbacks<Syncable> by callbacks {
            override fun onRevision(key: String, version: Int, data: JSONObject) {
                load.setAnswered(version)
                callbacks.onRevision(key, version, data)
            }
        }

    /** The requests and answers of one connection. A request is "channel:e:key.version", and so starts its answer. */
    inner class Connection {
        private val asked = ConcurrentHashMap<String, Boolean>()

        // How many of Simperium's own requests have no answer yet. What they get belongs in the bucket.
        private val own = mutableMapOf<String, Int>()

        fun send(request: String) {
            if (starting.get() == null) {
                synchronized(own) { own[request] = (own[request] ?: 0) + 1 }
            } else {
                asked[request] = true
            }
        }

        /** Whether an open load still needs what [request] asks for. */
        fun isForALoad(request: String): Boolean {
            val (key, version) = request.split(':', limit = 3).last().let {
                it.substringBeforeLast('.') to (it.substringAfterLast('.').toIntOrNull() ?: 0)
            }

            return asked.containsKey(request) && openLoads().any { it.isMissing(key, version) }
        }

        /**
         * Runs [deliver] for [answer], unless it answers what a load asked for, no open load is missing that version,
         * and Simperium didn't ask for it either.
         */
        fun receive(answer: String, deliver: () -> Unit) {
            val request = answer.substringBefore('\n')

            if (!asked.containsKey(request)) {
                countOwnAnswer(request)
                deliver()
                return
            }

            val (key, version) = request.split(':', limit = 3).last().let {
                it.substringBeforeLast('.') to (it.substringAfterLast('.').toIntOrNull() ?: 0)
            }

            if (isForALoad(request) || countOwnAnswer(request)) {
                deliver()

                // A version that the server doesn't have is one that no load gets told of.
                if (answer.substringAfter('\n') == NO_SUCH_VERSION) {
                    openLoads().filter { it.key == key }.forEach { it.setAnswered(version) }
                }
            }
        }

        private fun countOwnAnswer(request: String): Boolean = synchronized(own) {
            val count = own[request] ?: return false
            if (count > 1) own[request] = count - 1 else own.remove(request)

            true
        }
    }

    private companion object {
        const val LOADS_FIELD = "revisionCollectors"
        const val NO_SUCH_VERSION = "?"
    }
}
