package io.github.kursatkaankara.continuewatch.core

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

interface TransportListener {
    fun onLinkUp(linkId: Int)
    fun onLinkDown(linkId: Int)
    fun onMessage(linkId: Int, topic: String, payload: ByteArray)
}

/** One or more broker links. Implementations may call the listener from any thread. */
interface Transport {
    val linkCount: Int
    fun start(subscribeFilter: String, will: () -> MqttCodec.Will, listener: TransportListener)
    fun publish(topic: String, payload: ByteArray, retain: Boolean, linkId: Int? = null)
    fun stop(finalMessages: List<Pair<String, ByteArray>>)
}

/** Publishes to and subscribes on every configured broker at the same time. */
class MqttTransport(private val urls: List<String>, private val http: OkHttpClient) : Transport {
    private val timer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "cw-mqtt-timer").apply { isDaemon = true }
    }
    @Volatile private var links: List<MqttLink> = emptyList()

    override val linkCount: Int get() = urls.size

    override fun start(subscribeFilter: String, will: () -> MqttCodec.Will, listener: TransportListener) {
        links.forEach { it.stop(emptyList()) }
        links = urls.mapIndexed { i, url -> MqttLink(i, url, http, timer, listener) }
        links.forEach { it.start(subscribeFilter, will) }
    }

    override fun publish(topic: String, payload: ByteArray, retain: Boolean, linkId: Int?) {
        for (l in links) if (linkId == null || l.id == linkId) l.publish(topic, payload, retain)
    }

    override fun stop(finalMessages: List<Pair<String, ByteArray>>) {
        links.forEach { it.stop(finalMessages) }
        links = emptyList()
    }
}

