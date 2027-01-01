package app.messageapp

import android.app.Activity
import android.net.Uri
import android.util.Base64
import android.util.Log
import app.messageapp.go.core.Core
import app.messageapp.go.testpartner.Partner
import app.messageapp.go.testpartner.Testpartner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap

enum class Phase { New, Recovery, Invite, ShowCard, Arriving, Ready }

/** How it goes with letting in a new phone. */
sealed interface Help {
    class Code(val text: String) : Help
    data object Sending : Help
    data object NoPi : Help
    data object Sent : Help
}

enum class Link { Unknown, Up, Down, Removed }

/**
 * One chat with its own keys, storage and server. There are two: the real one,
 * and the one with the test partner. They share nothing.
 */
class Space(private val app: App, val name: String) {
    val isTest = name == "test"
    private val dir = app.folder(name)
    private val files = File(dir, "files").apply { mkdirs() }
    private val store = Store(dir)
    private val partner: Partner? = if (isTest) Testpartner.start(File(dir, "partner").path) else null

    /** Goes up each time something changed that the screen may show. */
    val changes = MutableStateFlow(0)
    val phase = MutableStateFlow(Phase.valueOf(store["phase"] ?: "New"))
    val link = MutableStateFlow(Link.Unknown)
    val preparing = MutableStateFlow(0)
    val problems = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** Photos chosen or taken but not sent yet. Kept here so that they survive the app lock. */
    val picked = MutableStateFlow<List<Uri>>(emptyList())
    val pickedFiles = MutableStateFlow<List<PickedFile>>(emptyList())

    /** Text shared from another app, until the chat has put it in the message field. */
    val sharedText = MutableStateFlow<String?>(null)

    /** Puts what another app shared in the chat, ready to be sent. Returns what the person needs to know, if anything. */
    fun take(s: Shared): String? {
        val room = picked.value.size + s.photos.size <= Share.MOST && pickedFiles.value.size + s.files.size <= Share.MOST
        picked.update { (it + s.photos).distinct().take(Share.MOST) }
        pickedFiles.update { (it + s.files).distinctBy { f -> f.uri }.take(Share.MOST) }
        sharedText.value = s.text
        return s.problem ?: if (room) null else "Only ${Share.MOST} can be sent at a time, so some were left out."
    }

    /** The voice message being recorded, or waiting to be sent. */
    val recorder = Recorder(app)

    /** The chat is on the screen, and the app is unlocked. */
    @Volatile var open = false

    private var api = makeApi()
    private val flushing = Mutex()
    private val pulling = Mutex()
    private val fetching = ConcurrentHashMap<String, Mutex>()
    private val kick = Channel<Unit>(Channel.CONFLATED)
    private var live: Job? = null

    private val identity get() = store["identity"]!!
    /** Every phone in the chat, also one that has been shut out, so that what it sent before can still be checked. */
    private val cards get() = store["cards"]!!

    /** The phones that new messages are encrypted for. */
    private val readers get() = JSONArray(JSONArray(cards).objects().filter { !it.has(OUT) }).toString()
    private val chat get() = store["chat"]!!
    private val recovery get() = store["recovery"]!!
    private val myCard get() = JSONObject(store["card"]!!)
    private val device get() = myCard.getString("d")
    private val person get() = myCard.getString("p")

    val myName: String get() = store["card"]?.let { JSONObject(it).getString("n") } ?: ""
    val otherName: String
        get() = store["cards"]?.let(::JSONArray)?.objects()?.firstOrNull { it.getString("p") != myCard.getString("p") }?.getString("n") ?: ""
    val pushValues: JSONObject? get() = store["push"]?.let(::JSONObject)

    private fun makeApi() = store["identity"]?.let { Api({ partner?.url() ?: store["url"]!! }, it, device) }

    // --- Hidden text ---

    private val lock = HiddenLock(app, name)

    /** Makes the key for hidden text, if the phone has a screen lock and there is no working key yet. */
    @Synchronized
    private fun prepareHidden() {
        if (store["identity"] == null || !lock.possible || (store["hidden"] != null && lock.works())) return
        val key = Core.newHiddenKey()
        val locked = lock.lock(key)
        val card = myCard.put("h", Core.hiddenRecipient(key))
        store.tx {
            store["hidden"] = locked
            store["card"] = card.toString()
            store["cards"]?.let(::JSONArray)?.objects()?.let { all ->
                store["cards"] = JSONArray(all.map { if (it.getString("d") == device) card else it }).toString()
            }
            // The other phone needs the public half. It comes signed by this phone.
            if (phase.value == Phase.Ready) enqueue("profile", quiet = true) { put("card", card) }
        }
        if (phase.value == Phase.Ready) queued()
    }

    /** Why text can't be hidden right now, or null if it can. */
    fun cantHide(): String? {
        if (!lock.possible) return "Give this phone a screen lock first. Hidden text is opened with it."
        runCatching { prepareHidden() }
        if (!myCard.has("h")) return "Hidden text doesn’t work on this phone."
        return if (JSONArray(readers).objects().all { it.has("h") }) null else "$otherName’s phone can’t open hidden text yet. It needs this version of the app, and a screen lock."
    }

    /** Asks for the fingerprint or PIN and returns the hidden parts, or null if the person changed their mind. */
    suspend fun openHidden(activity: Activity, m: Message): List<String>? {
        val key = lock.unlock(activity, store["hidden"] ?: throw IOException("The hidden text couldn’t be opened.")) ?: return null
        return withContext(Dispatchers.Default) {
            val parts = JSONArray(try { Core.openHidden(key, m.hidden!!) } catch (_: Exception) {
                // For example sent before the screen lock was taken away and set again.
                throw IOException("This text was locked for a key that this phone no longer has.")
            })
            List(parts.length()) { parts.getString(it) }
        }
    }

