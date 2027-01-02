package com.automattic.simplenote

import android.os.Handler
import android.os.Looper
import com.automattic.simplenote.networking.Traffic
import com.simperium.android.WebSocketManager.Connection
import com.simperium.android.WebSocketManager.ConnectionListener
import com.simperium.android.WebSocketManager.ConnectionProvider
import com.simperium.util.JSONDiff
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Speaks Simperium's protocol over sockets that call their listeners on one thread, as the real ones do. A token is the
 * account's name. Whatever an account holds is downloaded after a login, and later changes are sent to its socket.
 */
class FakeSimperiumServer : ConnectionProvider {
    class Entity(val version: Int, val data: JSONObject)

    /** The entities of each bucket, and every change made to them. */
    class Account(private val name: String) {
        val entities = HashMap<String, LinkedHashMap<String, Entity>>()
        val changes = HashMap<String, ArrayList<JSONObject>>()

        /** Each version of each entity, by bucket, key and version. */
        val versions = HashMap<Triple<String, String, Int>, JSONObject>()

        fun entitiesOf(bucket: String) = entities.getOrPut(bucket) { LinkedHashMap() }
        fun changesOf(bucket: String) = changes.getOrPut(bucket) { ArrayList() }

        fun hasChange(bucket: String, id: String) =
            changesOf(bucket).any { it.getJSONArray("ccids").getString(0) == id }

        /** As the real ones, no other account has it. */
        fun changeVersion(changeCount: Int) = "$name-$changeCount"

        /** The latest change version of [bucket]. */
        fun changeVersion(bucket: String) = changeVersion(changesOf(bucket).size)
    }

    inner class Socket(private val listener: ConnectionListener) : Connection {
        /** The bucket of each channel. */
        val buckets = HashMap<String, String>()
        lateinit var account: Account

        @Volatile
        var isClosed = false
            private set

        @Volatile
        private var isDead = false

        override fun close() {
            isClosed = true
            // As the real socket does.
            onThread { listener.onDisconnect(null) }
        }

        override fun send(message: String) {
            if (postsSends) Handler(Looper.getMainLooper()).post { arrive(message) } else arrive(message)
        }

        private fun arrive(message: String) = onThread {
            if (isDead) return@onThread
            requests.add(message)
            if (holdsChanges && message.substringAfter(":").startsWith("c:")) {
                heldChanges.add { answer(this, message) }
            } else {
                answer(this, message)
            }
        }

        /** Sends an answer to this socket, now or in [releaseReplies]. */
        fun reply(message: String) {
            if (holdsReplies) heldReplies.add { receive(message) } else receive(message)
        }

        fun open() = listener.onConnect(this)

        /** As a connection that was lost without either end being told: nothing arrives, one way or the other. */
        fun die() {
            isDead = true
        }

        fun disconnect() {
            isClosed = true
            listener.onDisconnect(null)
        }

        /** Sends [change] to [bucket]'s channel, if this socket has one and is open. */
        fun push(account: Account, bucket: String, change: JSONObject) {
            val channel = buckets.entries.find { it.value == bucket }?.key ?: return
            if (!isClosed && this.account === account) reply("$channel:c:${JSONArray(listOf(change))}")
        }

        fun receive(message: String) {
            if (!isDead) listener.onMessage(message)
        }

        /** A message to [bucket]'s channel. */
        fun receive(bucket: String, message: String) =
            receive("${buckets.entries.single { it.value == bucket }.key}:$message")
    }

    private val thread = Executors.newSingleThreadExecutor { Thread(it, THREAD_NAME) }
    private val accounts = HashMap<String, Account>()
    private val heldAnswers = ArrayList<() -> Unit>()
    private val heldReplies = ArrayDeque<() -> Unit>()
    private val heldChanges = ArrayList<() -> Unit>()
    private val heldEntities = ArrayList<() -> Unit>()

    /** Keeps the answers to requests for a version of an entity until [sendHeldEntities]. */
    @Volatile
    var holdsEntities = false

    /** Keeps the client's changes from arriving until [sendHeldChanges], as with a device that is offline. */
    @Volatile
    var holdsChanges = false

