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
    old = old.replace('    /** [client] with a pool', '''    fun guardSockets(sockets: com.simperium.android.WebSocketManager.ConnectionProvider) = sockets

    /** [client] with a pool''')
    old = old.replace('    fun guardSockets', '    fun guardQueue(queue: com.simperium.client.Channel.Serializer) = queue\n\n    fun guardSockets')
    open(BW, 'w').write(old)
elif part == 'as-reviewed':
    old = subprocess.check_output(['git', 'show', '0530d189d7e04049610378bf497bc10afc49897b:' + BW], text=True)
    open(BW, 'w').write(old.replace('    /** [sockets] whose', '    fun guardQueue(queue: com.simperium.client.Channel.Serializer) = queue\n\n    /** [sockets] whose'))
elif part == 'forget-all-at-marker':
    edit(BW, ('        val lastLogin = changeLogins.put(name, nextLogin) ?: FIRST_LOGIN\n', '        val lastLogin = changeLogins.put(name, nextLogin) ?: FIRST_LOGIN\n        (channels[name] as Channel).reset()\n'))
elif part == 'no-answers-before-marker':
    edit(BW, ('if (localChange.login == login && (givenUpLogins', 'if (localChange.login < 0 && (givenUpLogins'))
elif part == 'no-answers-at-marker':
    edit(BW, ('        giveUpOnEarlierChanges(bucketName)\n        // The ones', '        // The ones'))
elif part == 'old-changes-are-sent':
    edit(BW, ('(localChanges[JSONObject(content).optString(Change.CHANGE_ID_KEY)]?.login ?: login) == login', 'content.isNotEmpty()'),
         ('if (localChange != null && localChange.login != login) {', 'if (localChange != null && localChange.login < 0) {'))
elif part == 'kept-back-changes-stay-sent':
    edit(BW, ('if (localChange != null && localChange.login != login) {', 'if (localChange != null && localChange.login < 0) {'))
elif part == 'asks-for-old-notes':
    edit(BW, ('== null && (threadLogin() ?: login) == login', '== null'))
elif part == 'unknown-changes-stay-here':
    edit(BW, ('?.login ?: login) == login', '?.login) == login'))
elif part == 'no-requeue':
    edit(BW, ('for (waiting in localChangesOf(bucketName)) {', 'for (waiting in localChangesOf(bucketName).take(0)) {'))
elif part == 'logout-keeps-stored-changes':
    edit(BW, ('                    changeQueue?.reset(bucket)\n', ''))
elif part == 'marker-without-a-logout':
    edit(BW, ('(markedLogins.put(channel, channelLogin) ?: FIRST_LOGIN) != channelLogin', 'markedLogins.put(channel, channelLogin) != channelLogin'))
elif part == 'marker-on-every-socket':
    edit(BW, ('        private val markedLogins: MutableMap<String, Int>,\n', '        unused: MutableMap<String, Int>,\n'),
         ('        private val logins = ConcurrentHashMap<String, Int>()\n', '        private val logins = ConcurrentHashMap<String, Int>()\n        private val markedLogins = HashMap<String, Int>()\n'))
elif part == 'to-int':
    edit(BW, ('.toIntOrNull()?.takeIf', '.toInt().takeIf'))
elif part == 'any-marker':
    edit(BW, ('?.takeIf { it in FIRST_LOGIN + 1..login }', ''))
elif part == 'overtaken-tasks-queue':
    edit(BW, ('        if (task.isInPool && task.login != login) {', '        if (task.login < 0) {'))
elif part == 'overtaken-deletes-queue':
    edit(BW, ('                    writeUnlessLoggedOut({ endLocalChange(note) }) {}\n', ''))
elif part == 'no-lock-around-version-check':
    # The change thread writes nothing old, but reads and writes without waiting for the logout.
    edit(BW, ('        val isWritten = unlessLoggingOut {', '        val isWritten = run {'))
elif part == 'change-thread-waits':
    edit(BW, ("currentTask.get()?.isInPool ?: (threadLogin() == null)", "true"))
elif part == 'change-thread-unguarded':
    edit(BW, ('changeLogins[name] ?: FIRST_LOGIN else null', 'null else null'))
elif part == 'no-marker':
    # As "nobody is logged in": the change thread is trusted again as soon as there is a new login.
    edit(BW, ('changeLogins[name] ?: FIRST_LOGIN else null', 'socketLogin else null'),
         ('    private inner class SocketListener', '    @Volatile\n    private var socketLogin = FIRST_LOGIN\n\n    private inner class SocketListener'),
         ('logins[message.substringBefore(\':\')] = login', 'logins[message.substringBefore(\':\')] = login\n                        socketLogin = login'))
elif part == 'sockets-unguarded':
    # Only the markers are left.
    edit(BW, ('} else if (channelLogin == login) {', '} else {'), ('runAs(Task(channelLogin, isInPool = false)) {', 'run {'))
elif part == 'forget-sent-changes-on-main':
    edit(BW, ('                    changeQueue?.reset(bucket)\n', '                    channel.reset()\n'))
elif part == 'version-check-unlocked':
    edit(BW, ('            unlessLoggingOut { ghosts.hasChangeVersion(bucket) } ?: false', '            ghosts.hasChangeVersion(bucket)'))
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