    /** Hides parts of a message that was sent before, on both phones. */
    fun hide(m: Message, spans: List<Span>) {
        if (spans.isEmpty() || m.hidden != null || m.type != "text") return
        store.tx {
            enqueue("hide", true) { put("ids", JSONArray().put(m.id)).put("spans", JSONArray(spans.map { JSONObject().put("start", it.start).put("end", it.end) })) }
            hideHere(m, spans)
        }
        queued()
    }

    /** Each phone takes the text from its own copy, so nobody can change what the other person wrote. */
    private fun hideHere(m: Message, spans: List<Span>) {
        if (m.hidden != null || spans.any { it.end > m.text.length }) return
        val (text, parts) = Hidden.split(m.text, spans)
        val card = JSONArray().put(myCard)
        if (!myCard.has("h")) return
        store.hide(m.id, text, Core.sealHidden(card.toString(), recovery, JSONArray(parts).toString()))
    }

    private fun changed() = changes.update { it + 1 }

    private fun enter(p: Phase) {
        store["phase"] = p.name
        phase.value = p
    }

    // --- Setting up ---

    /** Reads a setup code and registers this phone with the server. */
    fun begin(code: String, myName: String) {
        val s = JSONObject(Core.decodeSetup(code))
        if (!s.has("u") || !s.has("c")) throw IOException("This code belongs to the other step. Scan the one shown by the Pi or by the other phone.")
        val who = s.optJSONObject("w") // for a new phone of someone who is already in the chat
        if (who == null && myName.isBlank()) throw IOException("Write your name first, and scan the code again.")
        if (who != null && !lock.possible) throw IOException("Give this phone a screen lock first, and scan the code again. Hidden text is opened with it.")
        store.tx {
            if (store["code"] != s.getString("c")) {
                val id = Core.newIdentity()
                store["identity"] = id
                store["hidden"] = null
                store["card"] = Core.makeCard(id, who?.getString("p") ?: Core.newID(), who?.getString("n") ?: myName)
                store["code"] = s.getString("c")
            }
            store["url"] = s.getString("u").trimEnd('/')
            store["push"] = s.optJSONObject("f")?.toString()
        }
        runCatching { prepareHidden() } // if it fails, it is tried again each time the app is opened
        api = makeApi()
        val card = myCard
        val body = JSONObject().put("code", s.getString("c")).put("person", card.getString("p")).put("age", card.getString("a")).put("sign", card.getString("s"))
        val helper = s.optJSONArray("k")?.optJSONObject(0)
        if (who != null) body.put("hello", Base64.encodeToString(Core.sealHello(s.getString("s"), helper!!.toString(), card.toString()), Base64.NO_WRAP))
        val joined = try {
            api!!.json("POST", "/v1/join", body.toString().toByteArray())
        } catch (e: Refused) {
            throw IOException(if (e.code == "code") "This code has already been used or is too old. Ask for a new one." else "The Pi refused the code (${e.code}).")
        }
        if (who != null) store.tx {
            store["chat"] = s.getString("h")
            store["recovery"] = s.getString("r")
            store["cards"] = JSONArray().put(helper).put(card).toString()
            store["joinedAt"] = joined.optLong("cursor").toString()
            enter(Phase.Arriving)
        } else if (s.has("h")) {
            val theirs = s.getJSONArray("k")
            store.tx {
                store["chat"] = s.getString("h")
                store["recovery"] = s.getString("r")
                store["cards"] = JSONArray(theirs.objects() + card).toString()
                enter(Phase.ShowCard)
            }
        } else {
            store.tx {
                store["chat"] = Core.newID()
                enter(Phase.Recovery)
            }
        }
    }

    /** Only the public half of the recovery key is kept. */
    fun confirmRecovery(recoveryKey: String) = store.tx {
        store["recovery"] = Core.recoveryRecipient(recoveryKey)
        enter(Phase.Invite)
    }

    /** The code for the other phone. */
    fun invite(): String {
        val code = api!!.json("POST", "/v1/invites").getString("code")
        val s = JSONObject().put("u", store["url"]).put("c", code).put("h", chat).put("r", recovery).put("k", JSONArray().put(myCard))
        pushValues?.let { s.put("f", it) }
        return Core.encodeSetup(s.toString())
    }

    fun cardCode(): String = Core.encodeSetup(JSONObject().put("k", JSONArray().put(myCard)).toString())

    /** Trusts the phone whose code was just scanned. */
    fun addOther(code: String) {
        val s = JSONObject(Core.decodeSetup(code))
        val theirs = s.optJSONArray("k")?.objects().orEmpty()
        if (s.has("c") || theirs.size != 1 || theirs[0].getString("d") == device) {
            throw IOException("This isn't the right code. Scan the one that the other phone shows after it has scanned yours.")
        }
        store.tx { store["cards"] = JSONArray(listOf(myCard) + theirs).toString() }
        finish()
    }

    fun finish() {
        store.tx {
            // Tells a later restore who is who. It holds only public keys and the name.
            enqueue("profile", quiet = true) { put("card", myCard) }
            enter(Phase.Ready)
        }
        app.scope.launch { SyncWorker.now(app) }
        Push.start(app)
    }

    /** Pairs with the test partner in the same way as with a real phone. */
    fun setUpTest() {
        if (phase.value == Phase.Ready) return
        begin(partner!!.setupCode(), "Me")
        partner.accept(cardCode())
        finish()
    }

    // --- A lost phone ---

    private fun allOut() = store["cards"]?.let(::JSONArray)?.objects().orEmpty().filter { it.getString("p") != person }.let { o -> o.isNotEmpty() && o.all { it.has(OUT) } }

    /** True when the other person's phone has been shut out. */
    val shutOut = MutableStateFlow(allOut())

    /** False until the Pi has been told. */
    fun piKnows() = store["shutOut"] == null

