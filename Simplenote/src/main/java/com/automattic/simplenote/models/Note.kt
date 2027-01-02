package com.automattic.simplenote.models

import android.text.TextUtils
import com.automattic.simplenote.utils.DateTimeUtils
import com.automattic.simplenote.utils.StrUtils
import com.automattic.simplenote.utils.TagUtils
import com.simperium.client.Bucket
import com.simperium.client.BucketObject
import com.simperium.client.BucketSchema
import com.simperium.client.BucketSchema.Index
import com.simperium.client.Ghost
import com.simperium.client.Query
import com.simperium.client.Query.ComparisonType
import com.simperium.util.JSONDiff
import com.simperium.util.Uuid
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.math.BigDecimal
import java.text.ParseException
import java.util.Calendar
import java.util.Locale
import java.util.regex.Pattern

class Note : BucketObject {

    constructor() : this(Uuid.uuid())

    constructor(key: String?) : this(key, JSONObject())

    constructor(key: String?, properties: JSONObject) : super(key, properties)

    // Set on the copy NoteWriteQueue hands to the bucket.
    private var mIsQueued = false

    /**
     * True when the bucket reports a save of this note that equals its synced copy. Simperium reports no such save
     * itself: it does so for [NoteWriteQueue], and other listeners have nothing to do.
     */
    var isSaveWithNothingToSync = false
        private set

    /** The version of the synced copy that the queue's copy was saved from. Its ghost can change once it is stored. */
    internal var savedFromVersion = 0
        private set

    /** Set when the bucket writes into this instance, which it doesn't if it can't merge a change into it. */
    internal var isMerged = false

    /** The server's copy that the bucket last gave this instance. */
    internal val syncedGhost: Ghost?
        get() = ghost

    /** The version of the synced copy, or 0 without one. [getVersion] throws for a note made by its key alone. */
    internal val syncedVersion: Int
        get() = syncedGhost?.version ?: 0

    // Set while a change from another device is merged into this instance: see NoteWriteQueue.mergeByLine.
    internal var mergeBase: Ghost? = null

    // What that was merged against, for the editor, which can have to merge the two sides again.
    internal var mergedAgainst: Ghost? = null
    internal var isTextFromEditor = false

    internal var mTitle: String? = null
    internal var mContentPreview: String? = null
    internal var resetCount: Int? = null

    val title: String
        get() {
            if (mTitle == null) {
                updateTitleAndPreview()
            }
            return mTitle!!
        }

    val contentPreview: String
        get() {
            if (mContentPreview == null) {
                updateTitleAndPreview()
            }
            return mContentPreview!!
        }

    var content: String
        get() = getProperty(CONTENT_PROPERTY) as String? ?: BLANK_CONTENT
        set(value) {
            mTitle = null
            mContentPreview = null
            setProperty(CONTENT_PROPERTY, value)
        }

    val contentAfterTitleLine: String
        get() {
            val trimmedContent = content.trim { it <= ' ' }
            val titleLineEnd = findTitleLineEnd(trimmedContent)

            if (titleLineEnd == -1) {
                return BLANK_CONTENT
            }

            return trimmedContent.substring(titleLineEnd)
        }

    var creationDate: Calendar
        get() = numberToDate(getProperty(CREATION_DATE_PROPERTY) as Number?)
        set(value) {
            setProperty(CREATION_DATE_PROPERTY, value.timeInMillis / 1000)
        }

    val creationDateString: String
        get() = numberToDateString(getProperty(CREATION_DATE_PROPERTY) as Number)

    var modificationDate: Calendar
        get() = numberToDate(getProperty(MODIFICATION_DATE_PROPERTY) as Number?)
        set(value) {
            setProperty(MODIFICATION_DATE_PROPERTY, value.timeInMillis / 1000)
        }

    val modificationDateString: String
        get() = numberToDateString(getProperty(MODIFICATION_DATE_PROPERTY) as Number)

    val publishedUrl: String
        get() {
            val urlCode = getProperty(PUBLISH_URL_PROPERTY) as String?
            if (urlCode.isNullOrEmpty()) {
                return ""
            }

            return PUBLISH_URL + urlCode
        }

    var isDeleted: Boolean
        get() {
            val deleted = getProperty(DELETED_PROPERTY)
            if (deleted == null) {
                return false
            }
            if (deleted is Boolean) {
                return deleted
            }
            // Simperium-iOS sets booleans as integer values (0 or 1)
            return deleted is Number && deleted.toInt() != 0
        }
        set(value) {
            setProperty(DELETED_PROPERTY, value)
        }

