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
elif part.startswith('repeat-'):
    T = 'Simplenote/src/test/java/com/automattic/simplenote/ChangesAfterLoginTest.kt'
    edit(T, ('    @Test\n    fun aNewConnectionSendsWhatSimperiumDoesByItself() =', ''.join('    @Test\n    fun repeated%d() = assertSendsWhatSimperiumDoesByItself(isRestarted = false, hasLoggedOut = false)\n\n' % i for i in range(40)) + '    @Test\n    fun aNewConnectionSendsWhatSimperiumDoesByItself() ='))
elif part.startswith('slow-'):
    edit(BW, ('            writeUnlessLoggedOut({ endLocalChange(note) }) { store.save(note, key, json, indexes) }', '            writeUnlessLoggedOut({ endLocalChange(note) }) { Thread.sleep(150); store.save(note, key, json, indexes) }'))
    if 'old' in part:
        T = 'Simplenote/src/test/java/com/automattic/simplenote/ChangesAfterLoginTest.kt'
        open(T, 'w').write(subprocess.check_output(['git', 'show', '45c72c52778486c0e59c08a9b6df0a0cb16029c9:' + T], text=True))
elif part.startswith('old-helper'):
    T = 'Simplenote/src/test/java/com/automattic/simplenote/ChangesAfterLoginTest.kt'
    open(T, 'w').write(subprocess.check_output(['git', 'show', '45c72c52778486c0e59c08a9b6df0a0cb16029c9:' + T], text=True).replace('releaseReplies(pauseMillis = 20) { app', 'releaseReplies(pauseMillis = 0) { app'))
elif part.startswith('new-helper'):
    T = 'Simplenote/src/test/java/com/automattic/simplenote/ChangesAfterLoginTest.kt'
    edit(T, ('server.releaseReplies(pauseMillis = 20) {\n            server.await', 'server.releaseReplies(pauseMillis = 0) {\n            server.await'))
elif part == 'round-2':
    old = subprocess.check_output(['git', 'show', '9d6d52b9958455cbf24c9cdf1c425333da26d476:' + BW], text=True)
    open(BW, 'w').write(old)
elif part == 'forget-all-at-marker':
    edit(BW, ('        val lastLogin = changeLogins.put(name, nextLogin) ?: FIRST_LOGIN\n', '        val lastLogin = changeLogins.put(name, nextLogin) ?: FIRST_LOGIN\n        (channels[name] as Channel).reset()\n'))
elif part == 'no-answers-at-marker':
    edit(BW, ('                        giveUpOnEarlierChanges(threads.getValue(channel).removePrefix(CHANGE_THREAD_PREFIX))\n', ''))
elif part == 'old-changes-are-sent':
    edit(BW, ('(localChanges[JSONObject(content).optString(Change.CHANGE_ID_KEY)]?.login ?: login) == login', 'content.isNotEmpty()'),
         ('            if (isOld(change)) {\n                // The socket', '            if (login < 0) {\n                // The socket'))
elif part == 'kept-back-changes-stay-sent':
    edit(BW, ('            if (isOld(change)) {\n                // The socket', '            if (login < 0) {\n                // The socket'))
elif part == 'marker-on-every-socket':
    edit(BW, ('        private val answeredLogins: MutableMap<String, Int>,\n', '        unused: MutableMap<String, Int>,\n'),
         ('        private val logins = ConcurrentHashMap<String, Int>()\n', '        private val logins = ConcurrentHashMap<String, Int>()\n        private val answeredLogins = HashMap<String, Int>()\n'))
elif part == 'no-marker':
    # As "nobody is logged in": the change thread is trusted again as soon as there is a new login.
    edit(BW, ('changeLogins[name] ?: FIRST_LOGIN else null', 'socketLogin else null'),
         ('    private inner class SocketListener', '    @Volatile\n    private var socketLogin = FIRST_LOGIN\n\n    private inner class SocketListener'),
         ('            logins[channel] = startLogin\n', '            logins[channel] = startLogin\n            socketLogin = startLogin\n'))
elif part == 'p1-nothing-queued-again':
    edit(BW, ('        if (nextLogin == login) {', '        if (nextLogin < 0) {'))
elif part == 'p1-all-queued-again':
    edit(BW, ('waiting.filter { it.isDropped }.forEach', 'waiting.forEach'), ('if (newest.isDropped && ', 'if ('), ('else if (newest.isDropped)', 'else'))
elif part == 'p1-applied-counts-as-dropped':
    edit(BW, ('            if (ghost != null) noteApplied(ghost)\n', ''))
elif part == 'p1-taken-up-counts-as-dropped':
    edit(BW, ('            if (!change.isAcknowledged) noteTakenUp(change)\n', ''), ('            noteTakenUp(change)\n\n', ''))
elif part == 'p2-dropped-remove-stays-dropped':
    edit(BW, ('                channel.queueLocalDeletion(DeletedEntity(key))\n', '                channel.hashCode()\n'))
elif part == 'p2-modify-before-remove':
    edit(BW, ('            val newest = waiting.last()\n', '            val newest = waiting.lastOrNull { it.change.isModifyOperation } ?: waiting.last()\n'))
elif part == 'p3-any-login':
    edit(BW, ('        if (nextLogin == login) {', '        if (nextLogin <= login) {'))
elif part == 'p1-p3-all-of-any-login':
    edit(BW, ('        if (nextLogin == login) {', '        if (nextLogin <= login) {'),
         ('for ((key, waiting) in waitingChangesOf(bucketName).groupBy', 'for ((key, waiting) in localChangesOf(bucketName).filter { it.login == threadLogin() && !it.isSent }.groupBy'),
         ('waiting.filter { it.isDropped }.forEach', 'waiting.forEach'), ('if (newest.isDropped && ', 'if ('), ('else if (newest.isDropped)', 'else'))
elif part == 'p4-marker-in-first-login':
    edit(BW, ('                        if (firstLogins[channel] != channelLogin) {', '                        if (channelLogin != FIRST_LOGIN) {'))
elif part == 'p4-first-login-not-set':
    edit(BW, ('                changeLogins[thread] = startLogin\n', ''))
elif part == 'p5-refused-queued-again':
    edit(BW, ('                change.incrementRetryCount()\n', ''))
elif part == 'p6-record-removed':
    edit(BW, ('.forEach { changeQueue?.onDequeueChange(it.change) }', '.forEach { changeQueue?.onDequeueChange(it.change); localChanges.remove(it.change.changeId) }'))
elif part == 'no-answers-before-marker':
    edit(BW, ('if (localChange.login == login && (givenUpLogins', 'if (localChange.login < 0 && (givenUpLogins'))
elif part == 'asks-for-old-notes':
    edit(BW, ('== null && (threadLogin() ?: login) == login', '== null'))
elif part == 'unknown-changes-stay-here':
    edit(BW, ('?.login ?: login) == login', '?.login) == login'))
elif part == 'logout-keeps-stored-changes':
    edit(BW, ('                    changeQueue?.reset(bucket)\n', ''))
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