    /**
     * Shuts the other person's phone out for good. From here on nothing more is
     * encrypted for it, and the Pi is told as soon as it can be reached.
     */
    fun shutOutOther() {
        store.tx {
            val all = JSONArray(cards).objects()
            val lost = all.filter { it.getString("p") != myCard.getString("p") && !it.has(OUT) }
            if (lost.isEmpty()) return@tx
            lost.forEach { it.put(OUT, System.currentTimeMillis()) }
            store["cards"] = JSONArray(all).toString()
            tellPiLater(lost.map { it.getString("d") })
            store["owe"] = null
        }
        shutOut.value = allOut()
        queued()
    }

    private fun tellPiLater(devices: List<String>) {
        store["shutOut"] = (store["shutOut"]?.split(",").orEmpty() + devices).distinct().joinToString(",").ifEmpty { null }
    }

    private fun tellPi(api: Api) {
        val lost = store["shutOut"] ?: return
        lost.split(",").forEach { api.json("DELETE", "/v1/devices/$it") }
        store["shutOut"] = null
        changed()
    }

    // --- Helping a new phone ---

    /** True on the old phone from when the new one has joined. Nothing more is written here then. */
    val leaving = MutableStateFlow(store["leaving"] != null)

    /** A new phone has joined, but hasn't been sent the history yet. */
    fun owesHistory() = store["owe"] != null

    /** Unlocks the key for hidden text, so that it can be locked again for the new phone. Null if the person changed their mind. */
    suspend fun unlockHidden(activity: Activity, title: String): String? = lock.unlock(activity, store["hidden"]!!, title)
    fun hasHidden() = store["hidden"] != null && lock.works() && store.allHidden().isNotEmpty()

    /**
     * Lets in a new phone, for the same person ([mine]) or for the other one,
     * and passes on the history. Goes on until that is done or it is cancelled.
     */
    suspend fun helpNewPhone(mine: Boolean, hiddenKey: String?, show: (Help) -> Unit) = withContext(Dispatchers.IO) {
        val to = store["owe"] ?: letIn(mine, show)
        var wait = 2_000L
        while (true) {
            try {
                show(Help.Sending)
                passOn(to, hiddenKey)
                break
            } catch (e: IOException) {
                failed(e)
                show(Help.NoPi)
                delay(wait)
                wait = minOf(wait * 2, 30_000)
            }
        }
        show(Help.Sent)
    }

    private suspend fun letIn(mine: Boolean, show: (Help) -> Unit): String {
        val other = theirCards().lastOrNull()
        val who = JSONObject().put("p", if (mine) person else other!!.getString("p")).put("n", if (mine) myName else other!!.getString("n"))
        val secret = Core.newID() // only in the code on the screen, never sent to the Pi
        val s = JSONObject().put("u", store["url"]).put("c", api!!.json("POST", "/v1/invites").getString("code")).put("h", chat).put("r", recovery)
            .put("k", JSONArray().put(JSONObject(myCard.toString()).apply { remove("h") })).put("s", secret).put("w", who)
        pushValues?.let { s.put("f", it) }
        if (isTest) s.put("u", partner!!.url())
        show(Help.Code(Core.encodeSetup(s.toString())))
        val until = System.currentTimeMillis() + CODE_LIFE
        while (System.currentTimeMillis() < until) {
            delay(1_500)
            val list = try { api!!.json("GET", "/v1/devices").getJSONArray("devices").objects() } catch (e: Refused) { throw e } catch (_: IOException) { continue }
            for (d in list) {
                val hello = d.optString("hello").takeIf { it.isNotEmpty() && it != "null" } ?: continue
                val card = runCatching { JSONObject(Core.openHello(identity, secret, d.getString("id"), d.getString("person"), Base64.decode(hello, Base64.DEFAULT))) }.getOrNull() ?: continue
                if (card.getString("p") != who.getString("p")) continue
                store.tx {
                    store["cards"] = JSONArray(JSONArray(cards).objects() + card).toString()
                    store["owe"] = card.getString("d")
                    if (mine) {
                        store["leaving"] = card.getString("d")
                        // The other person's phone only trusts it because this phone says so.
                        enqueue("phones", true) { put("card", card) }
                    }
                }
                leaving.value = store["leaving"] != null
                shutOut.value = allOut()
                queued()
                return card.getString("d")
            }
        }
        throw IOException("The code is too old now. Go back and make a new one.")
    }

    private suspend fun passOn(to: String, hiddenKey: String?) {
        flushing.withLock { flush() } // what was waiting here belongs to the history too
        val card = JSONArray(cards).objects().first { it.getString("d") == to }
        val maker = Core.newHistoryMaker(identity, hiddenKey.orEmpty(), card.toString(), cards, recovery)
        var after = 0L
        do {
            val page = api!!.json("GET", "/v1/headers?after=$after")
            maker.addHeaders(page.getJSONArray("headers").toString().toByteArray())
            after = page.getLong("next")
        } while (page.getBoolean("more"))
        for ((id, key) in store.oldKeys()) maker.addOld(id, key)
        for ((id, hidden) in store.allHidden()) maker.addHidden(id, hidden)
        sendKeys(to, maker.bytes())
        flushing.withLock { flush() }
    }

    private fun sendKeys(to: String, keys: ByteArray) {
        val file = seal(keys, JSONArray().put(JSONArray(cards).objects().first { it.getString("d") == to }).toString())
        val id = Core.newID()
        store.tx {
            val seq = enqueue("history", true, id, blobs = listOf(file.getString("id"))) { put("to", to).put("file", file) }
            store["gave:$id"] = JSONObject().put("seq", seq).put("file", file.getString("id")).toString()
            if (store["owe"] == to) store["owe"] = null
        }
    }

