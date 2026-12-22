import sys
F = 'Simplenote/src/main/java/com/automattic/simplenote/NoteEditorFragment.kt'
H = 'Simplenote/src/main/java/com/automattic/simplenote/utils/MatchOffsetHighlighter.kt'
M = {
 'background-read': (F, 'val editorContent = copy.content', 'val editorContent = mContentEditText!!.plainTextContent'),
 'no-stale-guard': (F, 'if (copy.version != mSaveVersion || copy.noteKey != mNote?.simperiumKey) {', 'if (copy.version < 0) {'),
 'copy-does-not-supersede': (F, '        mSaveVersion++\n        return SaveCopy(', '        return SaveCopy('),
 'text-change-does-not-supersede': (F, '        mSaveVersion++\n        mAutoSaveHandler?.let', '        mAutoSaveHandler?.let'),
 'no-save-when-emptied': (F, 'if (!endedHistoryPreview && mHasTypedSinceShown) {', 'if (endedHistoryPreview && !endedHistoryPreview) {'),
 'merge-does-not-supersede': (F, '            scheduleAutosave()\n            note.content = mContentEditText', '            note.content = mContentEditText'),
 'merge-reads-on-its-thread': (F, 'if (Looper.myLooper() == Looper.getMainLooper()) {', 'if (Looper.getMainLooper() != null) {'),
 'matches-cleared-in-background': (F, '                note.content = content\n                note.mod', '                clearSearchMatches()\n                note.content = content\n                note.mod'),
 'new-note-refresh-drops-typing': (F, 'if (mContentEditText?.plainTextContent != editorContent) {', 'if (mContentEditText == null) {'),
 'highlighter-reads-live-text': (H, 'mSpannableCopy = spannable?.let { SpannableString(it.toString()) }', 'mSpannableCopy = spannable'),
}
if sys.argv[1] == 'list':
    print(' '.join(M))
elif sys.argv[1] == 'no-lock-around-refresh':
    s = open(F).read()
    for a, b in [('synchronized(mSaveLock) { field = value }', 'field = value'),
                 ('updatedNote: Note): Unit = synchronized(mSaveLock) {', 'updatedNote: Note): Unit = run {'),
                 ('saveUpdate: Boolean = true): Unit = synchronized(mSaveLock) {', 'saveUpdate: Boolean = true): Unit = run {')]:
        assert s.count(a) == 1, a
        s = s.replace(a, b)
    s = s.replace('            mHasRemoteUpdateDuringHistory = true\n            mHistoryBottomSheet?.onNoteUpdated(updatedNote)\n            return\n', '            mHasRemoteUpdateDuringHistory = true\n            mHistoryBottomSheet?.onNoteUpdated(updatedNote)\n            return@run\n')
    open(F, 'w').write(s)
else:
    f, a, b = M[sys.argv[1]]
    s = open(f).read()
    assert s.count(a) == 1, sys.argv[1]
    open(f, 'w').write(s.replace(a, b))
