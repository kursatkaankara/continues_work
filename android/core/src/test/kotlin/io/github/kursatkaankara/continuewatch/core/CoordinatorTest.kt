package io.github.kursatkaankara.continuewatch.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CoordinatorTest {
    private val epoch = 1_765_000_000_000L

    inner class Device(scope: TestScope, broker: FakeBroker, name: String, platform: String, val store: MemStore = MemStore()) {
        val player = FakePlayer(scope)
        val transports = ArrayList<FakeTransport>()
        val c = Coordinator(
            scope = scope,
            store = store,
            player = player,
            titleFetcher = FakeTitles(),
            transportFactory = { FakeTransport(broker).also { transports += it } },
            platform = platform,
            defaultDeviceName = name,
            now = { epoch + scope.testScheduler.currentTime },
        )
        val ui get() = c.state.value

        init {
            player.coordinator = c
        }
    }

    private fun TestScope.settle() {
        runCurrent()
        advanceTimeBy(Timing.RETAINED_WAIT_MS + Timing.REPUBLISH_DEBOUNCE_MS + 100)
        runCurrent()
    }

    /** Let [d] play for [seconds] seconds of virtual time. */
    private fun TestScope.play(d: Device, seconds: Int) {
        repeat(seconds) {
            advanceTimeBy(1_000)
            d.player.advance(1.0)
            runCurrent()
        }
    }

    private fun TestScope.pair(broker: FakeBroker = FakeBroker()): Pair<Device, Device> {
        val mac = Device(this, broker, "MacBook", "mac")
        val phone = Device(this, broker, "Pixel", "android")
        val code = mac.c.createPairing()
        assertTrue(phone.c.joinPairing(PairingCode.format(code).lowercase()))
        mac.c.start()
        phone.c.start()
        mac.c.onPlayerReady()
        phone.c.onPlayerReady()
        settle()
        return mac to phone
    }

    private fun TestScope.startVideo(d: Device, link: String) {
        d.c.submitLink(link)
        runCurrent()
        assertNotNull(d.ui.pendingStart, "pending start expected")
        d.c.confirmStart()
        runCurrent()
    }

    @Test
    fun pairedDevicesSeeEachOther() = runTest {
        val (mac, phone) = pair()
        assertEquals(1, mac.ui.linksUp)
        assertEquals(listOf("Pixel"), mac.ui.peers.filter { it.online }.map { it.name })
        assertEquals(listOf("MacBook"), phone.ui.peers.filter { it.online }.map { it.name })
        phone.transports.last().crash()
        runCurrent()
        assertFalse(mac.ui.peers.single().online, "will message marks the phone offline")
    }

    @Test
    fun videoSessionSyncsAndLocksBothDevices() = runTest {
        val (mac, phone) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk?t=20")
        assertTrue("load abcdefghijk 20" in mac.player.log)
        assertEquals("Video abcdefghijk", mac.ui.session!!.title)
        play(mac, 30)

        val s = phone.ui.session
        assertNotNull(s)
        assertEquals(mac.ui.session!!.id, s.id)
        assertTrue(phone.ui.remoteOwns)
        assertTrue(phone.ui.playback!!.playing)
        assertTrue(phone.player.log.any { it.startsWith("cue abcdefghijk") })
        assertFalse(phone.ui.localPlaying)

        // Focus lock on both devices.
        phone.c.submitLink("https://youtu.be/ABCDEFGHIJK")
        runCurrent()
        assertNull(phone.ui.pendingStart)
        assertTrue(phone.ui.notice!!.text.contains("🔒"))
        mac.c.submitLink("https://youtu.be/ABCDEFGHIJK")
        runCurrent()
        assertNull(mac.ui.pendingStart)
    }

    @Test
    fun handoffToPhoneAndBack() = runTest {
        val (mac, phone) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 40)

        phone.c.continueHere()
        runCurrent()
        val load = phone.player.log.last { it.startsWith("load") }
        val pos = load.substringAfterLast(' ').toInt()
        assertTrue(abs(pos - 40) <= 1, "phone continues where the mac was: $load")
        assertTrue(phone.ui.localPlaying)
        assertEquals(phone.c.deviceId, phone.ui.playback!!.device)
        assertFalse(mac.ui.localPlaying, "mac paused itself")
        assertEquals("pause", mac.player.log.last())
        assertTrue(mac.ui.remoteOwns)

        play(phone, 25)
        // Back to the mac by pressing play in the iframe: it corrects to the phone's position.
        mac.player.userPressesPlay()
        runCurrent()
        val seek = mac.player.log.last { it.startsWith("seek") }
        assertTrue(abs(seek.substringAfter(' ').toInt() - 65) <= 1, "mac jumps to the phone position: $seek")
        assertTrue(mac.ui.localPlaying)
        assertFalse(phone.ui.localPlaying)
        assertEquals(mac.c.deviceId, phone.ui.playback!!.device)
    }

    @Test
    fun seekAndPausePropagate() = runTest {
        val (mac, phone) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 5)
        mac.player.userSeeks(300.0)
        runCurrent()
        assertEquals(300.0, phone.ui.playback!!.position)
        mac.player.pause()
        runCurrent()
        assertFalse(phone.ui.playback!!.playing)
        assertTrue(phone.player.log.last().startsWith("cue abcdefghijk 300") || phone.player.log.last().startsWith("seek 300"))
    }

    @Test
    fun backgroundPublishesPausedPosition() = runTest {
        val (mac, phone) = pair()
        startVideo(phone, "https://youtu.be/abcdefghijk")
        play(phone, 12)
        phone.c.onBackground()
        runCurrent()
        val pb = mac.ui.playback!!
        assertFalse(pb.playing)
        assertEquals(12.0, pb.position)
        assertFalse(mac.ui.peers.single().online)
        phone.c.onForeground()
        settle()
        assertTrue(mac.ui.peers.single().online)
    }

    @Test
    fun playlistNavigationAndCompletion() = runTest {
        val (mac, phone) = pair()
        val ids = listOf("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc")
        mac.player.playlists = mapOf("PLtestlist123" to ids)
        mac.c.submitLink("https://www.youtube.com/watch?v=bbbbbbbbbbb&list=PLtestlist123&index=2")
        runCurrent()
        val pending = mac.ui.pendingStart!!
        assertEquals(1, pending.startIndex)
        assertEquals("Liste PLtestlist123", pending.title)
        mac.c.confirmStart()
        runCurrent()
        assertEquals(ids, phone.ui.session!!.items)
        assertEquals(1, phone.ui.currentIndex)

        mac.c.previous()
        runCurrent()
        assertEquals(0, phone.ui.currentIndex)
        mac.c.next()
        runCurrent()
        mac.player.end()
        runCurrent()
        assertEquals(2, phone.ui.currentIndex)
        assertEquals(listOf(1), phone.ui.session!!.watched)
        assertTrue("load ccccccccccc 0" in mac.player.log)

        mac.c.next() // already at the last item: no-op
        runCurrent()
        assertEquals(2, mac.ui.currentIndex)

        mac.player.end()
        runCurrent()
        assertNull(mac.ui.session)
        assertNull(phone.ui.session)
        assertEquals(SessionStatus.COMPLETED, mac.ui.history.single().status)
        assertEquals(2, phone.ui.history.single().watchedCount)
        assertEquals("Liste PLtestlist123", phone.ui.history.single().title)

        // The lock is released.
        phone.c.submitLink("https://youtu.be/ddddddddddd")
        runCurrent()
        assertNotNull(phone.ui.pendingStart)
    }

    @Test
    fun foreignVideoIsReplaced() = runTest {
        val (mac, _) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 10)
        mac.player.userOpensForeign("zzzzzzzzzzz")
        runCurrent()
        assertEquals("load abcdefghijk 10", mac.player.log.last())
        assertEquals("abcdefghijk", mac.player.videoId)
        assertTrue(mac.ui.notice!!.text.contains("başka video"))
    }

    @Test
    fun nothingPlaysOutsideASession() = runTest {
        val (mac, _) = pair()
        mac.player.userOpensForeign("zzzzzzzzzzz")
        runCurrent()
        assertEquals("stop", mac.player.log.last())
    }

    @Test
    fun unplayableVideoCanBeSkipped() = runTest {
        val (mac, phone) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        mac.c.onPlayerError(150, "abcdefghijk")
        runCurrent()
        assertNotNull(mac.ui.playerError)
        mac.c.skipCurrent()
        runCurrent()
        assertNull(mac.ui.session)
        assertNull(phone.ui.session)
        assertEquals(SessionStatus.COMPLETED, phone.ui.history.single().status)
    }

    @Test
    fun forceEndNeedsConfirmationWord() = runTest {
        val (mac, phone) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        assertFalse(mac.c.forceEnd("tamam"))
        assertNotNull(mac.ui.session)
        assertTrue(phone.c.forceEnd("BİTİR"))
        runCurrent()
        assertNull(mac.ui.session)
        assertEquals(SessionStatus.ENDED, mac.ui.history.single().status)
    }

    @Test
    fun lateDeviceReceivesRetainedState() = runTest {
        val broker = FakeBroker()
        val mac = Device(this, broker, "MacBook", "mac")
        val code = mac.c.createPairing()
        mac.c.start()
        mac.c.onPlayerReady()
        settle()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 15)

        val phone = Device(this, broker, "Pixel", "android")
        phone.player.coordinator = phone.c
        assertTrue(phone.c.joinPairing(code))
        phone.c.start()
        phone.c.onPlayerReady()
        settle()
        assertEquals(mac.ui.session!!.id, phone.ui.session!!.id)
        assertTrue(phone.player.log.any { it.startsWith("cue abcdefghijk") })
        // Retained payloads are encrypted.
        for (payload in broker.retained.values) {
            assertFalse(String(payload, Charsets.ISO_8859_1).contains("abcdefghijk"))
        }
    }

    @Test
    fun olderRetainedDocumentIsRepaired() = runTest {
        val broker = FakeBroker()
        val (mac, phone) = pair(broker)
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 3)
        val good = mac.store.get("state")!!
        // A stale device publishes an old document (e.g. after being offline).
        val stale = StateDoc(rev = 1, origin = "old-device")
        val crypto = ChannelCrypto(mac.ui.pairingCode!!)
        broker.publish("${crypto.topicBase}/state", crypto.seal(ProtocolJson.encodeToString(StateDoc.serializer(), stale).toByteArray()), true)
        settle()
        val retained = crypto.open(broker.retained["${crypto.topicBase}/state"]!!)!!.toString(Charsets.UTF_8)
        val doc = ProtocolJson.decodeFromString(StateDoc.serializer(), retained)
        assertTrue(doc.rev > 1, "retained state was repaired")
        assertNotNull(doc.session)
        assertNotNull(phone.ui.session)
        assertTrue(good.isNotEmpty())
    }

    @Test
    fun restartAfterCrashWhilePlaying() = runTest {
        val broker = FakeBroker()
        val (mac, phone) = pair(broker)
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 20)
        mac.transports.last().crash()
        runCurrent()
        // Restart the mac app with the same persisted data.
        val mac2 = Device(this, broker, "MacBook", "mac", store = mac.store)
        mac2.c.start()
        mac2.c.onPlayerReady()
        settle()
        assertFalse(mac2.ui.localPlaying)
        assertFalse(mac2.ui.playback!!.playing)
        assertFalse(phone.ui.playback!!.playing, "phone learns the mac is no longer playing")
        assertTrue(mac2.player.log.any { it.startsWith("cue abcdefghijk") })
    }

    @Test
    fun worksWithoutPairing() = runTest {
        val solo = Device(this, FakeBroker(), "Solo", "mac")
        solo.c.start()
        solo.c.onPlayerReady()
        runCurrent()
        startVideo(solo, "abcdefghijk")
        assertTrue(solo.ui.localPlaying)
        assertEquals(0, solo.ui.linksTotal)
        solo.player.end()
        runCurrent()
        assertNull(solo.ui.session)
    }

    @Test
    fun invalidLinkShowsNotice() = runTest {
        val solo = Device(this, FakeBroker(), "Solo", "mac")
        solo.c.start()
        solo.c.submitLink("https://example.com/x")
        runCurrent()
        assertNull(solo.ui.pendingStart)
        assertNotNull(solo.ui.notice)
        solo.c.submitLink("https://www.youtube.com/playlist?list=PLmissing12345")
        runCurrent()
        assertNull(solo.ui.pendingStart)
        assertNull(solo.ui.busy)
        assertTrue(solo.ui.notice!!.text.contains("okunamadı"))
    }

    @Test
    fun takeoverWinsAgainstConcurrentHeartbeat() = runTest {
        val broker = FakeBroker()
        val (mac, phone) = pair(broker)
        startVideo(mac, "https://youtu.be/abcdefghijk")
        settle()
        play(mac, 5)
        assertTrue(phone.ui.remoteOwns)

        // The phone takes over while the Mac's next heartbeat is already on the wire.
        broker.hold = true
        phone.c.continueHere()
        runCurrent()
        assertTrue(phone.ui.localPlaying)
        play(mac, 11) // crosses the heartbeat interval: the Mac commits concurrently
        broker.flush()
        settle()

        assertTrue(phone.ui.localPlaying, "phone keeps playing")
        assertFalse(mac.ui.localPlaying, "mac yields")
        assertTrue(mac.ui.remoteOwns)
        assertFalse(phone.ui.remoteOwns)
        assertEquals(mac.store.get("state"), phone.store.get("state"), "both converge on one document")
    }

    @Test
    fun endedSessionIsNotRevivedByConcurrentTakeover() = runTest {
        val broker = FakeBroker()
        val (mac, phone) = pair(broker)
        startVideo(mac, "https://youtu.be/abcdefghijk")
        settle()
        play(mac, 3)

        broker.hold = true
        assertTrue(mac.c.forceEnd("bitir"))
        runCurrent()
        phone.c.continueHere() // concurrent: the phone has not seen the end yet
        runCurrent()
        broker.flush()
        settle()

        assertNull(mac.ui.session)
        assertNull(phone.ui.session, "the end must win on the phone too")
        assertFalse(phone.ui.localPlaying)
        assertEquals(mac.store.get("state"), phone.store.get("state"), "both converge on one document")
        assertEquals(1, phone.ui.history.size)
    }

    @Test
    fun concurrentProgressIsMerged() = runTest {
        val broker = FakeBroker()
        val (mac, phone) = pair(broker)
        mac.player.duration = 100.0
        startVideo(mac, "https://youtu.be/abcdefghijk")
        settle()
        play(mac, 92) // past 90 %: watched
        settle()
        assertEquals(listOf(0), phone.ui.session!!.watched)

        // A stale copy without the watched mark arrives later (slow broker); it must not undo it.
        broker.hold = true
        phone.c.continueHere()
        runCurrent()
        broker.flush()
        settle()
        assertEquals(listOf(0), mac.ui.session!!.watched)
        assertEquals(listOf(0), phone.ui.session!!.watched)
    }

    /** Random plays, pauses and takeovers with messages held "on the wire" must always converge. */
    @Test
    fun randomConcurrencyConverges() = runTest {
        for (seed in 1..40) {
            val rnd = java.util.Random(seed.toLong())
            val broker = FakeBroker()
            val (mac, phone) = pair(broker)
            startVideo(mac, "https://youtu.be/abcdefghijk")
            settle()
            repeat(60) {
                when (rnd.nextInt(6)) {
                    0, 1 -> {
                        advanceTimeBy(1_000 + rnd.nextInt(4_000).toLong())
                        mac.player.advance(1.0)
                        phone.player.advance(1.0)
                        runCurrent()
                    }
                    2 -> { phone.c.togglePlay(); runCurrent() }
                    3 -> { mac.c.togglePlay(); runCurrent() }
                    4 -> broker.hold = true
                    else -> { broker.flush(); runCurrent() }
                }
            }
            broker.flush()
            settle()
            val msg = "seed $seed"
            assertEquals(mac.store.get("state"), phone.store.get("state"), "$msg: same document")
            assertFalse(mac.ui.localPlaying && phone.ui.localPlaying, "$msg: only one device plays")
            val pb = mac.ui.playback
            if (pb != null && pb.playing) {
                val owner = if (pb.device == mac.c.deviceId) mac else phone
                assertTrue(owner.ui.localPlaying, "$msg: the owner named in the document plays")
            }
        }
    }

    @Test
    fun newDeviceGetsStateWithoutRetainedMessages() = runTest {
        val broker = FakeBroker().apply { keepsRetained = false }
        val mac = Device(this, broker, "MacBook", "mac")
        val code = mac.c.createPairing()
        mac.c.start()
        mac.c.onPlayerReady()
        settle()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 5)

        // A freshly installed phone has no state of its own to publish.
        val phone = Device(this, broker, "Pixel", "android")
        assertTrue(phone.c.joinPairing(code))
        phone.c.start()
        phone.c.onPlayerReady()
        settle()
        assertEquals(mac.ui.session!!.id, phone.ui.session?.id)
        assertTrue(phone.ui.remoteOwns)
    }
}