    /** If the move went wrong: the new phone is shut out again, and this one goes on as before. */
    fun stopLeaving() {
        val d = store["leaving"] ?: return
        store.tx {
            val all = JSONArray(cards).objects()
            all.first { it.getString("d") == d }.put(OUT, System.currentTimeMillis())
            store["cards"] = JSONArray(all).toString()
            tellPiLater(listOf(d))
            enqueue("phones", true) { put("out", JSONArray().put(d)) }
            store["leaving"] = null
            store["owe"] = null
        }
        leaving.value = false
        queued()
    }

    /** Another phone can't open some messages, because they were sent before it was known here. */
    private fun answer(to: String, ids: List<String>) {
        app.scope.launch(Dispatchers.IO) {
            try {
                val hs = api!!.json("POST", "/v1/headers", JSONObject().put("ids", JSONArray(ids)).toString().toByteArray()).getJSONArray("headers")
                val card = JSONArray(cards).objects().first { it.getString("d") == to && !it.has(OUT) }
                val maker = Core.newHistoryMaker(identity, "", card.toString(), cards, recovery)
                maker.addHeaders(hs.toString().toByteArray())
                for (id in ids) store.keyOf(id)?.let { maker.addOld(id, it) }
                sendKeys(to, maker.bytes())
                queued()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("keys", "not passed on: ${e.javaClass.simpleName}") // it asks again
            }
        }
    }

    // --- Being the new phone ---

    /** How much of the history is in place, from 0 to 1, or null while waiting for the other phone. */
    val arrived = MutableStateFlow<Float?>(null)

    private suspend fun CoroutineScope.arriveLoop() {
        var pause = 1_000L
        while (isActive) {
            if (phase.value != Phase.Arriving) {
                delay(300)
                continue
            }
            try {
                if (store["silent"] == null) waitForHistory()
                else pulling.withLock {
                    pull(0)
                    val now = store["cursor"]!!.toLong()
                    val end = store["silent"]!!.toLong()
                    arrived.value = if (end == 0L) 1f else (now.toFloat() / end).coerceAtMost(1f)
                    if (now >= end) arrive()
                }
                link.value = Link.Up
                pause = 1_000
            } catch (e: IOException) {
                if (!isActive) return
                failed(e)
                delay(pause)
                pause = minOf(pause * 2, 20_000)
            }
        }
    }

    private fun waitForHistory() {
        val answer = api!!.json("GET", "/v1/events?after=${store["joinedAt"]}&wait=25", holdSeconds = 25)
        for (e in answer.getJSONArray("events").objects()) {
            val from = e.getString("device")
            val m = runCatching { JSONObject(Core.openMessage(identity, cards, chat, e.getString("id"), from, Base64.decode(e.getString("data"), Base64.DEFAULT))) }.getOrNull() ?: continue
            if (m.getString("type") != "history" || m.getString("to") != device) continue
            val lines = keysIn(m)
            store.tx {
                learn(lines)
                val all = lines.filter { it.startsWith("card ") }.map { JSONObject(it.substring(5)) }.filter { it.getString("d") != device }
                store["cards"] = JSONArray(all + myCard).toString()
                store["history"] = JSONObject().put("id", e.getString("id")).put("device", from).put("seq", m.getLong("seq")).toString()
                store["cursor"] = "0"
                store["silent"] = e.getLong("cursor").toString()
            }
            arrived.value = 0f
            return
        }
        store["joinedAt"] = answer.getLong("next").toString()
    }

    private fun keysIn(m: JSONObject): List<String> = m.getJSONObject("file").let { f ->
        String(bytes(f.getString("id"), f.getString("sha256"))).lines().also { File(files, f.getString("id")).delete() }
    }

    private fun learn(lines: List<String>) = lines.forEach { line ->
        val part = line.split(" ")
        if (part.size == 3) when (part[0]) {
            "key" -> store.keepKey(part[1], part[2])
            "hidden" -> store.keepHidden(part[1], part[2])
        }
    }

    /** Everything is here. This person's old phones are shut out, and this one takes over. */
    private fun arrive() {
        store.tx {
            val history = JSONObject(store["history"]!!)
            val all = JSONArray(cards).objects()
            val old = all.filter { it.getString("p") == person && it.getString("d") != device }
            val still = old.filter { !it.has(OUT) }
            still.forEach { it.put(OUT, System.currentTimeMillis()) }
            store["cards"] = JSONArray(all).toString()
            tellPiLater(still.map { it.getString("d") })
            enqueue("phones", true) {
                put("card", myCard).put("ids", JSONArray().put(history.getString("id")))
                if (old.isNotEmpty()) put("out", JSONArray(old.map { it.getString("d") }))
            }
            // The keys have done their work. The other person's phone takes away its own.
            if (personOf(history.getString("device")) == person) enqueue("delete", true, deletes = listOf(history.getString("id"))) { put("refs", JSONArray().put(history)) }
            store["silent"] = null
            store["history"] = null
            enter(Phase.Ready)
            ask()
        }
        shutOut.value = allOut()
        queued()
        Push.start(app)
        app.scope.launch { app.notifier.refresh() }
    }

    /** Asks for the keys to what couldn't be opened, from the phone that sent it. */
    private fun ask() {
        val aside = store.aside()
        if (aside.isEmpty()) return
        // A phone that is no longer used can't answer, but the other person's phone can open the same messages.
        val helper = theirCards().lastOrNull { !it.has(OUT) }?.getString("d")
        for ((from, list) in aside.groupBy { if (isOut(it.second)) helper ?: it.second else it.second }) enqueue("ask", true) { put("to", from).put("ids", JSONArray(list.map { it.first })) }
    }

    // --- The test partner ---

    /** The pretend other person gets a new phone. */
    fun testPartnerScans(code: String) = partner!!.newPhone(code)

    var piOff: Boolean
        get() = partner?.off() ?: false
        set(value) {
            partner?.setOff(value)
            if (!value) kick.trySend(Unit)
        }

