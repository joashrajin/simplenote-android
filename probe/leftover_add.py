# A new note in the same batch as the change that waits for the editor.
p='Simplenote/src/test/java/com/automattic/simplenote/NotesActivityTabletLogoutDuringRemoteChangeTest.kt'
s=open(p).read()
a='''    /**
     * [startLogOut] leaves'''
assert s.count(a)==1
s=s.replace(a,'''    @Test
    fun leftoverAdd() {
        val notes = application.mBuckets.notes
        val added = JSONObject("""{"clientid":"another-device","id":"added","ccids":["c"],"o":"M","ev":1,"cv":"cv-9",
            "v":{"content":{"o":"+","v":"Added on another device"}}}""")
        Handler(Looper.getMainLooper()).post {
            SimplenoteAppLock(application).signOutToResetPasscode(controller.get())
        }
        channel.receiveMessage("c:" + JSONArray(listOf(remoteChange(OPEN_KEY, 2), added)))
        waitWithoutTheMainThread("Simperium waits for the editor") { isInProcessor(FutureTask::class.java.name, "get") }
        waitUntil("Simperium went through the changes") { !isInProcessor(PROCESSOR_CLASS, "processRemoteChanges") }
        settle()
        println("LEFTOVER count=${notes.count()} added=${storedContent("added")} version=${notes.hasChangeVersion()}")
    }

'''+a)
open(p,'w').write(s)
