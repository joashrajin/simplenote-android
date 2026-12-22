import sys
R='Simplenote/src/main/java/com/automattic/simplenote/'
E=R+'NoteEditorFragment.kt'; V=R+'viewmodels/HistoryBottomSheetViewModel.kt'
def sub(p,a,b):
    s=open(p).read(); assert s.count(a)==1,(p,s.count(a)); open(p,'w').write(s.replace(a,b))
w=sys.argv[1]
if w=='newest-version':
    sub(E,"            saveNote()\n            val note = mNote ?: return\n            stopReloadingHistory()",
          "            val note = mNote ?: return\n            saveNote()\n            stopReloadingHistory()")
elif w=='synced-content':
    sub(E,"            recordSyncedContent(contentEditText.plainTextContent, note.content)\n","")
elif w=='restore-disabled':
    sub(V,"_isNoteLoading.value != true && ","")
elif w=='reload-keeps-preview':
    sub(E,"if (!isNoteUpdate && mIsHistoryPreviewActive) {","if (false) {")
elif w=='history-while-loading':
    sub(E,"        // Until the load ends, mNote is still the note the pane is leaving.\n        if (mIsLoadingNote) {","        if (false) {")
elif w=='restore-into-other-note':
    sub(E,"if (mIsHistoryPreviewActive && historyViewModel?.noteKey != mNote?.simperiumKey) {","if (false) {")
elif w=='stale-scan':
    sub(E,"capturedVersion != mTextVersion || ","")
else: assert w in('none','old-export')
