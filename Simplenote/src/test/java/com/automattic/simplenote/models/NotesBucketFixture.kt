package com.automattic.simplenote.models

import android.content.Context
import android.content.SharedPreferences
import android.database.CursorWrapper
import android.database.sqlite.SQLiteBlobTooBigException
import android.database.sqlite.SQLiteDatabase
import com.automattic.simplenote.BackgroundWrites
import com.automattic.simplenote.SimperiumBuckets
import com.simperium.Simperium
import com.simperium.android.PersistentStore
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.BucketSchema
import com.simperium.client.ClientFactory
import com.simperium.client.Ghost
import com.simperium.client.GhostMissingException
import com.simperium.client.GhostStorageProvider
import com.simperium.client.Query
import com.simperium.client.User
import com.simperium.storage.StorageProvider
import com.simperium.storage.StorageProvider.BucketStore
import org.json.JSONObject
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.Executor

/**
 * The notes bucket as [SimperiumBuckets] wires it: Simperium's own Bucket over an in-memory store, with the
 * background pool replaced by [pool], so a test decides when and in which order held work runs. With a [database] the
 * notes are in Simperium's own SQLite store instead, and [store] is unused. [backgroundWrites] guards the bucket as in
 * the app.
 */
class NotesBucketFixture(
    val database: SQLiteDatabase? = null,
    backgroundWrites: BackgroundWrites = BackgroundWrites(),
    /** Goes between the guard of the store of notes and the store, to fail its writes. */
    storeFault: (BucketStore<Note>) -> BucketStore<Note> = { it },
    /** What the write queue is given for the writes it makes itself. It has none without this. */
    changeThreadWrites: ChangeThreadWrites? = null,
) {
    val pool = HeldPool()
    val store = NoteStore()
    val ghosts = GhostStore()
    val channel = mock<Bucket.Channel>()
    val bucket: Bucket<Note>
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
            val stores = mock<StorageProvider>()
            val underlying = database?.let { PersistentStore(it).createStore(Note.BUCKET_NAME, schema) } ?: store
            whenever(stores.createStore(Note.BUCKET_NAME, schema)).thenReturn(storeFault(underlying))
            // Through the factory, as in the app, so that the guard knows the store by its bucket's name.
            val factory = mock<ClientFactory> { on { buildStorageProvider() } doReturn stores }
            bucketStore = backgroundWrites.guard(factory, database).buildStorageProvider()
                .createStore(Note.BUCKET_NAME, schema)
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
        bucket = SimperiumBuckets(context, simperium, changeThreadWrites = changeThreadWrites).notes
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

    /** Makes the store's queries fail at their first row, or with [stopsShort] end there, as Android 8.1's can. */
    fun searchAsOnAndroid81(stopsShort: Boolean) {
        val storage = ReflectionHelpers.getField<BucketStore<Note>>(bucket, "mStorage")
        ReflectionHelpers.setField(bucket, "mStorage", object : BucketStore<Note> by storage {
            override fun search(query: Query<Note>?): Bucket.ObjectCursor<Note> {
                val rows = storage.search(query)
                return object : CursorWrapper(rows), Bucket.ObjectCursor<Note> {
                    override fun getSimperiumKey(): String = rows.simperiumKey

                    override fun moveToNext() = !stopsShort && rows.moveToNext()

                    override fun getObject(): Note =
                        throw IllegalStateException("Couldn't read row 1, col 3 from CursorWindow.")
                }
            }
        })
    }

    /** Makes a walk over every note end before its last row, as Android 8.1's can at a row too long to read. */
    fun walkStopsShortAsOnAndroid81() {
        val storage = ReflectionHelpers.getField<BucketStore<Note>>(bucket, "mStorage")
        ReflectionHelpers.setField(bucket, "mStorage", object : BucketStore<Note> by storage {
            override fun all(): Bucket.ObjectCursor<Note> {
                val rows = storage.all()
                return object : CursorWrapper(rows), Bucket.ObjectCursor<Note> {
                    override fun getSimperiumKey(): String = rows.simperiumKey

                    override fun getObject(): Note = rows.getObject()

                    override fun moveToNext() = position < count - 2 && rows.moveToNext()
                }
            }
        })
    }

    fun storedContent(key: String): String? = store.rows[key]?.let { JSONObject(it).getString(Note.CONTENT_PROPERTY) }

    /** Holds every task until the test runs it, unless [holds] is off. */
    class HeldPool : Executor {
        private val held = ArrayList<Runnable>()
        var holds = true

        /** Runs as a task is handed over, on the thread that saves. */
        var beforeHold: () -> Unit = {}

        override fun execute(task: Runnable) {
            beforeHold()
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

        /** Runs before each write of a note, and can fail it as a database does. */
        var beforeSave: (Note) -> Unit = {}

        override fun prepare(bucket: Bucket<Note>?) = Unit

        override fun save(note: Note, key: String, json: String, indexes: MutableList<BucketSchema.Index>?) {
            beforeSave(note)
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

        /** Told the key of each ghost that is read. */
        var onRead: (String) -> Unit = {}

        /** A note whose synced copy is longer than a cursor window, which the in-memory store has to pretend. */
        var tooLong: String? = null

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
            onRead(key)
            if (key == tooLong) throw SQLiteBlobTooBigException()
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