    fun partnerWrites(kind: String) = partner!!.sayHello(kind)

    fun destroy() {
        stopLive()
        partner?.stop()
        lock.forget()
        store.close()
        dir.deleteRecursively()
    }

    // --- Writing ---

    /** Signs and encrypts an event and puts it in the queue, all or nothing. */
    private fun enqueue(
        type: String, quiet: Boolean, id: String = Core.newID(), at: Long = System.currentTimeMillis(), blobs: List<String> = emptyList(),
        deletes: List<String> = emptyList(), saved: List<String> = emptyList(), fill: JSONObject.() -> Unit,
    ): Long = store.tx {
        val seq = store.nextSeq()
        val m = JSONObject().put("chat", chat).put("id", id).put("type", type).put("device", device).put("seq", seq).put("at", at).apply(fill)
        store.queue(id, quiet, blobs, deletes, saved, Core.sealMessage(identity, readers, recovery, m.toString()))
        seq
    }

    private fun queued() {
        changed()
        kick.trySend(Unit)
        SyncWorker.now(app)
    }

    fun sendText(written: String, spans: List<Span> = emptyList(), reply: String? = null) {
        val (text, parts) = Hidden.split(written, spans)
        val hidden = if (parts.isEmpty()) null else Core.sealHidden(readers, recovery, JSONArray(parts).toString())
        val id = Core.newID()
        val at = System.currentTimeMillis()
        store.tx {
            val seq = enqueue("text", false, id, at) { put("text", text); if (hidden != null) put("hidden", hidden); putOpt("reply", reply) }
            store.insert(Message(id, true, device, seq, "text", text, at, Status.Waiting, null, false, false, hidden = hidden, reply = reply), null)
        }
        queued()
    }

    fun sendPhotos(uris: List<Uri>, original: Boolean, reply: String? = null) {
        var about = reply // only the first one is the reply
        preparing.update { it + uris.size }
        app.scope.launch(Dispatchers.IO) {
            for (uri in uris) {
                try {
                    sendPhoto(Photos.prepare(app, uri, original), original, about)
                    about = null
                } catch (e: Throwable) { // also running out of memory
                    Log.w("photo", "prepare failed: ${e.javaClass.simpleName}")
                    problems.tryEmit("A photo couldn't be read and wasn't sent.")
                } finally {
                    Camera.forget(app, uri)
                    preparing.update { it - 1 }
                }
            }
        }
    }

    /** Encrypts a file and keeps it on the phone, ready to be uploaded. */
    private fun seal(plain: ByteArray, to: String = readers): JSONObject {
        val id = Core.newID()
        val sealed = Core.sealFile(to, recovery, plain)
        FileOutputStream(File(files, id)).use { it.write(sealed); it.fd.sync() }
        store["sha:$id"] = Core.shA256(sealed)
        return JSONObject().put("id", id).put("size", plain.size).put("sha256", Core.shA256(plain))
    }

    fun sendVoice(recording: ByteArray, ms: Long, reply: String? = null) {
        val file = seal(recording)
        val voice = JSONObject().put("file", file).put("ms", ms).put("mime", "audio/mp4")
        val id = Core.newID()
        val at = System.currentTimeMillis()
        store.tx {
            val seq = enqueue("voice", false, id, at, blobs = listOf(file.getString("id"))) { put("voice", voice).putOpt("reply", reply) }
            store.insert(Message(id, true, device, seq, "voice", "", at, Status.Waiting, null, false, false, reply = reply), null, voice.toString())
        }
        queued()
    }

    fun sendFiles(chosen: List<PickedFile>, reply: String? = null) {
        var about = reply
        preparing.update { it + chosen.size }
        app.scope.launch(Dispatchers.IO) {
            for (f in chosen) {
                try {
                    sendFile(Files.read(app, f.uri), f.name, f.mime, about)
                    about = null
                } catch (e: Files.Unsuitable) {
                    problems.tryEmit("${f.name} ${e.message}")
                } catch (e: Throwable) { // also running out of memory
                    Log.w("file", "prepare failed: ${e.javaClass.simpleName}")
                    problems.tryEmit("${f.name} couldn’t be read and wasn’t sent.")
                } finally {
                    preparing.update { it - 1 }
                }
            }
        }
    }

    fun sendFile(plain: ByteArray, name: String, mime: String, reply: String? = null) {
        val file = seal(plain)
        val doc = JSONObject().put("file", file).put("name", name).put("mime", mime)
        val id = Core.newID()
        val at = System.currentTimeMillis()
        store.tx {
            val seq = enqueue("file", false, id, at, blobs = listOf(file.getString("id"))) { put("doc", doc).putOpt("reply", reply) }
            store.insert(Message(id, true, device, seq, "file", "", at, Status.Waiting, null, false, false, reply = reply), null, null, doc.toString())
        }
        queued()
    }

    fun sendPhoto(p: Prepared, original: Boolean, reply: String? = null) {
        val full = seal(p.full)
        val thumb = seal(p.thumb)
        val photo = JSONObject().put("full", full).put("thumb", thumb).put("w", p.width).put("h", p.height).put("mime", p.mime)
        if (original) photo.put("original", true)
        val id = Core.newID()
        val at = System.currentTimeMillis()
        store.tx {
            val seq = enqueue("photo", false, id, at, blobs = listOf(thumb.getString("id"), full.getString("id"))) { put("photo", photo).putOpt("reply", reply) }
            store.insert(Message(id, true, device, seq, "photo", "", at, Status.Waiting, null, false, false, reply = reply), photo.toString())
        }
        queued()
    }