/** A single MQTT 3.1.1 connection over a WebSocket with automatic reconnect. */
class MqttLink(
    val id: Int,
    private val url: String,
    private val http: OkHttpClient,
    private val timer: ScheduledExecutorService,
    private val listener: TransportListener,
) {
    private val lock = Any()
    private var running = false
    private var generation = 0
    private var ws: WebSocket? = null
    private var decoder = MqttCodec.Decoder()
    private var up = false
    private var backoffMs = INITIAL_BACKOFF_MS
    @Volatile private var lastRx = 0L
    private var nextPacketId = 1
    private var filter = ""
    private var willProvider: () -> MqttCodec.Will = { MqttCodec.Will("", ByteArray(0)) }
    private var pingTask: ScheduledFuture<*>? = null
    private var watchdog: ScheduledFuture<*>? = null
    private var reconnectTask: ScheduledFuture<*>? = null

    fun start(subscribeFilter: String, will: () -> MqttCodec.Will) {
        synchronized(lock) {
            if (running) return
            running = true
            filter = subscribeFilter
            willProvider = will
            backoffMs = INITIAL_BACKOFF_MS
            connectLocked()
        }
    }

    fun publish(topic: String, payload: ByteArray, retain: Boolean): Boolean = synchronized(lock) {
        val socket = ws
        if (!up || socket == null) return false
        val pid = nextPacketId
        nextPacketId = if (nextPacketId >= 65535) 1 else nextPacketId + 1
        socket.send(MqttCodec.publish(topic, payload, 1, retain, pid).toByteString())
    }

    fun stop(finalMessages: List<Pair<String, ByteArray>>) {
        synchronized(lock) {
            running = false
            generation++
            cancelTimersLocked()
            reconnectTask?.cancel(false)
            val socket = ws
            if (socket != null) {
                if (up) {
                    for ((topic, payload) in finalMessages) {
                        socket.send(MqttCodec.publish(topic, payload, 0, true).toByteString())
                    }
                    socket.send(MqttCodec.disconnect().toByteString())
                    socket.close(1000, "bye")
                } else {
                    socket.cancel()
                }
            }
            ws = null
            up = false
        }
    }

    private fun connectLocked() {
        val gen = ++generation
        decoder = MqttCodec.Decoder()
        up = false
        val request = Request.Builder().url(url).header("Sec-WebSocket-Protocol", "mqtt").build()
        ws = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val will = synchronized(lock) {
                    if (gen != generation) return
                    lastRx = System.currentTimeMillis()
                    willProvider
                }()
                webSocket.send(MqttCodec.connect(randomClientId(), KEEPALIVE_S, will).toByteString())
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handleBytes(gen, webSocket, bytes.toByteArray())

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                onDrop(gen)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = onDrop(gen)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = onDrop(gen)
        })
        // Watchdog: CONNACK/SUBACK must arrive in time, afterwards traffic must keep flowing.
        watchdog = timer.scheduleWithFixedDelay({
            val socket = synchronized(lock) { if (gen == generation) ws else null }
            if (socket != null) {
                val silentFor = System.currentTimeMillis() - lastRx
                val limit = if (up) DEAD_AFTER_MS else HANDSHAKE_TIMEOUT_MS
                if (silentFor > limit) {
                    socket.cancel()
                    onDrop(gen)
                }
            }
        }, 5, 5, TimeUnit.SECONDS)
        lastRx = System.currentTimeMillis()
    }

    private fun handleBytes(gen: Int, socket: WebSocket, bytes: ByteArray) {
        val packets = synchronized(lock) {
            if (gen != generation) return
            lastRx = System.currentTimeMillis()
            try {
                decoder.feed(bytes)
            } catch (e: Exception) {
                socket.cancel()
                null
            }
        } ?: return onDrop(gen)

        for (p in packets) {
            when (p) {
                is MqttCodec.Packet.ConnAck -> {
                    if (p.returnCode != 0) {
                        socket.cancel()
                        onDrop(gen)
                        return
                    }
                    socket.send(MqttCodec.subscribe(1, filter, 1).toByteString())
                }
                is MqttCodec.Packet.SubAck -> {
                    synchronized(lock) {
                        if (gen != generation) return
                        up = true
                        backoffMs = INITIAL_BACKOFF_MS
                        pingTask?.cancel(false)
                        pingTask = timer.scheduleWithFixedDelay({
                            synchronized(lock) { if (gen == generation && up) ws?.send(MqttCodec.pingreq().toByteString()) }
                        }, PING_EVERY_S, PING_EVERY_S, TimeUnit.SECONDS)
                    }
                    listener.onLinkUp(id)
                }
                is MqttCodec.Packet.Publish -> {
                    if (p.qos == 1) socket.send(MqttCodec.puback(p.packetId).toByteString())
                    listener.onMessage(id, p.topic, p.payload)
                }
                else -> Unit
            }
        }
    }

    private fun onDrop(gen: Int) {
        val wasUp: Boolean
        synchronized(lock) {
            if (gen != generation) return
            generation++
            wasUp = up
            up = false
            ws = null
            cancelTimersLocked()
            if (running) {
                val delay = backoffMs
                backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
                reconnectTask = timer.schedule({
                    synchronized(lock) { if (running && ws == null) connectLocked() }
                }, delay, TimeUnit.MILLISECONDS)
            }
        }
        if (wasUp) listener.onLinkDown(id)
    }

    private fun cancelTimersLocked() {
        pingTask?.cancel(false)
        pingTask = null
        watchdog?.cancel(false)
        watchdog = null
    }

    companion object {
        const val KEEPALIVE_S = 30
        const val PING_EVERY_S = 20L
        const val DEAD_AFTER_MS = 50_000L
        const val HANDSHAKE_TIMEOUT_MS = 15_000L
        const val INITIAL_BACKOFF_MS = 1_000L
        const val MAX_BACKOFF_MS = 30_000L
        private val random = SecureRandom()

        fun randomClientId(): String = "cw-" + ByteArray(8).also { random.nextBytes(it) }.toHex()
    }
}
