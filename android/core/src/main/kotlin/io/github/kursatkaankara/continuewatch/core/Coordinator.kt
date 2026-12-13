package io.github.kursatkaankara.continuewatch.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

/** The embedded YouTube player, driven by the coordinator. */
interface PlayerPort {
    /** Shows [videoId] at [start] without playing; [rate] applies once it plays. */
    fun cue(videoId: String, start: Double, rate: Double)
    /** Plays [videoId] from [start] at [rate]. */
    fun load(videoId: String, start: Double, rate: Double)
    fun play()
    fun pause()
    fun seek(seconds: Double)
    fun stop()
    fun setRate(rate: Double)
    fun resolvePlaylist(listId: String, requestId: Int)
}

interface KeyValueStore {
    fun get(key: String): String?
    fun put(key: String, value: String?)
}

interface TitleFetcher {
    suspend fun videoTitle(videoId: String): String?
    suspend fun playlistTitle(listId: String): String?
}

/** YouTube IFrame API player states. */
object PlayerState {
    const val UNSTARTED = -1
    const val ENDED = 0
    const val PLAYING = 1
    const val PAUSED = 2
    const val BUFFERING = 3
    const val CUED = 5
}

data class PendingStart(
    val kind: String,
    val title: String,
    val items: List<String>,
    val playlistId: String?,
    val startIndex: Int,
    val startSeconds: Double,
)

data class PlayerError(val code: Int, val videoId: String, val index: Int, val message: String)

data class Notice(val id: Long, val text: String)

data class UiState(
    val deviceId: String,
    val deviceName: String,
    val pairingCode: String?,
    val brokers: List<String>,
    val linksUp: Int,
    val linksTotal: Int,
    val peers: List<PresenceDoc>,
    val session: SessionDoc?,
    val playback: PlaybackDoc?,
    val localPlaying: Boolean,
    val playerReady: Boolean,
    val titles: Map<String, String>,
    val busy: String?,
    val pendingStart: PendingStart?,
    val playerError: PlayerError?,
    val notice: Notice?,
    val history: List<HistoryEntry>,
    /** Speed new sessions started on this device play at. */
    val defaultRate: Double = 1.0,
) {
    val paired: Boolean get() = pairingCode != null
    /** True when another device owns the playback of the active session. */
    val remoteOwns: Boolean get() = session != null && playback != null && playback.device != deviceId
    val currentIndex: Int get() = playback?.index ?: 0
    val currentVideoId: String? get() = session?.items?.getOrNull(currentIndex)
    fun titleOf(videoId: String): String = titles[videoId] ?: videoId
}

/**
 * Platform independent heart of the app: keeps the shared state document,
 * talks to the brokers, enforces the focus lock and drives the player.
 *
 * All public methods must be called on the thread/dispatcher of [scope]
 * (the main thread in the apps). Transport callbacks are hopped onto it.
 */