    /** Changes whose text is longer than this are refused, as the real server does with a note that is too large. */
    @Volatile
    var maxChangeLength = Int.MAX_VALUE

    /** How many changes [maxChangeLength] has refused. */
    @Volatile
    var sizeRefusals = 0
        private set

    /** Runs on the server's thread before a change to [bucket] is answered. */
    @Volatile
    var beforeAnswer: (bucket: String) -> Unit = {}

    /** Transforms a change made against an older version, as the real server does, instead of refusing it. */
    @Volatile
    var transformsOldChanges = false

    /** Sends what one socket changes to the account's other sockets at once. */
    @Volatile
    var pushesChanges = false

    /** Posts what is sent to the main thread before it leaves, as the real socket does. */
    @Volatile
    var postsSends = false

    /** Sends a heartbeat back, as the real server does. */
    @Volatile
    var answersHeartbeats = false

    /** What the app has transferred, or null as where Android doesn't count it. */
    @Volatile
    var traffic: Traffic? = Traffic(0, 0)

    /** What the next connects fail with, instead of opening a socket. */
    @Volatile
    var connectFailure: Exception? = null

    /** How many connects [connectFailure] has failed. */
    @Volatile
    var failedConnects = 0
        private set

    /** Keeps the next connects without an answer, as when nothing comes back from the server. */
    @Volatile
    var hangsConnects = false

    /** The connects that [hangsConnects] kept. */
    val hungConnects = CopyOnWriteArrayList<ConnectionListener>()

    private val sockets = CopyOnWriteArrayList<Socket>()

    /** What clients sent. */
    val requests = CopyOnWriteArrayList<String>()

    @Volatile
    lateinit var socket: Socket
        private set

    @Volatile
    var socketCount = 0
        private set

    /** Runs on the server's thread before a page of an index of [bucket] is made. */
    @Volatile
    var beforeIndex: (bucket: String) -> Unit = {}

    /** How many entities a page of an index has. */
    @Volatile
    var indexPageSize = Int.MAX_VALUE

    /** Keeps the answers to the client's changes until [sendHeldAnswers]. */
    @Volatile
    var holdsAnswers = false

    /** Keeps what a client has missed until [sendHeldAnswers]. */
    @Volatile
    var holdsMissedChanges = false

    /** Keeps everything the server sends, from the answer to a login on, until [releaseReplies]. */
    @Volatile
    var holdsReplies = false

    /** How long the server takes to look up what a client has missed, after it has accepted the login. */
    @Volatile
    var lookupMillis = 0L

    /** A change from another device that an account gets as soon as a channel of the bucket has started. */
    @Volatile
    var onChannelStarted: (bucket: String) -> Unit = {}

    /** Opens a socket, late, for the first connect that [hangsConnects] kept. */
    fun openHungConnect() = await {
        val hung = Socket(hungConnects.removeAt(0))
        sockets.add(hung)
        hung.open()
        hung
    }

    override fun connect(listener: ConnectionListener) = onThread {
        // A channel only notes that it has to start on connecting after it has asked for the socket.
        Thread.sleep(CONNECT_MILLIS)
        connectFailure?.let {
            listener.onError(it)
            // Counted once Simperium has it, and a wait that goes with it has been posted.
            failedConnects++
            return@onThread
        }
        if (hangsConnects) {
            hungConnects.add(listener)
            return@onThread
        }
        socket = Socket(listener)
        sockets.add(socket)
        socketCount++
        socket.open()
    }

    /** What the clients sent to each bucket since the last [requests].clear(), without the ids of the changes. */
    fun requestsByBucket(): Map<String, List<String>> {
        val buckets = HashMap<String, String>()
        return requests.map { it.split(":", limit = 3) }.filter { it.size == 3 }.map { (channel, command, content) ->
            when (command) {
                "init" -> {
                    val start = JSONObject(content)
                    buckets[channel] = start.getString("name")
                    channel to "init with ${start.getString("cmd")}"
                }
                "c" -> channel to "c:" + JSONObject(content).apply { remove("ccid") }
                else -> channel to "$command:$content"
            }
        }.groupBy({ (channel, _) -> buckets[channel] ?: channel }, { (_, request) -> request })
    }

