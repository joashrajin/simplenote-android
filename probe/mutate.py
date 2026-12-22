"""Switches one fix off, to show which tests notice. Scratch branch only."""
import sys
M = 'Simplenote/src/main/java/com/automattic/simplenote/'
NA, ST, AU, PS = 'NotesActivity.kt', 'NotesActivityStreams.kt', 'utils/AuthUtils.kt', 'utils/PendingShareStore.kt'
MUTATIONS = {
    'none': [],
    'trunk-saves-at-once-while-logged-out': [(NA, 'if (isLoggedOut()) {\n                    keep', 'if (false) {\n                    keep')],
    'every-logout-clears': [(AU, 'if (pendingShares.simperium().user.hasStoredLogin())', 'if (true)')],
    'no-logout-clears': [(AU, 'if (pendingShares.simperium().user.hasStoredLogin())', 'if (false)')],
    'rejected-login-counts-as-logged-out': [(NA, 'return userAccountRequired() && user.status != User.Status.AUTHORIZED && !user.hasStoredLogin()', 'return user.status == User.Status.NOT_AUTHORIZED')],
    'rejected-logout-does-not-wait': [(NA, ' || mShareSaves > 0', '')],
    'unsaved-share-gets-no-warning': [(NA, 'if (hasUnsyncedNotes || hasUnsavedShares)', 'if (hasUnsyncedNotes)')],
    'removed-before-saved': [(ST, 'if (notesRepository.getNote(share.noteKey) == null) {', 'shares.remove(share.noteKey)\n                            if (notesRepository.getNote(share.noteKey) == null) {')],
    'removed-before-stored': [(ST, 'notesRepository.getStoredNote(key) != null', 'notesRepository.getNote(key) != null')],
    'no-check-for-the-note': [(ST, 'if (notesRepository.getNote(share.noteKey) == null) {', 'if (true) {')],
    'editor-opens-over-the-passcode': [(NA, 'if (notes.isNotEmpty() && appLock?.isPasswordLocked() != true)', 'if (notes.isNotEmpty())')],
    'saved-share-gets-the-exemption': [(NA, 'if (notes.isNotEmpty() && appLock?.isPasswordLocked() != true)', 'appLock?.setExemptActivities(arrayOf("com.automattic.simplenote.NotesActivity"))\n            if (notes.isNotEmpty() && appLock?.isPasswordLocked() != true)')],
    'recents-counts-as-a-new-share': [(NA, ' && !isFromRecents', '')],
    'leaving-login-always-clears': [(NA, 'if (!LoginLinkRequests.hasRecentRequest(this))', 'if (true)')],
    'expired-only-checked-after-login': [(NA, 'if (pendingShareStore.all().isEmpty() || isLoggedOut())', 'if (isLoggedOut() || pendingShareStore.all().isEmpty())')],
    'one-slot': [(PS, 'directory.mkdirs()', 'directory.deleteRecursively()\n            directory.mkdirs()')],
    'plain-strings-only': [(NA, 'intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()', 'intent.getStringExtra(Intent.EXTRA_TEXT)')],
    'send-action-only': [(NA, 'if (intent.hasExtra(Intent.EXTRA_TEXT) &&', 'if (intent.action == Intent.ACTION_SEND && intent.hasExtra(Intent.EXTRA_TEXT) &&')],
    'write-failure-not-reported': [(NA, 'val isKept = pendingShareStore.add(text)', 'val isKept = pendingShareStore.add(text) || true')],
}
if sys.argv[1] == '--list':
    names = list(MUTATIONS)
    shard, of = int(sys.argv[2]), int(sys.argv[3])
    print('\n'.join(names[shard::of]))
else:
    for name, old, new in MUTATIONS[sys.argv[1]]:
        text = open(M + name).read()
        assert text.count(old) == 1, (sys.argv[1], name, text.count(old))
        open(M + name, 'w').write(text.replace(old, new))