class Coordinator(
    private val scope: CoroutineScope,
    private val store: KeyValueStore,
    private val player: PlayerPort,
    private val titleFetcher: TitleFetcher,
    private val transportFactory: (List<String>) -> Transport,
    private val platform: String,
    defaultDeviceName: String,
    private val now: () -> Long = System::currentTimeMillis,
) {
    companion object {
        val DEFAULT_BROKERS = listOf(
            "wss://broker.emqx.io:8084/mqtt",
            "wss://broker.hivemq.com:8884/mqtt",
        )
        const val HISTORY_LIMIT = 50
        const val TITLE_CACHE_LIMIT = 500

        fun isEndConfirmation(text: String): Boolean =
            text.trim().lowercase(Locale.ROOT).replace("i̇", "i").replace('ı', 'i') == "bitir"

        private const val K_DEVICE_ID = "deviceId"
        private const val K_DEVICE_NAME = "deviceName"
        private const val K_CODE = "code"
        private const val K_BROKERS = "brokers"
        private const val K_STATE = "state"
        private const val K_CLOCK = "clock"
        private const val K_HISTORY = "history"
        private const val K_TITLES = "titles"
        private const val K_DEFAULT_RATE = "defaultRate"

        /** Store key of this device's id, read by the Android widget. */
        const val KEY_DEVICE_ID = K_DEVICE_ID
        /** Store key of the shared state document (JSON), read by the Android widget. */
        const val KEY_STATE = K_STATE
        /** Store key of the video title cache (JSON object), read by the Android widget. */
        const val KEY_TITLES = K_TITLES
    }

    val deviceId: String
    private var deviceName: String
    private var code: String? = null
    private var crypto: ChannelCrypto? = null
    private var brokers: List<String> = DEFAULT_BROKERS
    private var defaultRate = 1.0
    /** Speed last given to the player; a different reported speed was picked in YouTube's menu. */
    private var requestedRate = 1.0

    private var transport: Transport? = null
    private var transportEpoch = 0
    private var wantConnected = false
    private var running = false
    private val linksUp = HashSet<Int>()
    private val stateSeenOnLink = HashSet<Int>()

    private var clock = 0L
    private var local: StateDoc? = null
    private val peers = LinkedHashMap<String, PresenceDoc>()
    private var history: List<HistoryEntry> = emptyList()
    private val titles = LinkedHashMap<String, String>()
    private val titleRequests = HashSet<String>()

    private var playerReady = false
    private var localPlaying = false
    private var lastPlayerState = PlayerState.UNSTARTED
    private var lastTime = 0.0
    private var lastDuration = 0.0
    private var loadedVideo: String? = null
    private var positionedRev = -1L

    private var busy: String? = null
    private var pendingStart: PendingStart? = null
    private var playerError: PlayerError? = null
    private var notice: Notice? = null
    private var noticeSeq = 0L
    private var resolveReq = 0
    private var resolvingLink: YouTubeLink? = null
    private var republishJob: Job? = null
    private var republishFrame = false
    private var resumeRequested = false
    private var resumeJob: Job? = null

    /** Latest scene frame this device published; re-sent when a peer comes online. */
    private var ownFrame: FrameDoc? = null

    /** Called (on the coordinator's thread) with scene frames other devices publish. */
    var onFrame: ((FrameDoc) -> Unit)? = null

    init {
        deviceId = store.get(K_DEVICE_ID) ?: "$platform-${randomHex(6)}".also { store.put(K_DEVICE_ID, it) }
        deviceName = store.get(K_DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: defaultDeviceName
        code = store.get(K_CODE)?.let { PairingCode.normalize(it) }
        crypto = code?.let { ChannelCrypto(it) }
        brokers = store.get(K_BROKERS)?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.ifEmpty { null } ?: DEFAULT_BROKERS
        clock = store.get(K_CLOCK)?.toLongOrNull() ?: 0L
        defaultRate = store.get(K_DEFAULT_RATE)?.toDoubleOrNull()?.let { PlaybackRates.normalize(it) } ?: 1.0
        local = store.get(K_STATE)?.let { decodeOrNull(StateDoc.serializer(), it) }
        history = store.get(K_HISTORY)?.let { decodeOrNull(ListSerializer(HistoryEntry.serializer()), it) } ?: emptyList()
        store.get(K_TITLES)?.let { decodeOrNull(MapSerializer(String.serializer(), String.serializer()), it) }?.let { titles.putAll(it) }
        if ((local?.rev ?: 0) > clock) clock = local!!.rev
    }

    private val _state = MutableStateFlow(buildUi())
    val state: StateFlow<UiState> = _state

    // ------------------------------------------------------------------ lifecycle

    /** Call once after creation. */
    fun start() {
        val doc = local
        val pb = doc?.playback
        if (doc != null && pb != null && pb.device == deviceId && pb.playing) {
            // The app was closed while playing: we are no longer playing.
            commit(doc.session, pb.copy(playing = false), publish = false)
        }
        doc?.session?.takeIf { it.isActive }?.let { requestTitles(it) }
        wantConnected = true
        connect()
        emit()
    }

    fun onForeground() {
        wantConnected = true
        connect()
        syncPlayer(force = true)
        emit()
    }

    fun onBackground() {
        cancelResume()
        pauseLocalAndPublish()
        wantConnected = false
        disconnect()
        emit()
    }

    /** Pause local playback and tell the other devices where we stopped. */
    fun pauseLocalAndPublish() {
        val pb = local?.playback
        if (localPlaying && active() != null && pb != null && pb.device == deviceId) {
            commit(local?.session, myPlayback(pb.index, lastTime, durationOr(pb), false, pb.rate))
        }
        if (localPlaying) player.pause()
        localPlaying = false
    }

    // ------------------------------------------------------------------ pairing & settings

    fun createPairing(): String {
        val c = PairingCode.generate()
        applyCode(c)
        return c
    }

    fun joinPairing(input: String): Boolean {
        val c = PairingCode.fromScan(input) ?: return false
        applyCode(c)
        return true
    }

    fun unpair() {
        disconnect()
        transport = null
        code = null
        crypto = null
        peers.clear()
        store.put(K_CODE, null)
        emit()
    }

    fun setDeviceName(name: String) {
        val n = name.trim()
        if (n.isEmpty() || n == deviceName) return
        deviceName = n
        store.put(K_DEVICE_NAME, n)
        reconnect()
    }

    /** Speed that sessions started on this device begin with. */
    fun setDefaultRate(rate: Double) {
        val r = PlaybackRates.normalize(rate)
        if (r == defaultRate) return
        defaultRate = r
        store.put(K_DEFAULT_RATE, r.toString())
        // Takes effect right away here, unless a speed was picked in the player this session.
        val s = active()
        val pb = local?.playback
        if (s != null && pb != null && !pb.manualRate) {
            if (localPlaying && pb.device == deviceId) {
                playerSetRate(r)
                commit(s, myPlayback(pb.index, lastTime, durationOr(pb), true, r))
                positionedRev = local?.rev ?: 0
            } else if (!localPlaying && loadedVideo != null) {
                playerSetRate(r) // the video waiting here starts at it
            }
        }
        emit()
    }

    fun setBrokers(list: List<String>) {
        val cleaned = list.map { it.trim() }.filter { it.startsWith("ws://") || it.startsWith("wss://") }
        brokers = cleaned.ifEmpty { DEFAULT_BROKERS }
        store.put(K_BROKERS, if (cleaned.isEmpty()) null else cleaned.joinToString("\n"))
        transport?.let { disconnect() }
        transport = null
        if (wantConnected) connect()
        emit()
    }

    private fun applyCode(c: String) {
        disconnect()
        transport = null
        code = c
        crypto = ChannelCrypto(c)
        peers.clear()
        store.put(K_CODE, c)
        if (wantConnected) connect()
        emit()
    }

    private fun reconnect() {
        disconnect()
        if (wantConnected) connect()
        emit()
    }

    // ------------------------------------------------------------------ transport

    private fun connect() {
        val c = crypto ?: return
        if (running) return
        running = true
        linksUp.clear()
        stateSeenOnLink.clear()
        val t = transport ?: transportFactory(brokers).also { transport = it }
        val epoch = ++transportEpoch
        t.start("${c.topicBase}/#", { MqttCodec.Will(presenceTopic(c), c.seal(encode(PresenceDoc.serializer(), presence(false)))) },
            object : TransportListener {
                override fun onLinkUp(linkId: Int) {
                    scope.launch { if (epoch == transportEpoch) handleLinkUp(linkId) }
                }

                override fun onLinkDown(linkId: Int) {
                    scope.launch { if (epoch == transportEpoch) { linksUp.remove(linkId); emit() } }
                }

                override fun onMessage(linkId: Int, topic: String, payload: ByteArray) {
                    scope.launch { if (epoch == transportEpoch) handleMessage(linkId, topic, payload) }
                }
            })
    }

    private fun disconnect() {
        if (!running) return
        running = false
        transportEpoch++
        val c = crypto
        val finals = if (c != null) listOf(presenceTopic(c) to c.seal(encode(PresenceDoc.serializer(), presence(false)))) else emptyList()
        transport?.stop(finals)
        linksUp.clear()
    }

    private fun handleLinkUp(linkId: Int) {
        val c = crypto ?: return
        if (!running) return
        linksUp += linkId
        stateSeenOnLink -= linkId
        transport?.publish(presenceTopic(c), c.seal(encode(PresenceDoc.serializer(), presence(true))), retain = true, linkId = linkId)
        val epoch = transportEpoch
        scope.launch {
            delay(Timing.RETAINED_WAIT_MS)
            if (epoch == transportEpoch && running && linkId in linksUp && linkId !in stateSeenOnLink) {
                local?.let { publishDoc(it, linkId) }
            }
        }
        emit()
    }

    private fun handleMessage(linkId: Int, topic: String, payload: ByteArray) {
        val c = crypto ?: return
        val prefix = c.topicBase + "/"
        if (!topic.startsWith(prefix)) return
        val plain = c.open(payload) ?: return
        val text = plain.toString(Charsets.UTF_8)
        val sub = topic.removePrefix(prefix)
        when {
            sub == "state" -> {
                stateSeenOnLink += linkId
                decodeOrNull(StateDoc.serializer(), text)?.let { applyIncoming(it) }
                if (resumeRequested) finishResume()
            }
            sub.startsWith("frame/") -> {
                val f = decodeOrNull(FrameDoc.serializer(), text) ?: return
                if (f.device == deviceId || f.jpeg.isEmpty()) return
                onFrame?.invoke(f)
            }
            sub.startsWith("presence/") -> {
                val p = decodeOrNull(PresenceDoc.serializer(), text) ?: return
                if (p.device == deviceId) return
                val prev = peers[p.device]
                if (prev == null || p.at >= prev.at) {
                    peers[p.device] = p
                    // A peer (re)connected: send it our state live, retained delivery is not
                    // reliable on every public broker.
                    if (p.online && (prev == null || p.at > prev.at) && local != null) scheduleRepublish(withFrame = true)
                    emit()
                }
            }
        }
    }

    private fun publishDoc(doc: StateDoc, linkId: Int?) {
        val c = crypto ?: return
        if (!running) return
        transport?.publish("${c.topicBase}/state", c.seal(encode(StateDoc.serializer(), doc)), retain = true, linkId = linkId)
    }

    private fun scheduleRepublish(withFrame: Boolean = false) {
        if (withFrame) republishFrame = true
        if (republishJob?.isActive == true) return
        republishJob = scope.launch {
            delay(Timing.REPUBLISH_DEBOUNCE_MS)
            local?.let { publishDoc(it, null) }
            if (republishFrame) {
                republishFrame = false
                ownFrame?.takeIf { it.sessionId == active()?.id }?.let { publishFrameDoc(it) }
            }
        }
    }

    private fun publishFrameDoc(f: FrameDoc) {
        val c = crypto ?: return
        if (!running) return
        transport?.publish(frameTopic(c), c.seal(encode(FrameDoc.serializer(), f)), retain = true, linkId = null)
    }

    private fun presenceTopic(c: ChannelCrypto) = "${c.topicBase}/presence/$deviceId"

    private fun frameTopic(c: ChannelCrypto) = "${c.topicBase}/frame/$deviceId"

    private fun presence(online: Boolean) = PresenceDoc(deviceId, deviceName, platform, online, now())

    // ------------------------------------------------------------------ state document

    /** Visible for tests: apply a decrypted document as if it came from a broker. */
    internal fun applyIncoming(doc: StateDoc) {
        if (doc.rev > clock) {
            clock = doc.rev
            store.put(K_CLOCK, clock.toString())
        }
        val cur = local
        val cmp = if (cur == null) 1 else compareDocs(doc, cur)
        when {
            cmp > 0 -> {
                val merged = mergeDocs(cur, doc)
                adopt(cur, merged, recommit = merged.session != doc.session)
            }
            cmp < 0 -> {
                // An older document can still carry progress we lack (watched items, the end).
                val merged = mergeDocs(doc, cur!!)
                if (merged.session != cur.session) adopt(cur, merged, recommit = true) else scheduleRepublish()
            }
        }
    }

    /**
     * Makes [doc] the local state. With [recommit] the result differs from what the
     * sender published (we contributed to it), so it goes out under a new revision
     * to keep every device on the same document.
     */
    private fun adopt(prev: StateDoc?, doc: StateDoc, recommit: Boolean) {
        local = doc
        persistState()
        onRemoteState(prev, doc)
        if (recommit) {
            val s = doc.session
            val pb = if (s != null && !s.isActive) doc.playback?.copy(playing = false) else doc.playback
            commit(s, pb)
        }
    }

    private fun onRemoteState(prev: StateDoc?, doc: StateDoc) {
        val s = doc.session
        val prevActive = prev?.session?.takeIf { it.isActive }
        if (s == null || !s.isActive) {
            if (prevActive != null) {
                if (localPlaying) player.pause()
                localPlaying = false
                player.stop()
                loadedVideo = null
                playerError = null
                notify(if (s?.status == SessionStatus.COMPLETED) "Oturum tamamlandı 🎉" else "Oturum sonlandırıldı.")
            }
            ensureHistory(doc)
            emit()
            return
        }

        if (prevActive?.id != s.id) {
            // A new session was started on another device.
            pendingStart = null
            busy = null
            resolveReq++
            playerError = null
            if (localPlaying) player.pause()
            localPlaying = false
            requestTitles(s)
        }
        val pb = doc.playback ?: PlaybackDoc(device = doc.origin)
        val target = s.items.getOrNull(pb.index) ?: s.items.first()
        if (pb.device != deviceId) {
            val n = now()
            if (localPlaying && pb.playing && !isStale(pb, n)) {
                player.pause()
                localPlaying = false
                notify("${pb.deviceName.ifEmpty { "Diğer cihaz" }} üzerinde devam ediyor")
            }
            if (!localPlaying) {
                val prevPb = prev?.playback
                if (loadedVideo != target || prevActive?.id != s.id) {
                    cueAt(target, estimatePosition(pb, n))
                } else if (prevPb == null || prevPb.playing != pb.playing || prevPb.index != pb.index) {
                    positionAt(target, estimatePosition(pb, n))
                }
            }
            if (prev?.playback?.index != pb.index) playerError = null
        }
        emit()
    }

    private fun commit(session: SessionDoc?, playback: PlaybackDoc?, publish: Boolean = true) {
        val prevOwner = local?.playback?.device
        val takeover = playback != null && playback.device == deviceId && prevOwner != null && prevOwner != deviceId
        clock += if (takeover) Timing.TAKEOVER_REV_JUMP else 1
        val doc = StateDoc(rev = clock, origin = deviceId, session = session, playback = playback)
        local = doc
        store.put(K_CLOCK, clock.toString())
        persistState()
        if (publish) publishDoc(doc, null)
        ensureHistory(doc)
        emit()
    }

    private fun persistState() {
        store.put(K_STATE, local?.let { encode(StateDoc.serializer(), it) })
    }

    private fun ensureHistory(doc: StateDoc) {
        val s = doc.session ?: return
        if (s.isActive || s.items.isEmpty()) return
        if (history.any { it.sessionId == s.id }) return
        val entry = HistoryEntry(
            sessionId = s.id,
            title = s.title.ifEmpty { s.items.firstOrNull()?.let { titles[it] } ?: "YouTube" },
            kind = s.kind,
            count = s.items.size,
            watchedCount = s.watched.size,
            status = s.status,
            finishedAt = now(),
        )
        history = (listOf(entry) + history).take(HISTORY_LIMIT)
        store.put(K_HISTORY, encode(ListSerializer(HistoryEntry.serializer()), history))
    }

    private fun active(): SessionDoc? = local?.session?.takeIf { it.isActive }

    private fun myPlayback(
        index: Int,
        position: Double,
        duration: Double,
        playing: Boolean,
        rate: Double,
        manualRate: Boolean = local?.playback?.manualRate ?: false,
    ) = PlaybackDoc(index, position, duration, playing, rate, now(), deviceId, deviceName, manualRate)

    /**
     * Speed playback starts at on this device: a speed picked in the player during this
     * session (on any device) wins, otherwise this device's default speed.
     */
    private fun startRate(): Double {
        val pb = local?.playback
        return if (pb != null && pb.manualRate && active() != null) pb.rate else defaultRate
    }

    private fun playerLoad(videoId: String, start: Double, rate: Double) {
        requestedRate = rate
        player.load(videoId, start, rate)
    }

    private fun playerCue(videoId: String, start: Double, rate: Double) {
        requestedRate = rate
        player.cue(videoId, start, rate)
    }

    private fun playerSetRate(rate: Double) {
        requestedRate = rate
        player.setRate(rate)
    }

    /** The player reports a speed nobody asked for: it was picked in YouTube's own menu. */
    private fun pickedInPlayer(rate: Double) = abs(rate - requestedRate) > 0.01

    private fun durationOr(pb: PlaybackDoc): Double = if (lastDuration > 0) lastDuration else pb.duration

    // ------------------------------------------------------------------ user actions

    /** A link was pasted/shared. Starts the (confirmable) creation of a new session. */
    fun submitLink(text: String) {
        if (active() != null) {
            notify("🔒 Aktif oturum bitmeden yeni video açılamaz.")
            return
        }
        val link = YouTubeLinks.parse(text)
        if (link == null) {
            notify("Geçerli bir YouTube video ya da oynatma listesi linki bulunamadı.")
            return
        }
        pendingStart = null
        val req = ++resolveReq
        if (link.playlistId != null) {
            busy = "Oynatma listesi okunuyor…"
            resolvingLink = link
            player.resolvePlaylist(link.playlistId, req)
        } else {
            val videoId = link.videoId ?: return
            busy = "Video bilgisi alınıyor…"
            scope.launch {
                val title = withTimeoutOrNull(5_000) { titleFetcher.videoTitle(videoId) }
                if (req != resolveReq || active() != null) return@launch
                if (title != null) rememberTitle(videoId, title)
                busy = null
                pendingStart = PendingStart(SessionKind.VIDEO, title ?: "", listOf(videoId), null, 0, (link.startSeconds ?: 0).toDouble())
                emit()
            }
        }
        emit()
    }

    fun onPlaylistResolved(requestId: Int, ids: List<String>, error: String?) {
        if (requestId != resolveReq) return
        val link = resolvingLink ?: return
        val listId = link.playlistId ?: return
        resolvingLink = null
        if (active() != null) {
            busy = null
            emit()
            return
        }
        val items = ids.filter { it.length == 11 }
        if (items.isEmpty()) {
            busy = null
            player.stop()
            notify("Oynatma listesi okunamadı" + (error?.let { " ($it)" } ?: "") + ". Liste herkese açık ya da liste dışı olmalı.")
            emit()
            return
        }
        var startIndex = link.videoId?.let { items.indexOf(it) } ?: -1
        val exactVideo = startIndex >= 0
        if (startIndex < 0) startIndex = ((link.index ?: 1) - 1).coerceIn(0, items.size - 1)
        val startSeconds = if (exactVideo) (link.startSeconds ?: 0).toDouble() else 0.0
        scope.launch {
            val title = withTimeoutOrNull(5_000) { titleFetcher.playlistTitle(listId) }
            if (requestId != resolveReq || active() != null) return@launch
            busy = null
            pendingStart = PendingStart(SessionKind.PLAYLIST, title ?: "Oynatma listesi", items, listId, startIndex, startSeconds)
            emit()
        }
    }

    fun cancelPendingStart() {
        resolveReq++
        resolvingLink = null
        pendingStart = null
        busy = null
        if (active() == null) player.stop()
        emit()
    }

    fun confirmStart() {
        val p = pendingStart ?: return
        pendingStart = null
        if (active() != null) {
            notify("🔒 Aktif oturum bitmeden yeni video açılamaz.")
            emit()
            return
        }
        val session = SessionDoc(
            id = UUID.randomUUID().toString(),
            kind = p.kind,
            title = p.title,
            playlistId = p.playlistId,
            items = p.items,
            watched = emptyList(),
            status = SessionStatus.ACTIVE,
            createdAt = now(),
        )
        playerError = null
        val videoId = p.items[p.startIndex]
        playerLoad(videoId, p.startSeconds, defaultRate)
        loadedVideo = videoId
        lastTime = p.startSeconds
        lastDuration = 0.0
        commit(session, myPlayback(p.startIndex, p.startSeconds, 0.0, true, defaultRate, manualRate = false))
        positionedRev = local?.rev ?: 0
        requestTitles(session)
    }

    /** Take over playback on this device at the shared position. */
    fun continueHere() {
        val s = active() ?: return
        val pb = local?.playback ?: return
        val target = s.items.getOrNull(pb.index) ?: return
        val pos = if (pb.device == deviceId) {
            if (loadedVideo == target && lastTime > 0) lastTime else pb.position
        } else {
            estimatePosition(pb, now())
        }
        playerError = null
        playerLoad(target, pos, startRate())
        loadedVideo = target
        positionedRev = local?.rev ?: 0
        emit()
    }

    /**
     * "Continue here" as soon as the latest shared state is known: the app may just have
     * been opened from the widget and still be connecting. Falls back to the state at hand
     * after [Timing.RESUME_WAIT_MS].
     */
    fun requestResume() {
        if (localPlaying) return
        resumeRequested = true
        resumeJob?.cancel()
        if (running && stateSeenOnLink.isNotEmpty()) {
            finishResume()
            return
        }
        resumeJob = scope.launch {
            delay(Timing.RESUME_WAIT_MS)
            resumeJob = null
            finishResume()
        }
    }

    private fun finishResume() {
        if (!resumeRequested) return
        cancelResume()
        if (active() == null) {
            notify("Devam edilecek aktif oturum yok.")
            return
        }
        if (!localPlaying) continueHere()
    }

    private fun cancelResume() {
        resumeRequested = false
        resumeJob?.cancel()
        resumeJob = null
    }

    /**
     * Shares a still of the current scene so the other devices (the Android widget) can
     * show where playback is. Only frames of the active session's current item are sent.
     */
    fun publishFrame(jpeg: ByteArray, videoId: String, position: Double): Boolean {
        val s = active() ?: return false
        val pb = local?.playback ?: return false
        if (jpeg.isEmpty() || s.items.getOrNull(pb.index) != videoId) return false
        val frame = FrameDoc(
            sessionId = s.id,
            videoId = videoId,
            index = pb.index,
            position = position,
            at = now(),
            device = deviceId,
            deviceName = deviceName,
            jpeg = Base64.getEncoder().encodeToString(jpeg),
        )
        ownFrame = frame
        publishFrameDoc(frame)
        return true
    }

    fun togglePlay() {
        if (localPlaying) {
            player.pause()
            return
        }
        val s = active() ?: return
        val pb = local?.playback ?: return
        val target = s.items.getOrNull(pb.index)
        if (pb.device == deviceId && loadedVideo == target && lastPlayerState == PlayerState.PAUSED) {
            player.play()
        } else {
            continueHere()
        }
    }

    fun next() {
        val s = active() ?: return
        val pb = local?.playback ?: return
        if (pb.index + 1 < s.items.size) goTo(s, pb.index + 1)
    }

    fun previous() {
        val s = active() ?: return
        val pb = local?.playback ?: return
        if (pb.index > 0) goTo(s, pb.index - 1)
    }

    /** Skip the current (unplayable) item; it counts as done. */
    fun skipCurrent() {
        val s = active() ?: return
        val pb = local?.playback ?: return
        playerError = null
        advance(s, pb.index, markWatched = true)
    }

    fun retryCurrent() {
        playerError = null
        continueHere()
    }

    /** Emergency exit from the focus lock; [confirmation] must be "bitir". */
    fun forceEnd(confirmation: String): Boolean {
        if (!isEndConfirmation(confirmation)) return false
        val s = active() ?: return false
        finish(s, SessionStatus.ENDED)
        return true
    }

    private fun goTo(s: SessionDoc, index: Int) {
        playerError = null
        val videoId = s.items[index]
        val rate = startRate()
        playerLoad(videoId, 0.0, rate)
        loadedVideo = videoId
        lastTime = 0.0
        lastDuration = 0.0
        commit(s, myPlayback(index, 0.0, 0.0, true, rate))
        positionedRev = local?.rev ?: 0
    }

    private fun advance(s: SessionDoc, index: Int, markWatched: Boolean) {
        val watched = if (markWatched) (s.watched + index).distinct().sorted() else s.watched
        val updated = s.copy(watched = watched)
        if (index + 1 < updated.items.size) {
            goTo(updated, index + 1)
        } else {
            finish(updated, SessionStatus.COMPLETED)
        }
    }

    private fun finish(s: SessionDoc, status: String) {
        val pb = local?.playback
        if (localPlaying) player.pause()
        localPlaying = false
        player.stop()
        loadedVideo = null
        playerError = null
        commit(
            s.copy(status = status),
            (pb ?: PlaybackDoc()).copy(playing = false, at = now(), device = deviceId, deviceName = deviceName),
        )
        notify(
            if (status == SessionStatus.COMPLETED) "Oturum tamamlandı 🎉 Artık yeni bir video açabilirsin."
            else "Oturum sonlandırıldı."
        )
    }

    // ------------------------------------------------------------------ player events

    fun onPlayerReady() {
        playerReady = true
        syncPlayer(force = true)
        emit()
    }

    fun onPlayerApiError() {
        notify("YouTube oynatıcısı yüklenemedi. İnternet bağlantını kontrol et.")
    }

    fun onPlayerMeta(videoId: String, title: String) {
        if (title.isNotBlank() && titles[videoId] != title) {
            rememberTitle(videoId, title)
            emit()
        }
    }

    fun onPlayerState(state: Int, videoId: String?, time: Double, duration: Double, rate: Double) {
        lastPlayerState = state
        val s = active()
        if (s == null) {
            // Nothing may play outside of a session.
            if (state == PlayerState.PLAYING || state == PlayerState.BUFFERING) {
                player.stop()
                loadedVideo = null
            }
            localPlaying = false
            emit()
            return
        }
        val pb = local?.playback
        val expected = s.items.getOrNull(pb?.index ?: 0) ?: s.items.first()
        if (videoId != null && videoId != expected) {
            if (state == PlayerState.PLAYING || state == PlayerState.BUFFERING) enforce(expected)
            return
        }
        lastTime = time
        if (duration > 0) lastDuration = duration
        when (state) {
            PlayerState.PLAYING -> onLocalPlaying(s, time, duration, rate)
            PlayerState.PAUSED -> onLocalPaused(time)
            PlayerState.ENDED -> onLocalEnded(s)
        }
        emit()
    }

    fun onPlayerTick(state: Int, videoId: String?, time: Double, duration: Double, rate: Double) {
        val s = active() ?: return
        val pb = local?.playback ?: return
        val expected = s.items.getOrNull(pb.index) ?: return
        if (videoId != null && videoId != expected) return
        lastTime = time
        if (duration > 0) lastDuration = duration
        if (state == PlayerState.PLAYING && localPlaying && pb.device == deviceId && pb.playing) {
            maybePublishProgress(s, pb, time, duration, rate)
        }
    }

    fun onPlayerError(code: Int, videoId: String?) {
        val s = active() ?: return
        val pb = local?.playback ?: return
        val vid = s.items.getOrNull(pb.index) ?: return
        if (videoId != null && videoId != vid) return
        val message = when (code) {
            2 -> "Geçersiz video."
            5 -> "Oynatıcı bu videoyu oynatamadı (HTML5 hatası)."
            100 -> "Video bulunamadı, silinmiş ya da gizli."
            101, 150 -> "Bu video uygulama içinde oynatılamıyor: sahibi gömülü oynatmayı kapatmış ya da YouTube oturum açma doğrulaması istiyor. YouTube'da açabilir veya atlayabilirsin."
            152, 153 -> "YouTube oynatıcı yapılandırma hatası ($code)."
            else -> "Oynatma hatası ($code)."
        }
        localPlaying = false
        playerError = PlayerError(code, vid, pb.index, message)
        emit()
    }

    private fun onLocalPlaying(s: SessionDoc, time: Double, duration: Double, rate: Double) {
        localPlaying = true
        playerError = null
        val pb = local?.playback
        val mine = pb != null && pb.device == deviceId
        if (pb != null && mine && pb.playing) {
            maybePublishProgress(s, pb, time, duration, rate)
            return
        }
        var position = time
        var useRate = rate
        var manual = pb?.manualRate ?: false
        if (pb != null && !mine) {
            // We are taking over. If the other device moved on since we positioned
            // the player, jump to its current position.
            val est = estimatePosition(pb, now())
            val dur = if (duration > 0) duration else pb.duration
            val newer = (local?.rev ?: 0) > positionedRev
            if (newer && abs(est - time) > Timing.CORRECTION_THRESHOLD_S && (dur <= 0 || est < dur - 2)) {
                player.seek(est)
                position = est
            }
        }
        if (pickedInPlayer(rate)) {
            // Picked in YouTube's menu before pressing play: keep it for the session.
            manual = true
            requestedRate = rate
        } else {
            val want = startRate()
            if (abs(rate - want) > 0.01) {
                playerSetRate(want)
                useRate = want
            }
        }
        val index = pb?.index ?: 0
        val dur = if (duration > 0) duration else pb?.duration ?: 0.0
        commit(s, myPlayback(index, position, dur, true, useRate, manual))
        positionedRev = local?.rev ?: 0
    }

    private fun onLocalPaused(time: Double) {
        localPlaying = false
        val pb = local?.playback ?: return
        if (pb.device == deviceId && pb.playing) {
            commit(local?.session, myPlayback(pb.index, time, durationOr(pb), false, pb.rate))
        }
    }

    private fun onLocalEnded(s: SessionDoc) {
        localPlaying = false
        val pb = local?.playback ?: return
        if (pb.device != deviceId) return
        advance(s, pb.index, markWatched = true)
    }

    private fun maybePublishProgress(s: SessionDoc, pb: PlaybackDoc, time: Double, duration: Double, rate: Double) {
        val n = now()
        val expectedPos = pb.position + (n - pb.at) / 1000.0 * pb.rate
        val markWatched = duration > 0 && time >= duration * 0.9 && pb.index !in s.watched
        val picked = pickedInPlayer(rate)
        if (picked) requestedRate = rate
        val manual = pb.manualRate || picked
        val needed = abs(time - expectedPos) > Timing.SEEK_THRESHOLD_S ||
            abs(rate - pb.rate) > 0.01 ||
            manual != pb.manualRate ||
            n - pb.at >= Timing.HEARTBEAT_MS ||
            (pb.duration <= 0 && duration > 0) ||
            markWatched
        if (!needed) return
        val session = if (markWatched) s.copy(watched = (s.watched + pb.index).distinct().sorted()) else s
        commit(session, myPlayback(pb.index, time, if (duration > 0) duration else pb.duration, true, rate, manual))
        positionedRev = local?.rev ?: 0
    }

    private fun enforce(expected: String) {
        notify("🔒 Odak modu: bu oturumda başka video açılamaz.")
        val pb = local?.playback
        if (pb != null && pb.device == deviceId && localPlaying) {
            playerLoad(expected, lastTime, pb.rate)
        } else {
            val pos = if (pb == null) 0.0 else if (pb.device == deviceId) pb.position else estimatePosition(pb, now())
            playerCue(expected, pos, startRate())
            localPlaying = false
        }
        loadedVideo = expected
        emit()
    }

    private fun syncPlayer(force: Boolean) {
        if (!playerReady || localPlaying) return
        val s = active() ?: return
        val pb = local?.playback ?: return
        val target = s.items.getOrNull(pb.index) ?: return
        val pos = if (pb.device == deviceId) pb.position else estimatePosition(pb, now())
        if (force || loadedVideo != target) cueAt(target, pos)
    }

    private fun cueAt(videoId: String, position: Double) {
        playerCue(videoId, position, startRate())
        loadedVideo = videoId
        lastTime = position
        positionedRev = local?.rev ?: 0
    }

    private fun positionAt(videoId: String, position: Double) {
        if (loadedVideo == videoId && lastPlayerState == PlayerState.PAUSED) {
            player.seek(position)
            lastTime = position
            positionedRev = local?.rev ?: 0
        } else {
            cueAt(videoId, position)
        }
    }

    // ------------------------------------------------------------------ titles

    private fun requestTitles(s: SessionDoc) {
        val missing = s.items.filter { it !in titles && it !in titleRequests }.distinct()
        if (missing.isEmpty()) return
        titleRequests += missing
        scope.launch {
            for (chunk in missing.chunked(4)) {
                val results = chunk.map { id -> async { id to withTimeoutOrNull(10_000) { titleFetcher.videoTitle(id) } } }.awaitAll()
                var changed = false
                for ((id, t) in results) {
                    titleRequests -= id
                    if (t != null) {
                        titles[id] = t
                        changed = true
                    }
                }
                if (changed) {
                    persistTitles()
                    emit()
                }
            }
        }
    }

    private fun rememberTitle(videoId: String, title: String) {
        titles[videoId] = title
        persistTitles()
    }

    private fun persistTitles() {
        while (titles.size > TITLE_CACHE_LIMIT) titles.remove(titles.keys.first())
        store.put(K_TITLES, encode(MapSerializer(String.serializer(), String.serializer()), titles))
    }

    // ------------------------------------------------------------------ ui

    private fun notify(text: String) {
        notice = Notice(++noticeSeq, text)
        emit()
    }

    private fun emit() {
        _state.value = buildUi()
    }

    private fun buildUi(): UiState {
        val s = active()
        return UiState(
            deviceId = deviceId,
            deviceName = deviceName,
            pairingCode = code,
            brokers = brokers,
            linksUp = linksUp.size,
            linksTotal = if (code == null) 0 else brokers.size,
            peers = peers.values.sortedWith(compareByDescending<PresenceDoc> { it.online }.thenBy { it.name }),
            session = s,
            playback = if (s != null) local?.playback else null,
            localPlaying = localPlaying,
            playerReady = playerReady,
            titles = HashMap(titles),
            busy = busy,
            pendingStart = pendingStart,
            playerError = playerError,
            notice = notice,
            history = history,
            defaultRate = defaultRate,
        )
    }

    // ------------------------------------------------------------------ helpers

    private fun <T> encode(serializer: kotlinx.serialization.KSerializer<T>, value: T): String =
        ProtocolJson.encodeToString(serializer, value)

    private fun ChannelCrypto.seal(text: String): ByteArray = seal(text.toByteArray(Charsets.UTF_8))

    private fun <T> decodeOrNull(serializer: kotlinx.serialization.KSerializer<T>, text: String): T? =
        try {
            ProtocolJson.decodeFromString(serializer, text)
        } catch (e: Exception) {
            null
        }

    private fun randomHex(bytes: Int): String = ByteArray(bytes).also { SecureRandom().nextBytes(it) }.toHex()
}
