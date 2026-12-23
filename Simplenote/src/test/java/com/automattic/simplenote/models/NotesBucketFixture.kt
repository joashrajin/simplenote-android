package com.automattic.simplenote.models

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import com.automattic.simplenote.BackgroundWrites
import com.automattic.simplenote.SimperiumBuckets
import com.automattic.simplenote.SyncTimes
import com.simperium.Simperium
import com.simperium.android.PersistentStore
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketSchema
import com.simperium.client.Ghost
import com.simperium.client.GhostMissingException
import com.simperium.client.GhostStorageProvider
import com.simperium.client.Query
import com.simperium.client.User
import com.simperium.storage.StorageProvider.BucketStore
import org.json.JSONObject
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.concurrent.Executor

/**
 * The notes bucket as [SimperiumBuckets] wires it: Simperium's own Bucket over an in-memory store, with the
 * background pool replaced by [pool], so a test decides when and in which order held work runs. With a [database] the
 * notes are in Simperium's own SQLite store instead, and [store] is unused. [backgroundWrites] guards the bucket as in
 * the app.
 */
class NotesBucketFixture(database: SQLiteDatabase? = null, backgroundWrites: BackgroundWrites = BackgroundWrites()) {
    val pool = HeldPool()
    val store = NoteStore()
    val ghosts = GhostStore()
    val channel = mock<Bucket.Channel>()
    val bucket: Bucket<Note>
    val noteSyncTimes: SyncTimes<Note>
    private lateinit var bucketStore: BucketStore<Note>

    init {
        val preferences = mock<SharedPreferences>()
        whenever(preferences.all).thenReturn(emptyMap<String, Any>())
        val context = mock<Context>()
        whenever(context.getSharedPreferences(any(), any())).thenReturn(preferences)
        val simperium = mock<Simperium>()
        whenever(simperium.bucket(any<Note.Schema>())).thenAnswer { call ->
            val schema = call.getArgument<Note.Schema>(0)
            store.schema = schema
            bucketStore = backgroundWrites.guard(
                database?.let { PersistentStore(it).createStore(Note.BUCKET_NAME, schema) } ?: store
            )
            Bucket(
                backgroundWrites.guard(pool),
                Note.BUCKET_NAME,
                schema,
                User().apply { accessToken = "token" },
                bucketStore,
                backgroundWrites.guard(ghosts),
            ).apply {
                setChannel(channel)
                bucketStore.prepare(this)
            }
        }
        whenever(simperium.bucket(any<Tag.Schema>())).thenReturn(mock<Bucket<Tag>>())
        whenever(simperium.bucket(any<Preferences.Schema>())).thenReturn(mock<Bucket<Preferences>>())
        whenever(simperium.bucket(any<Account.Schema>())).thenReturn(mock<Bucket<Account>>())
        val buckets = SimperiumBuckets(context, simperium)
        bucket = buckets.notes
        noteSyncTimes = buckets.noteSyncTimes
    }

    /** A note stored and synced as [content] before the test starts. */
    fun addSyncedNote(key: String, content: String, change: Note.() -> Unit = {}) {
        val note = bucket.newObject(key)
        note.content = content
        note.change()
        val json = note.properties.toString()
        ghosts.saveGhost(bucket, Ghost(key, 1, JSONObject(json)))
        bucketStore.save(note, key, json, bucket.schema.indexesFor(note))
    }

    fun storedContent(key: String): String? = store.rows[key]?.let { JSONObject(it).getString(Note.CONTENT_PROPERTY) }

    /** Holds every task until the test runs it, unless [holds] is off. */
    class HeldPool : Executor {
        private val held = ArrayList<Runnable>()
        var holds = true

        override fun execute(task: Runnable) {
            if (holds) held.add(task) else task.run()
        }

        fun runNext() = held.removeAt(0).run()

        fun runAll() {
            while (held.isNotEmpty()) {
                runNext()
            }
        }

        fun runNewest() = held.removeAt(held.lastIndex).run()

        /** The newest task first, as two pool threads can end up running them. */
        fun runAllNewestFirst() {
            while (held.isNotEmpty()) {
                runNewest()
            }
        }
    }

    class NoteStore : BucketStore<Note> {
        lateinit var schema: BucketSchema<Note>
        val rows = LinkedHashMap<String, String>()

        /** Runs after each read of a note, as another thread's work can. */
        var afterRead: () -> Unit = {}

        override fun prepare(bucket: Bucket<Note>?) = Unit

        override fun save(note: Note, key: String, json: String, indexes: MutableList<BucketSchema.Index>?) {
            rows[key] = json
        }

        override fun delete(note: Note) {
            rows.remove(note.simperiumKey)
        }

        override fun reset() = rows.clear()

        override fun get(key: String): Note =
            schema.buildWithDefaults(key, JSONObject(rows[key] ?: throw BucketObjectMissingException()))
                .also { afterRead() }

        override fun all(): Bucket.ObjectCursor<Note> {
            val keys = rows.keys.toList()
            var position = -1
            val cursor = mock<Bucket.ObjectCursor<Note>>()
            whenever(cursor.moveToNext()).thenAnswer { ++position < keys.size }
            whenever(cursor.simperiumKey).thenAnswer { keys[position] }
            whenever(cursor.getObject()).thenAnswer { get(keys[position]) }
            return cursor
        }

        override fun search(query: Query<Note>?): Bucket.ObjectCursor<Note> = all()

        override fun count(query: Query<Note>?): Int = rows.size
    }

    class GhostStore : GhostStorageProvider {
        private val ghosts = HashMap<String, Ghost>()

        /** Runs before each read of a ghost. A cursor reads one for each of its notes. */
        var beforeRead: () -> Unit = {}

        /** Runs at the end of each write of a ghost. */
        var afterSave: () -> Unit = {}

        private var changeVersion: String? = null

        override fun hasChangeVersion(bucket: Bucket<*>?) = changeVersion != null
        override fun hasChangeVersion(bucket: Bucket<*>?, version: String?) = changeVersion == version
        override fun getChangeVersion(bucket: Bucket<*>?): String? = changeVersion
        override fun setChangeVersion(bucket: Bucket<*>?, version: String?) {
            changeVersion = version
        }

        override fun hasGhost(bucket: Bucket<*>?, key: String) = key in ghosts
        override fun getGhost(bucket: Bucket<*>?, key: String): Ghost {
            beforeRead()
            return ghosts[key] ?: throw GhostMissingException()
        }

        override fun getGhostVersion(bucket: Bucket<*>?, key: String): Int = getGhost(bucket, key).version
        override fun saveGhost(bucket: Bucket<*>?, ghost: Ghost) {
            ghosts[ghost.simperiumKey] = ghost
            afterSave()
        }

        override fun deleteGhost(bucket: Bucket<*>?, key: String) {
            ghosts.remove(key)
        }

        override fun resetBucket(bucket: Bucket<*>?) {
            ghosts.clear()
            changeVersion = null
        }
    }
}