    fun onThread(action: () -> Unit) = thread.execute(action)

    /** Runs [action] on the server's thread after everything it was handed before. */
    fun <T> await(action: () -> T): T = thread.submit(action).get(TIMEOUT_SECONDS, TimeUnit.SECONDS)

    fun stop() {
        thread.shutdownNow()
    }

    fun account(name: String): Account = accounts.getOrPut(name) { Account(name) }

    /** Another device stores [data], or deletes the entity if that is null. Returns the change that clients get. */
    fun change(account: Account, bucket: String, key: String, data: JSONObject?): JSONObject {
        val old = account.entitiesOf(bucket)[key]
        val change = JSONObject().put("id", key).put("ccid", "device-$key-${account.changesOf(bucket).size}")

        if (data == null) {
            change.put("o", "-")
        } else {
            change.put("o", "M").put("v", JSONDiff.diff(old?.data ?: JSONObject(), data).getJSONObject("v"))
        }

        return apply(account, bucket, change, "another-device")
    }

    /** What [holdsChanges] kept never arrives, as with a connection that was lost. */
    fun loseHeldChanges() = await {
        holdsChanges = false
        heldChanges.clear()
    }

    /** Another device's change, which reaches the client now rather than at its next login. */
    fun push(account: Account, bucket: String, change: JSONObject) =
        await { sockets.forEach { it.push(account, bucket, change) } }

    fun sendHeldChanges() = onThread {
        holdsChanges = false
        heldChanges.forEach { it() }
        heldChanges.clear()
    }

    fun sendHeldEntities() = await {
        holdsEntities = false
        heldEntities.forEach { it() }
        heldEntities.clear()
    }

    fun sendHeldAnswers() {
        val answers = heldAnswers.toList()
        heldAnswers.clear()
        answers.forEach { it() }
    }

    /**
     * Sends what [holdsReplies] kept, one message at a time. What the client asks for meanwhile is answered last. Keeps
     * the rest once [isEnough].
     */
    fun releaseReplies(pauseMillis: Long, isEnough: () -> Boolean = { false }) {
        while (true) {
            val reply = await {
                heldReplies.removeFirstOrNull().also { if (it == null) holdsReplies = false }
            } ?: return
            await(reply)
            Thread.sleep(pauseMillis)
            if (isEnough()) return
        }
    }

    /** What [holdsReplies] kept is gone, as with a connection that was lost. */
    fun loseReplies() = heldReplies.clear()

    private fun apply(account: Account, bucket: String, change: JSONObject, client: String): JSONObject {
        val key = change.getString("id")
        val entities = account.entitiesOf(bucket)
        val old = entities[key]
        val version = (old?.version ?: 0) + 1
        val applied = JSONObject()
            .put("clientid", client)
            .put("id", key)
            .put("ccids", JSONArray(listOf(change.getString("ccid"))))
            .put("o", change.getString("o"))
            .put("cv", account.changeVersion(account.changesOf(bucket).size + 1))

        if (change.getString("o") == "-") {
            entities.remove(key)
        } else {
            val data = JSONDiff.apply(old?.data ?: JSONObject(), change.getJSONObject("v"))
            entities[key] = Entity(version, data)
            account.versions[Triple(bucket, key, version)] = data
            applied.put("v", change.getJSONObject("v")).put("ev", version)
            old?.let { applied.put("sv", it.version) }
        }

        account.changesOf(bucket).add(applied)
        return applied
    }