    var isMarkdownEnabled: Boolean
        get() = hasSystemTag(MARKDOWN_TAG)
        set(value) {
            if (value) {
                addSystemTag(MARKDOWN_TAG)
            } else {
                removeSystemTag(MARKDOWN_TAG)
            }

            mTitle = null
            mContentPreview = null
        }

    var isPinned: Boolean
        get() = hasSystemTag(PINNED_TAG)
        set(value) {
            if (value) {
                addSystemTag(PINNED_TAG)
            } else {
                removeSystemTag(PINNED_TAG)
            }
        }

    var isPreviewEnabled: Boolean
        get() = hasSystemTag(PREVIEW_TAG)
        set(value) {
            if (value) {
                addSystemTag(PREVIEW_TAG)
            } else {
                removeSystemTag(PREVIEW_TAG)
            }
        }

    var isPublished: Boolean
        get() = hasSystemTag(PUBLISHED_TAG) && publishedUrl.isNotEmpty()
        set(value) {
            if (value) {
                addSystemTag(PUBLISHED_TAG)
            } else {
                removeSystemTag(PUBLISHED_TAG)
            }
        }

    var tags: List<String>
        get() {
            // A missing list isn't stored: another thread can be reading a note that the write queue has.
            val tags = getProperty(TAGS_PROPERTY) as JSONArray? ?: return ArrayList()

            val length = tags.length()

            val tagList = ArrayList<String>(length)

            if (length == 0) return tagList

            for (i in 0 until length) {
                val tag = tags.optString(i)
                if (tag != "") {
                    tagList.add(tag)
                }
            }

            return tagList
        }
        set(value) {
            setProperty(TAGS_PROPERTY, JSONArray(value))
        }

    val tagString: CharSequence
        get() {
            val tagStringBuilder = StringBuilder()
            for (tag in tags) {
                if (tagStringBuilder.length > 0) {
                    tagStringBuilder.append(SPACE)
                }
                tagStringBuilder.append(tag)
            }
            return tagStringBuilder
        }

    fun setTagString(tagString: String?) {
        val tags = this.tags.toMutableList()
        tags.clear()

        if (tagString == null) {
            this.tags = tags
            return
        }

        var normalizedTagString = tagString
        // Make sure string has a trailing space
        if (normalizedTagString.isNotEmpty() && !normalizedTagString.endsWith(SPACE)) {
            normalizedTagString += SPACE
        }
        // for comparing case-insensitive strings, would like to find a way to
        // do this without allocating a new list and strings
        val tagsUpperCase = ArrayList<String>()
        // remove all current tags
        var start = 0
        var next: Int
        // search tag string for space characters and pull out individual tags
        do {
            next = normalizedTagString.indexOf(SPACE, start)
            if (next > start) {
                val possible = normalizedTagString.substring(start, next)
                val possibleUpperCase = possible.uppercase(Locale.US)
                if (possible != SPACE && !tagsUpperCase.contains(possibleUpperCase)) {
                    tagsUpperCase.add(possibleUpperCase)
                    tags.add(possible)
                }
            }
            start = next + 1
        } while (next > -1)
        this.tags = tags
    }

    fun hasTag(tag: String): Boolean {
        val tagLower = tag.lowercase(Locale.US)
        for (tagName in tags) {
            if (tagLower == tagName.lowercase(Locale.US)) return true
        }
        return false
    }

    fun hasTag(tag: Tag): Boolean {
        return hasTag(tag.simperiumKey)
    }

    fun addTag(tagName: String) {
        val tags = this.tags.toMutableList()

        // Avoid adding tags with the same canonical name
        val tagsMatched = TagUtils.findTagsMatch(tags, tagName)
        if (tagsMatched.isEmpty()) {
            tags.add(tagName)
        }

        this.tags = tags
        modificationDate = Calendar.getInstance()

        save()
    }

    fun removeTag(tagName: String) {
        val tags = this.tags.toMutableList()

        val tagsMatched = TagUtils.findTagsMatch(tags, tagName)
        tags.removeAll(tagsMatched)

        this.tags = tags
        if (!isDeleted) {
            // Emptying the trash takes a later date for a note trashed since.
            modificationDate = Calendar.getInstance()
        }

        save()
    }

