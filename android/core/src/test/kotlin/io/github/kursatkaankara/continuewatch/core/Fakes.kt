package io.github.kursatkaankara.continuewatch.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class MemStore : KeyValueStore {
    val map = HashMap<String, String>()
    override fun get(key: String): String? = map[key]
    override fun put(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }
}

class FakeTitles : TitleFetcher {
    override suspend fun videoTitle(videoId: String): String = "Video $videoId"
    override suspend fun playlistTitle(listId: String): String = "Liste $listId"
}

/** In-memory MQTT broker with retained messages and last wills. */
class FakeBroker {
    val retained = LinkedHashMap<String, ByteArray>()
    val clients = ArrayList<FakeTransport>()

    /** While true, deliveries are queued (messages "on the wire"); [flush] delivers them. */
    var hold = false
    private val queued = ArrayList<Triple<FakeTransport, String, ByteArray>>()

    /** False simulates a broker that does not deliver retained messages. */
    var keepsRetained = true

    fun publish(topic: String, payload: ByteArray, retain: Boolean) {
        if (retain && keepsRetained) {
            if (payload.isEmpty()) retained.remove(topic) else retained[topic] = payload
        }
        for (c in clients.toList()) {
            if (!c.matches(topic)) continue
            if (hold) queued += Triple(c, topic, payload) else c.deliver(topic, payload)
        }
    }

    fun flush() {
        hold = false
        val q = queued.toList()
        queued.clear()
        for ((c, t, p) in q) c.deliver(t, p)
    }
}

class FakeTransport(private val broker: FakeBroker) : Transport {
    override val linkCount = 1
    private var listener: TransportListener? = null
    private var filter = ""
    private var will: (() -> MqttCodec.Will)? = null
    var up = false
        private set

    override fun start(subscribeFilter: String, will: () -> MqttCodec.Will, listener: TransportListener) {
        filter = subscribeFilter
        this.will = will
        this.listener = listener
        up = true
        broker.clients += this
        listener.onLinkUp(0)
        for ((t, p) in broker.retained.toList()) if (matches(t)) listener.onMessage(0, t, p)
    }

    override fun publish(topic: String, payload: ByteArray, retain: Boolean, linkId: Int?) {
        if (up) broker.publish(topic, payload, retain)
    }

    override fun stop(finalMessages: List<Pair<String, ByteArray>>) {
        if (!up) return
        for ((t, p) in finalMessages) broker.publish(t, p, true)
        up = false
        broker.clients -= this
    }

    /** Connection lost without DISCONNECT: the broker publishes the will. */
    fun crash() {
        up = false
        broker.clients -= this
        will?.invoke()?.let { broker.publish(it.topic, it.payload, it.retain) }
    }

    fun matches(topic: String): Boolean = filter.endsWith("/#") && topic.startsWith(filter.dropLast(1))

    fun deliver(topic: String, payload: ByteArray) {
        if (up) listener?.onMessage(0, topic, payload)
    }
}

/** Simulates the YouTube IFrame player: commands are logged, events are posted asynchronously. */
class FakePlayer(private val scope: CoroutineScope) : PlayerPort {
    lateinit var coordinator: Coordinator
    val log = ArrayList<String>()
    var videoId: String? = null
    var time = 0.0
    var duration = 600.0
    var state = PlayerState.UNSTARTED
    var playbackRate = 1.0
    var playlists: Map<String, List<String>> = emptyMap()

    private fun emit(s: Int) {
        state = s
        val id = videoId
        val t = time
        val d = duration
        val r = playbackRate
        scope.launch { coordinator.onPlayerState(s, id, t, d, r) }
    }

    override fun cue(videoId: String, start: Double, rate: Double) {
        log += "cue $videoId ${start.toInt()}"
        this.videoId = videoId
        time = start
        playbackRate = rate
        emit(PlayerState.CUED)
    }

    override fun load(videoId: String, start: Double, rate: Double) {
        log += "load $videoId ${start.toInt()}"
        this.videoId = videoId
        time = start
        playbackRate = rate
        emit(PlayerState.BUFFERING)
        emit(PlayerState.PLAYING)
    }

    override fun play() {
        log += "play"
        emit(PlayerState.PLAYING)
    }

    override fun pause() {
        log += "pause"
        if (state == PlayerState.PLAYING || state == PlayerState.BUFFERING) emit(PlayerState.PAUSED)
    }

    override fun seek(seconds: Double) {
        log += "seek ${seconds.toInt()}"
        time = seconds
    }

    override fun stop() {
        log += "stop"
        videoId = null
        state = PlayerState.UNSTARTED
    }

    override fun setRate(rate: Double) {
        log += "rate $rate"
        playbackRate = rate
    }

    override fun resolvePlaylist(listId: String, requestId: Int) {
        log += "resolve $listId"
        val ids = playlists[listId] ?: emptyList()
        scope.launch { coordinator.onPlaylistResolved(requestId, ids, if (ids.isEmpty()) "not found" else null) }
    }

    /** Playback advanced by [seconds]; sends a tick like the real bridge. */
    fun advance(seconds: Double) {
        if (state != PlayerState.PLAYING) return
        time += seconds * playbackRate
        val id = videoId
        val t = time
        val d = duration
        val r = playbackRate
        scope.launch { coordinator.onPlayerTick(PlayerState.PLAYING, id, t, d, r) }
    }

    fun end() {
        time = duration
        emit(PlayerState.ENDED)
    }

    /** The user clicked an end-screen suggestion inside the iframe. */
    fun userOpensForeign(id: String) {
        videoId = id
        time = 0.0
        emit(PlayerState.PLAYING)
    }

    /** The user pressed the YouTube play button inside the iframe. */
    fun userPressesPlay() = play()

    /** The user seeks inside the iframe while it is playing. */
    fun userSeeks(seconds: Double) {
        time = seconds
        val id = videoId
        scope.launch { coordinator.onPlayerTick(PlayerState.PLAYING, id, seconds, duration, playbackRate) }
    }
}