    private fun answer(socket: Socket, message: String) {
        val (channel, command) = message.split(":", limit = 2)
        val content = command.substringAfter(":", "")

        if (channel == "h" && answersHeartbeats) socket.reply("h:${command.toInt() + 1}")

        // Heartbeats, and what a channel sends without being logged in.
        if (!command.startsWith("init:") && channel !in socket.buckets) {
            return
        }

        when (command.substringBefore(":")) {
            "init" -> {
                val start = JSONObject(content)
                if (!start.has("token")) return
                val bucket = start.getString("name")
                socket.buckets[channel] = bucket
                socket.account = account(start.getString("token"))
                socket.reply("$channel:auth:${start.getString("token")}")
                onChannelStarted(bucket)
                Thread.sleep(lookupMillis)
                answer(socket, "$channel:${start.getString("cmd")}")
            }
            "i" -> {
                // "1:<mark>::<limit>", where the mark is how many came in the pages before.
                val from = content.split(":").getOrNull(1)?.toIntOrNull() ?: 0
                beforeIndex(socket.buckets.getValue(channel))
                socket.reply("$channel:i:${index(socket.account, socket.buckets.getValue(channel), from)}")
            }
            "cv" -> {
                val changes = socket.account.changesOf(socket.buckets.getValue(channel))
                val known = (0..changes.size).find { socket.account.changeVersion(it) == content }
                val answer = {
                    socket.reply("$channel:" + if (known == null) "cv:?" else "c:${JSONArray(changes.drop(known))}")
                }
                if (holdsMissedChanges) heldAnswers.add(answer) else answer()
            }
            "e" -> {
                val key = content.substringBeforeLast(".")
                val version = content.substringAfterLast(".").toInt()
                val data = socket.account.versions[Triple(socket.buckets.getValue(channel), key, version)]
                val answer = {
                    socket.reply("$channel:e:$content\n" + if (data == null) "?" else JSONObject().put("data", data))
                }
                if (holdsEntities) heldEntities.add(answer) else answer()
            }
            "c" -> {
                val bucket = socket.buckets.getValue(channel)
                val change = JSONObject(content)
                val current = socket.account.entitiesOf(bucket)[change.getString("id")]?.version
                val result = if (socket.account.hasChange(bucket, change.getString("ccid"))) {
                    // A client sends its change again when the answer takes longer than five seconds.
                    refuse(change, DUPLICATE)
                } else if (isOld(change, current) && !transformsOldChanges) {
                    // The client sends it again.
                    refuse(change, INVALID_VERSION)
                } else if (content.length > maxChangeLength) {
                    sizeRefusals++
                    refuse(change, EXCEEDS_MAX_SIZE)
                } else {
                    if (isOld(change, current)) transform(socket.account, bucket, change)
                    apply(socket.account, bucket, change, "this-device").also { applied ->
                        if (pushesChanges) sockets.filter { it !== socket }.forEach {
                            it.push(socket.account, bucket, JSONObject(applied.toString()))
                        }
                    }
                }
                val answer = { socket.reply("$channel:c:${JSONArray(listOf(result))}") }
                if (holdsAnswers) {
                    heldAnswers.add(answer)
                } else {
                    beforeAnswer(bucket)
                    answer()
                }
            }
        }
    }

    private fun isOld(change: JSONObject, current: Int?) =
        current != null && change.has("sv") && change.getInt("sv") != current

    // What the change does to the version it was made against, carried over what has happened to the entity since.
    private fun transform(account: Account, bucket: String, change: JSONObject) {
        val key = change.getString("id")
        val base = account.versions.getValue(Triple(bucket, key, change.getInt("sv")))
        val since = JSONDiff.diff(base, account.entitiesOf(bucket).getValue(key).data).getJSONObject("v")
        change.put("v", JSONDiff.transform(change.getJSONObject("v"), since, base))
    }

    private fun refuse(change: JSONObject, error: Int) = JSONObject()
        .put("clientid", "this-device")
        .put("id", change.getString("id"))
        .put("ccids", JSONArray(listOf(change.getString("ccid"))))
        .put("error", error)

    private fun index(account: Account, bucket: String, from: Int): JSONObject {
        val all = account.entitiesOf(bucket).map { (key, entity) ->
            JSONObject().put("id", key).put("v", entity.version)
        }
        val versions = all.drop(from).take(indexPageSize)
        val page = JSONObject().put("current", account.changeVersion(bucket)).put("index", JSONArray(versions))
        if (from + versions.size < all.size) page.put("mark", (from + versions.size).toString())
        return page
    }

    companion object {
        const val THREAD_NAME = "simperium server"
        private const val DUPLICATE = 409
        private const val INVALID_VERSION = 405
        private const val EXCEEDS_MAX_SIZE = 413
        private const val CONNECT_MILLIS = 20L
        private const val TIMEOUT_SECONDS = 20L
    }
}
