import re, subprocess, sys
BW = 'Simplenote/src/main/java/com/automattic/simplenote/BackgroundWrites.kt'
def edit(path, *pairs):
    s = open(path).read()
    for old, new in pairs:
        assert s.count(old) == 1, (s.count(old), old)
        s = s.replace(old, new)
    open(path, 'w').write(s)
part = sys.argv[1]
if part == 'trunk':
    old = subprocess.check_output(['git', 'show', 'fa4c67c8f994ff2ac5d85cdee6baff34d9b8cd17:' + BW], text=True)
    old = old.replace('    /** [client] with a pool', '''    fun guard(sockets: com.simperium.android.WebSocketManager.ConnectionProvider) = sockets

    /** [client] with a pool''')
    open(BW, 'w').write(old)
elif part == 'no-lock-around-version-check':
    # The change thread writes nothing old, but reads and writes without waiting for the logout.
    edit(BW, ('''        val isWritten = lock.read {
            val writeLogin = threadLogin() ?: login
            (writeLogin == login).also { isCurrent -> if (isCurrent) write() }
        }''', '''        val writeLogin = threadLogin() ?: login
        val isWritten = (writeLogin == login).also { isCurrent -> if (isCurrent) write() }'''))
elif part == 'change-thread-unguarded':
    edit(BW, ('changeLogins[name] ?: FIRST_LOGIN else null', 'null else null'))
elif part == 'no-marker':
    # As "nobody is logged in": the change thread is trusted again as soon as there is a new login.
    edit(BW, ('changeLogins[name] ?: FIRST_LOGIN else null', 'socketLogin else null'),
         ('    private inner class SocketListener', '    @Volatile\n    private var socketLogin = FIRST_LOGIN\n\n    private inner class SocketListener'),
         ('logins[message.substringBefore(\':\')] = login', 'logins[message.substringBefore(\':\')] = login\n                        socketLogin = login'))
elif part == 'sockets-unguarded':
    # Only the markers are left.
    edit(BW, ('} else if (channelLogin == login) {', '} else {'), ('runAs(Task(channelLogin)) {', 'run {'))
elif part == 'forget-sent-changes-on-main':
    edit(BW, ('                override fun reset() = Unit\n', ''))
elif part == 'version-check-unlocked':
    edit(BW, ('lock.read { ghosts.hasChangeVersion(bucket) }', 'ghosts.hasChangeVersion(bucket)'))
elif part == 'with-488':
    F = 'Simplenote/src/main/java/com/automattic/simplenote/NoteEditorFragment.kt'
    edit(F, ('import com.simperium.client.refuseRemoteChange\n', ''),
         ('''
        if (bucket != null && note != null && !bucket.containsKey(note.simperiumKey)) {
            note.refuseRemoteChange()
        }
''', ''))
    subprocess.check_call(['git', 'rm', '-qf', 'Simplenote/src/main/java/com/simperium/client/RemoteChangeRefusal.kt'])
    T = 'Simplenote/src/test/java/com/automattic/simplenote/NotesActivityTabletLogoutDuringRemoteChangeTest.kt'
    edit(T, ('remoteChange(OTHER_KEY, 3))))', 'remoteChange(OTHER_KEY, 3), remoteAdd(4))))'),
         ('    // Another device put HEADING', '''    private fun remoteAdd(version: Int): JSONObject = JSONObject()
        .put("clientid", "another-device")
        .put("id", "added-elsewhere")
        .put("ccids", JSONArray(listOf("change-added")))
        .put("o", "M")
        .put("ev", 1)
        .put("cv", "cv-$version")
        .put(
            "v",
            JSONDiff.diff(JSONObject(), JSONObject().put(Note.CONTENT_PROPERTY, "Added elsewhere"))
                .getJSONObject(JSONDiff.DIFF_VALUE_KEY)
        )

    // Another device put HEADING'''))
else:
    sys.exit('unknown part')