    fun delete(m: Message) {
        if (!m.mine || store.message(m.id) == null) return
        store.tx {
            enqueue("delete", true, deletes = listOf(m.id)) {
                put("refs", JSONArray().put(JSONObject().put("id", m.id).put("device", m.device).put("seq", m.seq)))
            }
            store.erase(m.id)
            // The files go once the server has the deletion, since the message itself may still be waiting.
            store["erase:${m.id}"] = m.files.joinToString(",").ifEmpty { null }
        }
        Files.forget(app, m.id)
        queued()
    }

    /** One reaction for each person. Choosing the same one again takes it back. */
    fun react(m: Message, emoji: String) {
        val now = if (m.reactions.any { it.mine && it.emoji == emoji }) "" else emoji
        store.tx {
            enqueue("reaction", now.isEmpty()) { put("ids", JSONArray().put(m.id)).put("emoji", now) }
            store.react(m.id, myCard.getString("p"), true, now, false)
        }
        queued()
    }

    /** From the notification. Liking twice doesn't take it back. */
    fun like(id: String) {
        val m = store.message(id) ?: return
        if (store.myReaction(id) != LIKE) react(m, LIKE)
    }

    fun unreadReactions() = if (phase.value == Phase.Ready) store.unreadReactions() else emptyList()
    fun message(id: String) = store.message(id)

    /** Called when the chat is open on the screen. */
    fun reactionsSeen() {
        if (store.unreadReactions().isEmpty()) return
        store.reactionsSeen()
        app.scope.launch { app.notifier.refresh() }
    }

    /** Called when messages have been on the open chat screen. */
    fun read(ids: List<String>) {
        if (ids.isEmpty()) return
        store.tx {
            store.markRead(ids)
            enqueue("receipt", true) { put("state", "read").put("ids", JSONArray(ids)) }
        }
        queued()
        app.scope.launch { app.notifier.refresh() }
    }

    fun saveToGallery(m: Message) {
        val photo = m.photo ?: return
        Photos.saveToGallery(app, photoBytes(photo, false), photo.mime, m.at)
        store.tx {
            store.markSaved(m.id)
            // The server is only told when the receiver has saved it. My own copy says nothing about theirs.
            if (!m.mine) enqueue("saved", true, saved = listOf(m.id)) { put("ids", JSONArray().put(m.id)) }
        }
        queued()
    }

    /** Only noted on this phone, so the Pi and the backup keep the file. */
    fun saveToDownloads(m: Message) {
        Files.saveToDownloads(app, plain(m))
        store.markSaved(m.id)
        changed()
    }

    // --- Reading ---

    fun messages(limit: Int) = store.messages(limit)
    fun unread() = if (phase.value == Phase.Ready) store.unread() else emptyList()
    fun photos() = store.photos()
    fun search(words: List<String>) = store.search(MOST_FOUND) { Search.matches(it, words) }
    fun newerThan(id: String) = store.newerThan(id)
    fun missing() = store.missing()
    fun waiting() = store.waiting()

    /** What is inside a file. It stays in memory and is never written to disk. */
    fun photoBytes(p: Photo, thumb: Boolean) = if (thumb) bytes(p.thumbId, p.thumbSha) else bytes(p.fullId, p.fullSha)

    fun voiceBytes(v: Voice) = bytes(v.fileId, v.sha)

    /** What a message holds, as the ordinary file it becomes outside the app. */
    fun plain(m: Message): Plain = when {
        m.photo != null -> Plain(Photos.name(m.photo.mime, m.at), m.photo.mime, photoBytes(m.photo, false))
        m.voice != null -> Plain(Files.voiceName(m.voice, m.at), m.voice.mime, voiceBytes(m.voice))
        m.doc != null -> Plain(m.doc.name, Files.mimeOf(m.doc), docBytes(m.doc))
        else -> throw IOException("nothing to save")
    }

    fun docBytes(d: Doc) = bytes(d.fileId, d.sha)
    fun has(d: Doc) = File(files, d.fileId).exists()

    private fun bytes(id: String, sha: String): ByteArray {
        fetch(id)
        val file = File(files, id)
        try {
            return store.keyOf(id)?.let { Core.openOldFile(it, file.readBytes(), sha) } ?: Core.openFile(identity, file.readBytes(), sha)
        } catch (e: Exception) {
            // Damaged on the phone: fetch it again next time, unless this phone still has to send it.
            if (store["sha:$id"] == null) file.delete()
            throw e
        }
    }

    fun hasFull(p: Photo) = File(files, p.fullId).exists()

    private fun fetch(id: String) {
        val target = File(files, id)
        val lock = fetching.getOrPut(id) { Mutex() }
        kotlinx.coroutines.runBlocking {
            lock.withLock { if (!target.exists()) api!!.download("/v1/blobs/$id", target) }
        }
    }

    // --- Talking to the server ---

    /** Sends what is waiting and fetches what is new. Used in the background. */
    suspend fun sync(): Boolean = withContext(Dispatchers.IO) {
        if (phase.value != Phase.Ready) return@withContext true
        try {
            flushing.withLock { flush() }
            // While the app is open, the open chat fetches by itself.
            if (live?.isActive != true) pulling.withLock { do { val more = pull(0) } while (more) }
            flushing.withLock { flush() } // the "delivered" receipts
            link.value = Link.Up
            true
        } catch (e: IOException) {
            failed(e)
            false
        }
    }

    private fun failed(e: IOException) {
        if (e is Refused && e.code == "unknown_device") link.value = Link.Removed
        else link.value = Link.Down
    }

    /** Keeps the chat up to date for as long as the app is on the screen. */
    fun startLive() {
        if (live?.isActive == true) return
        live = app.scope.launch(Dispatchers.IO) {
            launch { runCatching { prepareHidden() }.onFailure { Log.w("hidden", "no key: ${it.javaClass.simpleName}") } }
            launch { flushLoop() }
            launch { arriveLoop() }
            if (phase.value == Phase.Ready && store.aside().isNotEmpty()) {
                store.tx { ask() }
                kick.trySend(Unit)
            }
            launch { pullLoop() }
        }
        kick.trySend(Unit)
    }

