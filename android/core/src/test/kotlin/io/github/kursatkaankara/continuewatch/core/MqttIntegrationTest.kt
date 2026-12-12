package io.github.kursatkaankara.continuewatch.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Runs against real brokers listed in CW_MQTT_TEST_URLS (comma separated),
 * e.g. a local mosquitto with a websockets listener, or the public defaults.
 * Skipped when the variable is not set.
 */
class MqttIntegrationTest {
    private val urls = System.getenv("CW_MQTT_TEST_URLS")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    /** Public brokers: a missing retained delivery is reported, not failed. */
    private val retainedBestEffort = System.getenv("CW_MQTT_RETAINED_BEST_EFFORT") == "1"
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).build()

    private fun rnd(): String = ByteArray(6).also { SecureRandom().nextBytes(it) }.toHex()

    private class Recorder : TransportListener {
        val up = CountDownLatch(1)
        val messages = LinkedBlockingQueue<Pair<String, ByteArray>>()
        override fun onLinkUp(linkId: Int) = up.countDown()
        override fun onLinkDown(linkId: Int) = println("link $linkId down")
        override fun onMessage(linkId: Int, topic: String, payload: ByteArray) {
            messages += topic to payload
        }

        fun next(topic: String): ByteArray = nextOrNull(topic) ?: fail("no message on $topic")

        fun nextOrNull(topic: String): ByteArray? {
            val deadline = System.currentTimeMillis() + 15_000
            while (System.currentTimeMillis() < deadline) {
                val m = messages.poll(500, TimeUnit.MILLISECONDS) ?: continue
                if (m.first == topic) return m.second
            }
            return null
        }
    }

    @Test
    fun retainedMessagesAndLargePayloads() {
        if (urls.isEmpty()) {
            println("skipped: CW_MQTT_TEST_URLS not set")
            return
        }
        for (url in urls) {
            println("broker: $url")
            val base = "cwtest/${rnd()}"
            val ra = Recorder()
            val a = MqttTransport(listOf(url), http)
            a.start("$base/#", { MqttCodec.Will("$base/will", "gone".toByteArray()) }, ra)
            assertTrue(ra.up.await(25, TimeUnit.SECONDS), "connect to $url")
            a.publish("$base/state", "hello".toByteArray(), retain = true)
            assertEquals("hello", String(ra.next("$base/state")))

            val rb = Recorder()
            val b = MqttTransport(listOf(url), http)
            b.start("$base/#", { MqttCodec.Will("$base/willb", "gone".toByteArray()) }, rb)
            assertTrue(rb.up.await(25, TimeUnit.SECONDS))
            val retained = rb.nextOrNull("$base/state")
            if (retained == null && retainedBestEffort) {
                // Some public brokers drop retained deliveries; the app re-publishes live instead.
                println("WARN: $url did not deliver the retained message to a late subscriber")
            } else {
                assertEquals("hello", retained?.let { String(it) }, "retained delivered to a late subscriber")
            }

            val big = ByteArray(8_000) { (it % 251).toByte() }
            a.publish("$base/big", big, retain = false)
            assertTrue(big.contentEquals(rb.next("$base/big")))

            a.stop(listOf("$base/bye" to "x".toByteArray()))
            assertEquals("x", String(rb.next("$base/bye")))

            b.publish("$base/state", ByteArray(0), retain = true) // clean up
            b.publish("$base/bye", ByteArray(0), retain = true)
            Thread.sleep(300)
            b.stop(emptyList())
        }
    }

    @Test
    fun twoCoordinatorsOverRealBrokers() {
        if (urls.isEmpty()) {
            println("skipped: CW_MQTT_TEST_URLS not set")
            return
        }
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        fun device(name: String, platform: String): Pair<Coordinator, FakePlayer> {
            val player = FakePlayer(scope)
            val c = Coordinator(scope, MemStore(), player, FakeTitles(), { MqttTransport(it, http) }, platform, name)
            player.coordinator = c
            return c to player
        }
        fun <T> onLoop(block: () -> T): T = runBlocking(dispatcher) { block() }
        fun waitFor(what: String, cond: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < deadline) {
                if (onLoop(cond)) return
                Thread.sleep(200)
            }
            fail("timeout waiting for: $what")
        }

        val (mac, macPlayer) = device("MacBook", "mac")
        val (phone, _) = device("Pixel", "android")
        try {
            onLoop {
                mac.setBrokers(urls)
                phone.setBrokers(urls)
                val code = mac.createPairing()
                phone.joinPairing(code)
                mac.start()
                phone.start()
                mac.onPlayerReady()
                phone.onPlayerReady()
            }
            waitFor("all links up") { mac.state.value.linksUp == urls.size && phone.state.value.linksUp == urls.size }
            waitFor("presence") { mac.state.value.peers.any { it.online } && phone.state.value.peers.any { it.online } }

            onLoop { mac.submitLink("https://www.youtube.com/watch?v=abcdefghijk&t=30") }
            waitFor("pending start") { mac.state.value.pendingStart != null }
            onLoop { mac.confirmStart() }
            waitFor("session on phone") { phone.state.value.session != null }
            assertEquals(mac.state.value.session!!.id, phone.state.value.session!!.id)
            assertTrue(phone.state.value.remoteOwns)

            onLoop { phone.continueHere() }
            waitFor("handoff to phone") { mac.state.value.remoteOwns && !mac.state.value.localPlaying }
            assertTrue(macPlayer.log.contains("pause"))

            onLoop { assertTrue(phone.forceEnd("bitir")) }
            waitFor("session ended on mac") { mac.state.value.session == null }
            assertNotNull(mac.state.value.history.firstOrNull())
        } finally {
            onLoop {
                mac.onBackground()
                phone.onBackground()
            }
            Thread.sleep(500)
            scope.cancel()
            executor.shutdown()
        }
    }
}