    fun setTags(tags: JSONArray) {
        setProperty(TAGS_PROPERTY, tags)
    }

    // A missing list isn't stored, as with tags.
    fun getSystemTags(): JSONArray = getProperty(SYSTEM_TAGS_PROPERTY) as JSONArray? ?: JSONArray()

    fun enableMarkdown() {
        isMarkdownEnabled = true
    }

    fun hasCollaborators(): Boolean {
        val tagsArray = getProperty(TAGS_PROPERTY) as? JSONArray ?: return false
        val length = tagsArray.length()
        for (i in 0 until length) {
            val tag = tagsArray.optString(i)
            if (tag.isNotEmpty() && StrUtils.isEmail(tag)) {
                return true
            }
        }

        return false
    }

    fun hasChanges(content: String, isPinned: Boolean, isMarkdownEnabled: Boolean, isPreviewEnabled: Boolean): Boolean {
        return !content.equals(this.content) ||
            this.isPinned != isPinned ||
            this.isMarkdownEnabled != isMarkdownEnabled ||
            this.isPreviewEnabled != isPreviewEnabled
    }

    /** Stored in order with the note's other saves and deletes: see [NoteWriteQueue]. */
    override fun save() {
        val writeQueue = getWriteQueue()

        // One step, so that a change of one property can't read the save and miss its mark.
        synchronized(NoteSaves) {
            if (writeQueue == null) super.save() else writeQueue.save(this)
            NoteSaves.saved(simperiumKey)
        }
    }

    /** Runs after the note's earlier saves: see [NoteWriteQueue]. */
    override fun delete() {
        val writeQueue = getWriteQueue()

        if (writeQueue == null) super.delete() else writeQueue.delete(this)
    }

    /** The bucket won't report this copy's save or delete, as the user logged out before it was stored. */
    internal fun onWriteDiscarded() {
        getWriteQueue()?.onDiscarded(this)
    }

    /** Whether the bucket was reset (e.g. on logout) after this note was loaded or created. */
    internal fun isStaleAfterReset(): Boolean {
        val loadedAtReset = resetCount ?: return false
        val currentReset = getWriteQueue()?.resetCount ?: return false
        return loadedAtReset != currentReset
    }

    /** The bucket found no room to delete the row, so the note is still here. */
    internal fun onDeleteFailed() {
        getWriteQueue()?.onDeleteFailed(simperiumKey)
    }

    internal val isFromWriteQueue: Boolean
        get() = mIsQueued

    /** The store had no room for this copy. Returns false if the write queue isn't waiting for it. */
    internal fun onStoreFailed(): Boolean = getWriteQueue()?.onStoreFailed(this) == true

    private fun getWriteQueue(): NoteWriteQueue? = (bucket?.schema as? Schema)?.writeQueue

    override fun isModified(): Boolean = mIsQueued || super.isModified()

    /**
     * Whether the server has not taken the note as it is. Reading a stored note fills in the schema's defaults, which
     * the server's copy may lack, so those alone are not a difference.
     */
    fun differsFromServer(): Boolean {
        if (isNew) return true
        if (!isModified) return false
        val schema = bucket?.schema as? Schema ?: return true
        return !JSONDiff.equals(JSONObject(diffableValue.toString()), schema.withDefaults(unmodifiedValue))
    }

    /** Whether this was read from a row that has no synced copy. A copy of the note doesn't say. */
    internal var isWithoutSyncedCopy = false
        private set

    /** Gives a note read from the store alone what the bucket's cursor gives one that has no synced copy. */
    internal fun setWithoutSyncedCopy(bucket: Bucket<Note>) {
        isWithoutSyncedCopy = true
        setBucket(bucket)
        setGhost(Ghost(simperiumKey, 0, JSONObject()))
    }

    /** A copy whose save the bucket always reports, which it otherwise does only for a modified note. */
    internal fun copyForQueue(): Note {
        val copy = copy()
        copy.isSaveWithNothingToSync = !copy.isModified
        copy.savedFromVersion = syncedVersion
        copy.mIsQueued = true
        return copy
    }

    /** A copy with [properties] on top of [ghost], for NoteWriteQueue, as only a note can set its synced copy. */
    internal fun copyOnto(ghost: Ghost, properties: JSONObject): Note = copy().also {
        it.properties = properties
        it.setGhost(ghost)
    }