    fun stopLive() {
        live?.cancel()
        live = null
        api?.letGo()
    }

    private suspend fun CoroutineScope.flushLoop() {
        var pause = 2_000L
        while (isActive) {
            if (phase.value == Phase.Ready && (store.hasOutgoing() || !piKnows())) {
                try {
                    flushing.withLock { flush() }
                    pause = 2_000
                } catch (e: IOException) {
                    failed(e)
                    withTimeoutOrNull(pause) { kick.receive() }
                    pause = minOf(pause * 2, 30_000)
                    continue
                }
            }
            kick.receive()
        }
    }

    private suspend fun CoroutineScope.pullLoop() {
        var pause = 1_000L
        while (isActive) {
            if (phase.value != Phase.Ready) {
                delay(300)
                continue
            }
            try {
                val before = link.value
                pulling.withLock {
                    if (before != Link.Up) {
                        pull(0)
                        link.value = Link.Up
                        kick.trySend(Unit)
                    } else pull(25)
                }
                pause = 1_000
            } catch (e: IOException) {
                if (!isActive) return
                failed(e)
                delay(pause)
                pause = minOf(pause * 2, 20_000)
            }
        }
    }

    private fun flush() {
        val api = api ?: return
        tellPi(api) // before anything else
        while (true) {
            val o = store.nextOutgoing() ?: return
            try {
                o.blobs.forEach { upload(api, it) }
                api.json("POST", "/v1/events", JSONObject().put("id", o.id).put("quiet", o.quiet).put("blobs", JSONArray(o.blobs))
                    .put("deletes", JSONArray(o.deletes)).put("saved", JSONArray(o.saved))
                    .put("data", Base64.encodeToString(o.data, Base64.NO_WRAP)).toString().toByteArray())
            } catch (e: Refused) {
                // These can't be cured by trying again. Everything else is kept and tried later.
                if (e.status == 413 || e.code == "taken" || (e.status == 400 && e.code != "body")) {
                    Log.w("sync", "refused: ${e.code}")
                    store.tx { store.advance(o.id, Status.Failed); store.sent(o.n) }
                    changed()
                    continue
                }
                throw e
            }
            store.tx {
                store.sent(o.n)
                store.advance(o.id, Status.Sent)
                o.blobs.forEach { store["sha:$it"] = null }
            }
            o.deletes.forEach { id ->
                store["erase:$id"]?.split(",")?.forEach { File(files, it).delete() }
                store["erase:$id"] = null
            }
            changed()
        }
    }

    private fun upload(api: Api, id: String) {
        val sha = store["sha:$id"] ?: return // already confirmed
        val file = File(files, id)
        val total = file.length()
        val status = api.json("GET", "/v1/blobs/$id/status")
        if (status.getBoolean("complete")) return
        var offset = status.getLong("received")
        RandomAccessFile(file, "r").use { f ->
            while (offset < total) {
                val part = ByteArray(minOf(1L shl 20, total - offset).toInt())
                f.seek(offset)
                f.readFully(part)
                offset = try {
                    api.json("POST", "/v1/blobs/$id?offset=$offset&sha256=$sha&total=$total", part).getLong("received")
                } catch (e: Refused) {
                    if (e.code != "offset") throw e
                    if (e.body.getBoolean("complete")) return
                    e.body.getLong("received")
                }
            }
        }
    }

    /** Fetches one batch. Returns true if there is more. */
    private fun pull(wait: Int): Boolean {
        val api = api ?: return false
        val after = store["cursor"]?.toLong() ?: 0
        val answer = api.json("GET", "/v1/events?after=$after&wait=$wait", holdSeconds = wait)
        val events = answer.getJSONArray("events").objects()
        val fetch = mutableListOf<String>()
        store.tx {
            val delivered = mutableListOf<String>()
            val before = store.aside().size
            for (e in events) receive(e, delivered, fetch)
            if (phase.value == Phase.Ready && store.aside().size > before) ask()
            store["cursor"] = answer.getLong("next").toString()
            if (delivered.isNotEmpty()) enqueue("receipt", true) { put("state", "delivered").put("ids", JSONArray(delivered)) }
        }
        if (events.isNotEmpty()) {
            changed()
            kick.trySend(Unit)
            app.scope.launch { app.notifier.refresh() }
        }
        if (shutOut.value != allOut()) shutOut.value = allOut()
        while (newKeys.isNotEmpty()) {
            val lines = keysIn(newKeys.removeFirst())
            store.tx {
                learn(lines)
                val delivered = mutableListOf<String>()
                for ((id, _, event) in store.aside()) if (store.keyOf(id) != null) receive(JSONObject(event), delivered, fetch)
                if (delivered.isNotEmpty()) enqueue("receipt", true) { put("state", "delivered").put("ids", JSONArray(delivered)) }
            }
            changed()
            kick.trySend(Unit)
            app.scope.launch { app.notifier.refresh() }
        }
        // Files that fail here are fetched when they are opened.
        for (id in fetch) runCatching { fetch(id) }.onSuccess { changed() }
        return answer.getBoolean("more")
    }

    /** Keys that another phone has sent after this one asked. Filled in and emptied by [pull]. */
    private val newKeys = ArrayDeque<JSONObject>()

