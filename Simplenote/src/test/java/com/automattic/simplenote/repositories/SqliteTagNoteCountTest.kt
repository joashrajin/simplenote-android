package com.automattic.simplenote.repositories

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.NoteIndexer
import com.automattic.simplenote.models.Tag
import com.simperium.android.GuardedAndroidClient
import com.simperium.android.PersistentStore
import com.simperium.client.Bucket
import com.simperium.client.BucketSchema
import com.simperium.client.Ghost
import com.simperium.client.GhostStorageProvider
import com.simperium.client.User
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SqliteTagNoteCountTest {
    private lateinit var database: SQLiteDatabase
    private lateinit var noteDeserializations: AtomicInteger
    private lateinit var notesBucket: Bucket<Note>
    private lateinit var tagsBucket: Bucket<Tag>
    private lateinit var sqliteRepository: SimperiumTagsRepository
    private lateinit var fallbackRepository: SimperiumTagsRepository

    @Before
    fun setUp() {
        database = SQLiteDatabase.create(null)
        val persistentStore = PersistentStore(database)
        val ghosts = mock<GhostStorageProvider> {
            on { getGhost(any(), any()) } doAnswer { Ghost(it.getArgument<String>(1)) }
        }
        val directExecutor = Executor { it.run() }

        noteDeserializations = AtomicInteger(0)
        val noteSchema = CountingNoteSchema(noteDeserializations)
        val notesStore = persistentStore.createStore(Note.BUCKET_NAME, noteSchema)
        notesBucket = Bucket(directExecutor, Note.BUCKET_NAME, noteSchema, User(), notesStore, ghosts)
        notesBucket.setChannel(mock())
        notesStore.prepare(notesBucket)

        val tagSchema = Tag.Schema()
        val tagsStore = persistentStore.createStore(tagSchema.remoteName, tagSchema)
        tagsBucket = Bucket(directExecutor, tagSchema.remoteName, tagSchema, User(), tagsStore, ghosts)
        tagsBucket.setChannel(mock())
        tagsStore.prepare(tagsBucket)

        val reader = TagNoteCountReader { targetTagNames ->
            GuardedAndroidClient.countDistinctKeysByIndexValue(
                database,
                Note.BUCKET_NAME,
                Note.TAGS_PROPERTY,
                targetTagNames,
            )
        }
        sqliteRepository = SimperiumTagsRepository(tagsBucket, notesBucket, Dispatchers.Unconfined, reader)
        fallbackRepository = SimperiumTagsRepository(tagsBucket, notesBucket, Dispatchers.Unconfined)
    }

    @Test
    fun allTagsAndSearchTagsMatchFallbackAcrossActiveTrashedDuplicateUntaggedAndCollaboratorNotes() = runTest {
        saveTag("alpha")
        saveTag("Alpha")
        saveTag("beta")
        saveTag("gamma")
        saveTag("unused")
        saveTag("alice@example.com")

        saveNote("n-active-dup", tags = listOf("alpha", "beta", "alpha"), isDeleted = false)
        saveNote("n-trashed", tags = listOf("alpha", "gamma"), isDeleted = true)
        saveNote("n-case", tags = listOf("Alpha", "alice@example.com"), isDeleted = false)
        saveNote("n-untagged", tags = emptyList(), isDeleted = false)
        saveNote("n-system-tag", tags = listOf("beta"), isDeleted = false, isPinned = true)
        saveNote("n-removed", tags = listOf("gamma"), isDeleted = false)
        notesBucket.get("n-removed").delete()

        noteDeserializations.set(0)
        val sqliteAll = sqliteRepository.allTags().map { it.tag.name to it.noteCount }
        assertEquals(0, noteDeserializations.get())

        val fallbackAll = fallbackRepository.allTags().map { it.tag.name to it.noteCount }
        assertEquals(fallbackAll, sqliteAll)
        assertEquals(
            mapOf(
                "alpha" to 2,
                "Alpha" to 1,
                "beta" to 2,
                "gamma" to 1,
                "unused" to 0,
            ),
            sqliteAll.toMap(),
        )

        noteDeserializations.set(0)
        val sqliteSearch = sqliteRepository.searchTags("alp").map { it.tag.name to it.noteCount }
        assertEquals(0, noteDeserializations.get())

        val fallbackSearch = fallbackRepository.searchTags("alp").map { it.tag.name to it.noteCount }
        assertEquals(fallbackSearch, sqliteSearch)
        assertEquals(mapOf("alpha" to 2, "Alpha" to 1), sqliteSearch.toMap())
    }

    @Test
    fun emptyTagListReturnsEmptyWithoutDeserializingNotes() = runTest {
        saveNote("n1", tags = listOf("orphan"), isDeleted = false)

        noteDeserializations.set(0)
        val sqliteAll = sqliteRepository.allTags()
        assertEquals(0, noteDeserializations.get())
        assertEquals(emptyList<Any>(), sqliteAll)
        assertEquals(emptyList<Any>(), fallbackRepository.allTags())
    }

    @Test
    fun countDistinctKeysByIndexValueReturnsEmptyMapForEmptyTargets() {
        saveNote("n1", tags = listOf("alpha"), isDeleted = false)

        val counts = GuardedAndroidClient.countDistinctKeysByIndexValue(
            database,
            Note.BUCKET_NAME,
            Note.TAGS_PROPERTY,
            emptySet(),
        )

        assertEquals(emptyMap<String, Int>(), counts)
    }

    private fun saveTag(name: String) {
        val tag = tagsBucket.newObject(name)
        tag.name = name
        tag.save()
    }

    private fun saveNote(
        key: String,
        tags: List<String>,
        isDeleted: Boolean,
        isPinned: Boolean = false,
    ) {
        val note = notesBucket.newObject(key)
        note.content = "Title for $key\nBody text"
        note.tags = tags
        note.isDeleted = isDeleted
        note.isPinned = isPinned
        note.save()
    }
}

internal class CountingNoteSchema(
    private val builds: AtomicInteger,
    private val delegate: Note.Schema = Note.Schema(),
) : BucketSchema<Note>() {
    init {
        autoIndex()
        addIndex(NoteIndexer())
        setDefault(Note.CONTENT_PROPERTY, "")
        setDefault(Note.SYSTEM_TAGS_PROPERTY, JSONArray())
        setDefault(Note.TAGS_PROPERTY, JSONArray())
        setDefault(Note.DELETED_PROPERTY, false)
        setDefault(Note.SHARE_URL_PROPERTY, "")
        setDefault(Note.PUBLISH_URL_PROPERTY, "")
    }

    override fun getRemoteName(): String = delegate.remoteName

    override fun build(key: String?, properties: JSONObject): Note {
        builds.incrementAndGet()
        return delegate.build(key, properties)
    }

    override fun update(note: Note, properties: JSONObject) {
        delegate.update(note, properties)
    }
}