    // Numbers that were stored and read back can have another type, so both sides are read back.
    internal fun hasSameProperties(other: Note): Boolean =
        JSONDiff.equals(JSONObject(properties.toString()), JSONObject(other.properties.toString()))

    internal fun copy(): Note {
        // The constructor copies by writing and parsing JSON, which is slow for a long note. Only the lists can change
        // in place.
        val copy = Note(simperiumKey)
        for (name in properties.keys()) {
            val value = properties.get(name)
            copy.setProperty(name, if (value is JSONArray) JSONArray(value.toString()) else value)
        }
        copy.setBucket(bucket)
        copy.setGhost(ghost)
        copy.resetCount = resetCount
        return copy
    }

    private fun updateTitleAndPreview() {
        // try to build a title and preview property out of content
        // Trimming only up to U+0020, as java.lang.String.trim() did, keeps a leading ideographic or no-break
        // space in the title, so title and content search offsets stay equal.
        var trimmedContent = content.trim { it <= ' ' }
        if (trimmedContent.length > MAX_PREVIEW_CHARS) {
            trimmedContent = trimmedContent.substring(0, MAX_PREVIEW_CHARS - 1)
        }

        var title: String
        var contentPreview: String
        val firstNewLinePosition = findTitleLineEnd(trimmedContent)
        if (firstNewLinePosition > -1) {
            title = trimmedContent.substring(0, firstNewLinePosition).trim { it <= ' ' }

            if (firstNewLinePosition < trimmedContent.length) {
                contentPreview = trimmedContent.substring(firstNewLinePosition, trimmedContent.length)
                    .replace(NEW_LINE, SPACE)
                    .replace(SPACE + SPACE, SPACE)
                    .trim()
            } else {
                contentPreview = trimmedContent
            }
        } else {
            title = trimmedContent
            contentPreview = trimmedContent
        }

        if (isMarkdownEnabled) {
            val isPreviewSameAsTitle = contentPreview == title
            title = stripMarkdownHeading(title)

            if (isPreviewSameAsTitle) {
                contentPreview = title
            }
        }

        mTitle = title
        mContentPreview = contentPreview
    }

    internal fun hasSystemTag(tag: String): Boolean {
        if (TextUtils.isEmpty(tag)) return false

        val tags = getSystemTags()
        val length = tags.length()
        for (i in 0 until length) {
            if (tags.optString(i) == tag) {
                return true
            }
        }

        return false
    }

    private fun addSystemTag(tag: String) {
        if (TextUtils.isEmpty(tag)) {
            return
        }

        // Ensure we don't add the same tag again
        if (!hasSystemTag(tag)) {
            setProperty(SYSTEM_TAGS_PROPERTY, getSystemTags().put(tag))
        }
    }

    private fun removeSystemTag(tag: String) {
        if (!hasSystemTag(tag)) {
            return
        }

        val tags = getSystemTags()
        val newTags = JSONArray()
        val length = tags.length()
        try {
            for (i in 0 until length) {
                val value = tags.get(i)
                if (value != tag) {
                    newTags.put(value)
                }
            }
        } catch (e: JSONException) {
            // could not update pinned setting
        }

        setProperty(SYSTEM_TAGS_PROPERTY, newTags)
    }

    companion object {
        private val MARKDOWN_HEADING_OPENING_PATTERN = Pattern.compile("^ {0,3}#{1,6}[ \\t]+")
        private val MARKDOWN_HEADING_CLOSING_PATTERN = Pattern.compile("(?:^|[ \\t]+)#+\\z")
        private const val BLANK_CONTENT = ""
        private const val SPACE = " "
        private const val MAX_PREVIEW_CHARS = 300

        const val BUCKET_NAME = "note"
        const val MARKDOWN_TAG = "markdown"
        const val PINNED_TAG = "pinned"
        const val PREVIEW_TAG = "preview"
        const val PUBLISHED_TAG = "published"
        const val NEW_LINE = "\n"
        const val CONTENT_PROPERTY = "content"
        const val KEY_PROPERTY = "key"
        const val TAGS_PROPERTY = "tags"
        const val SYSTEM_TAGS_PROPERTY = "systemTags"
        const val CREATION_DATE_PROPERTY = "creationDate"
        const val MODIFICATION_DATE_PROPERTY = "modificationDate"
        const val SHARE_URL_PROPERTY = "shareURL"
        const val PUBLISH_URL_PROPERTY = "publishURL"
        const val DELETED_PROPERTY = "deleted"
        const val TITLE_INDEX_NAME = "title"
        const val CONTENT_PREVIEW_INDEX_NAME = "contentPreview"
        const val PINNED_INDEX_NAME = "pinned"
        const val MODIFIED_INDEX_NAME = "modified"
        const val CREATED_INDEX_NAME = "created"
        const val HAS_COLLABORATORS_INDEX_NAME = "hasCollaborators"
        const val PUBLISHED_INDEX_NAME = "published"

        // The list marks any note with a link. The widget also needs the tag, which unpublishing drops first.
        const val PUBLISHED_INDEX_NONE = 0
        const val PUBLISHED_INDEX_PUBLISHED = 1
        const val PUBLISHED_INDEX_LINK_ONLY = 2
        const val MARKDOWN_INDEX_NAME = "markdown"
        const val PREVIEW_INDEX_NAME = "preview"
        const val MATCHED_TITLE_INDEX_NAME = "matchedTitle"
        const val MATCHED_CONTENT_INDEX_NAME = "matchedContent"
        const val PUBLISH_URL = "http://simp.ly/p/"

        @JvmField
        val FULL_TEXT_INDEXES: Array<String> = arrayOf(TITLE_INDEX_NAME, CONTENT_PROPERTY)

        const val MAX_TITLE_LINE_CHARS = 200

        @JvmStatic
        fun all(noteBucket: Bucket<Note>): Query<Note> {
            return noteBucket.query()
                .where(DELETED_PROPERTY, ComparisonType.NOT_EQUAL_TO, true)
        }

        @JvmStatic
        fun allDeleted(noteBucket: Bucket<Note>): Query<Note> {
            return noteBucket.query()
                .where(DELETED_PROPERTY, ComparisonType.EQUAL_TO, true)
        }

        @JvmStatic
        fun search(noteBucket: Bucket<Note>, searchString: String): Query<Note> {
            return noteBucket.query()
                .where(DELETED_PROPERTY, ComparisonType.NOT_EQUAL_TO, true)
                .where(CONTENT_PROPERTY, ComparisonType.LIKE, "%$searchString%")
        }

        @JvmStatic
        fun allInTag(noteBucket: Bucket<Note>, tag: String): Query<Note> {
            return noteBucket.query()
                .where(DELETED_PROPERTY, ComparisonType.NOT_EQUAL_TO, true)
                .where(TAGS_PROPERTY, ComparisonType.EQUAL_TO, tag)
        }

        @JvmStatic
        fun allWithNoTag(noteBucket: Bucket<Note>): Query<Note> {
            return noteBucket.query()
                .where(DELETED_PROPERTY, ComparisonType.NOT_EQUAL_TO, true)
                .where(TAGS_PROPERTY, ComparisonType.EQUAL_TO, null)
        }

        @JvmStatic
        fun fromContent(notesBucket: Bucket<Note>, content: String): Note {
            val note = notesBucket.newObject()
            note.content = content
            note.creationDate = Calendar.getInstance()
            note.modificationDate = note.creationDate

            return note
        }

        @JvmStatic
        @Throws(JSONException::class, ParseException::class)
        fun fromExportedJson(notesBucket: Bucket<Note>, noteJson: JSONObject): Note {
            val note = notesBucket.newObject()
            note.content = noteJson.optString("content", "")
            note.creationDate = if (noteJson.has("creationDate")) {
                DateTimeUtils.getDateCalendar(noteJson.getString("creationDate"))
            } else {
                Calendar.getInstance()
            }
            note.modificationDate = if (noteJson.has("lastModified")) {
                DateTimeUtils.getDateCalendar(noteJson.getString("lastModified"))
            } else {
                Calendar.getInstance()
            }
            note.setTags(if (noteJson.has("tags")) noteJson.getJSONArray("tags") else JSONArray())
            note.isPinned = noteJson.optBoolean("pinned", false)
            note.isMarkdownEnabled = noteJson.optBoolean("markdown", false)

            return note
        }

        @JvmStatic
        fun numberToDateMillis(time: Number?): Long {
            val nowMillis = System.currentTimeMillis()
            if (time == null) {
                return nowMillis
            }
            // Flick Note uses millisecond resolution timestamps Simplenote expects seconds
            // since we only deal with create and modify timestamps, they should all have occurred
            // at the present time or in the past.
            val now = nowMillis / 1000f
            val magnitude = time.toFloat() / now
            var seconds = time.toLong()
            if (magnitude >= 2f) {
                seconds /= 1000
            }
            return seconds * 1000L
        }

        @JvmStatic
        fun numberToDate(time: Number?): Calendar {
            return Calendar.getInstance().apply {
                timeInMillis = numberToDateMillis(time)
            }
        }

        @JvmStatic
        fun numberToDateString(number: Number): String {
            val milliseconds = BigDecimal(number.toString()).multiply(BigDecimal(1000)).toLong()
            return DateTimeUtils.formatUtcIsoDate(milliseconds)
        }

        /**
         * Finds where the title line ends in a trimmed note content
         * A note has a separate title line only if a newline appears within
         * [MAX_TITLE_LINE_CHARS] characters.
         *
         * @param trimmedContent the note content with leading and trailing whitespace removed
         * @return the index of the newline that ends the title line, or -1 if there's none
         */
        @JvmStatic
        fun findTitleLineEnd(trimmedContent: String): Int {
            val firstNewLinePosition = trimmedContent.indexOf(NEW_LINE)
            return if (firstNewLinePosition > -1 && firstNewLinePosition < MAX_TITLE_LINE_CHARS) {
                firstNewLinePosition
            } else {
                -1
            }
        }

        /**
         * Removes the opening and closing marks of an ATX heading.
         * Returns the line unchanged if it is not a heading, or if the heading has no text.
         *
         * @param line the leading line of text in a note
         * @return the heading text without marks, or the original line if unchanged
         */
        @JvmStatic
        fun stripMarkdownHeading(line: String): String {
            val openingMatcher = MARKDOWN_HEADING_OPENING_PATTERN.matcher(line)

            if (!openingMatcher.find()) {
                return line
            }

            var headingText = line.substring(openingMatcher.end()).trim()
            headingText = MARKDOWN_HEADING_CLOSING_PATTERN.matcher(headingText).replaceFirst("")
            return if (headingText.isEmpty()) line else headingText
        }
    }

    class Schema : BucketSchema<Note>() {
        /** Null for a bucket that stores its notes directly: see [NoteWriteQueue.attachTo]. */
        @Volatile
        internal var writeQueue: NoteWriteQueue? = null

        init {
            autoIndex()
            addIndex(sNoteIndexer)
            setupFullTextIndex(sFullTextIndexer, *NoteFullTextIndexer.INDEXES)
            setDefault(Note.CONTENT_PROPERTY, "")
            setDefault(Note.SYSTEM_TAGS_PROPERTY, JSONArray())
            setDefault(Note.TAGS_PROPERTY, JSONArray())
            setDefault(Note.DELETED_PROPERTY, false)
            setDefault(Note.SHARE_URL_PROPERTY, "")
            setDefault(Note.PUBLISH_URL_PROPERTY, "")
        }

        override fun getRemoteName(): String = Note.BUCKET_NAME

        override fun indexesFor(note: Note): MutableList<Index> =
            super.indexesFor(note).filterNotTo(ArrayList()) { it.name in UNREAD_INDEX_NAMES }

        override fun build(key: String?, properties: JSONObject): Note =
            Note(key, properties).also { it.resetCount = writeQueue?.resetCount }

        override fun buildWithDefaults(key: String, properties: JSONObject): Note {
            // Bucket.newObject builds from nothing, while a stored note has properties.
            if (properties.length() == 0) {
                writeQueue?.onCreated(key)
            }

            return super.buildWithDefaults(key, properties)
        }

        internal fun withDefaults(properties: JSONObject): JSONObject =
            JSONObject(properties.toString()).also { updateDefaultValues(it) }

        override fun update(note: Note, properties: JSONObject) {
            writeQueue?.mergeByLine(note, properties)
            note.properties = properties
            note.isMerged = true
            note.mTitle = null
            note.mContentPreview = null
        }

        companion object {
            // No query names these. Check before adding one: publishURL, systemTags and tags are still read from the
            // rows of a note that hasn't been reindexed.
            private val UNREAD_INDEX_NAMES =
                setOf(Note.CREATION_DATE_PROPERTY, Note.MODIFICATION_DATE_PROPERTY, Note.SHARE_URL_PROPERTY)
            private val sNoteIndexer = NoteIndexer()
            private val sFullTextIndexer = NoteFullTextIndexer()
        }
    }
}
