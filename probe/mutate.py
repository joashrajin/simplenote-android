import sys
F = 'Simplenote/src/main/java/com/automattic/simplenote/NoteEditorFragment.kt'
H = 'Simplenote/src/main/java/com/automattic/simplenote/utils/MatchOffsetHighlighter.kt'
M = {
 'background-read': (F, 'val editorContent = copy.content', 'val editorContent = mContentEditText!!.plainTextContent'),
 'no-stale-guard': (F, 'if (copy.version != mSaveVersion || copy.noteKey != mNote?.simperiumKey) {', 'if (copy.version < 0) {'),
 'copy-does-not-supersede': (F, '        mSaveVersion++\n        return SaveCopy(', '        return SaveCopy('),
 'text-change-does-not-supersede': (F, '        mSaveVersion++\n        mAutoSaveHandler?.let', '        mAutoSaveHandler?.let'),
 'no-save-when-emptied': (F, 'if (!endedHistoryPreview && mContentEditText!!.plainTextContent != mSyncedEditorContent) {', 'if (endedHistoryPreview && !endedHistoryPreview) {'),
 'merge-does-not-supersede': (F, '            scheduleAutosave()\n            note.content = mContentEditText', '            note.content = mContentEditText'),
 'merge-reads-on-its-thread': (F, 'if (Looper.myLooper() == Looper.getMainLooper()) {', 'if (Looper.getMainLooper() != null) {'),
 'matches-cleared-in-background': (F, '                note.content = content\n                note.mod', '                clearSearchMatches()\n                note.content = content\n                note.mod'),
 'new-note-refresh-drops-typing': (F, 'if (mContentEditText?.plainTextContent != keptContent) {', 'if (mContentEditText == null) {'),
 'no-conflict-flag': (F, '        mKeptEditsKey = note.simperiumKey\n', ''),
 'new-note-every-save': (F, 'val note = keptNote ?: mNotesBucket', 'val note = mNotesBucket'),
 'markdown-switch-lost': (F, ' && isMarkdownKept) {', ') {'),
 'no-check-after-resume': (F, 'isCollectingChanges && !mIsCheckingStoredNote', 'isCollectingChanges'),
 'merge-takes-text-in-conflict': (F, "            // This text belongs to the new note that has the editor's edits.\n            if (areEditsKeptElsewhere()) {", '            if (mSaveCount < 0) {'),
 'update-drops-typing-in-conflict': (F, 'if (areEditsKeptElsewhere() && !isHistoryPreviewActive()) {', 'if (mSaveCount < 0) {'),
 'history-opens-on-old-text': (F, '            showStoredNoteAfterKeptEdits(mContentEditText!!.plainTextContent)\n', ''),
 'deleted-in-conflict': (F, '            if (areEditsKeptElsewhere()) {\n                storeKeptEdits', '            if (mSaveCount < 0) {\n                storeKeptEdits'),
 'placeholder-by-flag': (F, 'mContentEditText!!.plainTextContent != mSyncedEditorContent) {', 'mHasTypedSinceShown) {'),
 'checkbox-sets-no-flag': (F, '        mHasTypedSinceShown = true\n        clearSearchMatches()\n', '        clearSearchMatches()\n'),
 'nothing-refused': (F, '            note.refuseRemoteChange()\n', '            Unit\n'),
 'refused-for-open-note-only': (F, 'if (bucket != null && note != null && !bucket', 'if (bucket != null && note != null && openNote?.simperiumKey == note.simperiumKey && !bucket'),
 'highlighter-reads-live-text': (H, 'mSpannableCopy = spannable?.let { SpannableString(it.toString()) }', 'mSpannableCopy = spannable'),
}
if sys.argv[1] == 'list':
    print(' '.join(M))
elif sys.argv[1] == 'no-lock-around-refresh':
    s = open(F).read()
    for a, b in [('areEditsKeptElsewhere(): Boolean = synchronized(mSaveLock) { mKeptEditsKey != null }', 'areEditsKeptElsewhere(): Boolean = mKeptEditsKey != null'),
                 ('            synchronized(mSaveLock) {\n                if (value?.simp', '            run {\n                if (value?.simp'),
                 ('updatedNote: Note): Unit = synchronized(mSaveLock) {', 'updatedNote: Note): Unit = run {'),
                 ('saveUpdate: Boolean = true): Unit = synchronized(mSaveLock) {', 'saveUpdate: Boolean = true): Unit = run {')]:
        assert s.count(a) == 1, a
        s = s.replace(a, b)
    s = s.replace('            mHasRemoteUpdateDuringHistory = true\n            mHistoryBottomSheet?.onNoteUpdated(updatedNote)\n            return\n', '            mHasRemoteUpdateDuringHistory = true\n            mHistoryBottomSheet?.onNoteUpdated(updatedNote)\n            return@run\n')
    s = s.replace('mContentEditText!!.plainTextContent, mIsMarkdownEnabled)\n            return\n', 'mContentEditText!!.plainTextContent, mIsMarkdownEnabled)\n            return@run\n')
    open(F, 'w').write(s)
else:
    f, a, b = M[sys.argv[1]]
    s = open(f).read()
    assert s.count(a) == 1, sys.argv[1]
    open(f, 'w').write(s.replace(a, b))