    private fun receive(e: JSONObject, delivered: MutableList<String>, fetch: MutableList<String>) {
        val id = e.getString("id")
        val from = e.getString("device")
        if (from == device || store.known(id)) return
        // What was sent before this phone joined only builds up the chat: no receipts, notifications or downloads.
        val silent = e.getLong("cursor") <= (store["silent"]?.toLong() ?: 0)
        val data = Base64.decode(e.getString("data"), Base64.DEFAULT)
        val m = try {
            JSONObject(store.keyOf(id)?.let { Core.openOldMessage(it, cards, chat, id, from, data) } ?: Core.openMessage(identity, cards, chat, id, from, data))
        } catch (x: Exception) {
            if (x is CancellationException) throw x
            if (personOf(from) != null && !Core.canOpen(identity, data)) return store.putAside(id, from, e.toString())
            // Never shown as if it came from the other person, and it doesn't stop what comes after it.
            store.insert(Message(id, false, from, 0, "problem", x.message ?: "", e.getLong("at"), Status.Read, null, false, false), null)
            return
        }
        val seq = m.getLong("seq")
        store.arrived(from, seq)
        store.takeOut(id)
        val mine = samePerson(from, device)
        val ids = m.optJSONArray("ids")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
        when (m.getString("type")) {
            "text", "photo", "voice", "file" -> {
                val photo = m.optJSONObject("photo")
                val voice = m.optJSONObject("voice")
                val doc = m.optJSONObject("doc")
                store.insert(
                    Message(
                        id, mine, from, seq, m.getString("type"), m.optString("text"), e.getLong("at"), if (mine) Status.Sent else Status.Delivered, null, false, !mine,
                        hidden = m.optString("hidden").ifEmpty { null }?.let { store.oldHidden(id) ?: it }, reply = m.optString("reply").ifEmpty { null },
                    ),
                    photo?.toString(), voice?.toString(), doc?.toString(),
                )
                if (silent || mine) return
                delivered += id
                if (voice != null) fetch += voiceFrom(voice.toString()).fileId
                if (doc != null) docFrom(doc.toString()).let { if (it.size < AUTO_FETCH) fetch += it.fileId }
                if (photo != null) photoFrom(photo.toString()).let { p ->
                    fetch += p.thumbId
                    if (p.fullSize < AUTO_FETCH) fetch += p.fullId
                }
            }
            "hide" -> store.message(ids.first())?.let { hideHere(it, m.getJSONArray("spans").objects().map { s -> Span(s.getInt("start"), s.getInt("end")) }) }
            // A phone's new key for hidden text. Everything else on the card stays as it was when it was scanned.
            "profile" -> m.getJSONObject("card").let { new ->
                val all = JSONArray(cards).objects()
                val old = all.firstOrNull { it.getString("d") == from }
                if (old != null && new.has("h") && new.getString("a") == old.getString("a")) {
                    old.put("h", new.getString("h"))
                    store["cards"] = JSONArray(all).toString()
                }
            }
            "reaction" -> store.message(ids.first())?.let { to ->
                val emoji = m.optString("emoji")
                store.react(to.id, personOf(from) ?: from, mine, emoji, unread = !silent && !mine && to.mine && emoji.isNotEmpty())
            }
            "receipt" -> if (mine) { if (m.getString("state") == "read") store.markRead(ids) } else ids.forEach { store.advance(it, if (m.getString("state") == "read") Status.Read else Status.Delivered) }
            "saved" -> if (mine) ids.forEach { store.markSaved(it) }
            "phones" -> if (!silent) phones(from, m, ids)
            "history" -> if (!silent && m.getString("to") == device) newKeys += m
            "ask" -> if (!silent && m.getString("to") == device && !isOut(from)) answer(from, ids)
            "delete" -> m.optJSONArray("refs")?.objects().orEmpty().forEach { r ->
                val old = store.message(r.getString("id"))
                // Only the sender may delete.
                if (old != null && samePerson(old.device, from)) {
                    store.erase(old.id)
                    old.files.forEach { File(files, it).delete() }
                    Files.forget(app, old.id)
                }
                if (samePerson(r.getString("device"), from)) store.explained(r.getString("device"), r.getLong("seq"))
            }
        }
    }

    private fun isOut(device: String) = JSONArray(cards).objects().firstOrNull { it.getString("d") == device }?.has(OUT) ?: true
    private fun theirCards() = JSONArray(cards).objects().filter { it.getString("p") != person }

    /** Someone has a new phone, or has stopped using an old one. Each person can only say so about their own. */
    private fun phones(from: String, m: JSONObject, ids: List<String>) {
        if (isOut(from)) return
        val all = JSONArray(cards).objects().toMutableList()
        val whose = personOf(from)
        m.optJSONObject("card")?.let { new ->
            if (new.getString("p") == whose && all.none { it.getString("d") == new.getString("d") }) all += new.apply { remove(OUT) }
        }
        val out = m.optJSONArray("out")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
        all.filter { it.getString("d") in out && it.getString("p") == whose && it.getString("d") != device && !it.has(OUT) }.forEach { it.put(OUT, System.currentTimeMillis()) }
        store["cards"] = JSONArray(all).toString()
        // The new phone has used the keys that were sent from here, so they can go.
        for (id in ids) store["gave:$id"]?.let(::JSONObject)?.let { gave ->
            enqueue("delete", true, deletes = listOf(id)) { put("refs", JSONArray().put(JSONObject().put("id", id).put("device", device).put("seq", gave.getLong("seq")))) }
            File(files, gave.getString("file")).delete()
            store["gave:$id"] = null
        }
    }

    private fun personOf(device: String) = JSONArray(cards).objects().firstOrNull { it.getString("d") == device }?.getString("p")

    private fun samePerson(a: String, b: String) = a == b || (personOf(a) != null && personOf(a) == personOf(b))

    fun registerPush(token: String) {
        api?.json("POST", "/v1/push", JSONObject().put("token", token).toString().toByteArray())
    }

    companion object {
        const val MOST_FOUND = 200
        private const val CODE_LIFE = 29 * 60_000L // the Pi forgets the code after 30 minutes
        private const val OUT = "out" // on the card of a phone that has been shut out
        private const val LIKE = "👍"
        private const val AUTO_FETCH = 6_000_000L
    }
}

fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }
