package io.github.kursatkaankara.continuewatch.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Checks the Kotlin implementation against protocol/test-vectors.json (shared with Swift). */
class VectorsTest {
    private val vectors: JsonObject =
        ProtocolJson.parseToJsonElement(File(System.getProperty("vectors")).readText()).jsonObject
    private val cryptoV = vectors["crypto"]!!.jsonObject
    private fun str(key: String) = cryptoV[key]!!.jsonPrimitive.content

    @Test
    fun keyAndTopicDerivation() {
        val c = ChannelCrypto(str("code"))
        assertEquals(str("keyHex"), c.key.toHex())
        assertEquals(str("topicId"), c.topicId)
        assertEquals("cwsync/v1/" + str("topicId"), c.topicBase)
    }

    @Test
    fun sealWithFixedNonceMatchesVector() {
        val c = ChannelCrypto(str("code"))
        val sealed = c.seal(str("plaintext").toByteArray(), str("nonceHex").hexToBytes())
        assertEquals(str("sealedBase64"), Base64.getEncoder().encodeToString(sealed))
    }

    @Test
    fun openVectorAndRejectTampering() {
        val c = ChannelCrypto(str("code"))
        val sealed = Base64.getDecoder().decode(str("sealedBase64"))
        assertEquals(str("plaintext"), c.open(sealed)!!.toString(Charsets.UTF_8))
        val tampered = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertNull(c.open(tampered))
        assertNull(ChannelCrypto("ZZZZZ23456FGHJK789MN").open(sealed))
        assertNull(c.open(ByteArray(0)))
    }

    @Test
    fun randomNonceRoundTrip() {
        val c = ChannelCrypto(PairingCode.generate())
        val a = c.seal("merhaba dünya".toByteArray())
        val b = c.seal("merhaba dünya".toByteArray())
        assertTrue(!a.contentEquals(b))
        assertEquals("merhaba dünya", c.open(a)!!.toString(Charsets.UTF_8))
    }

    @Test
    fun pairingCodeRules() {
        val code = str("code")
        for (input in cryptoV["codeInputs"]!!.jsonArray) assertEquals(code, PairingCode.normalize(input.jsonPrimitive.content))
        for (input in cryptoV["invalidCodes"]!!.jsonArray) assertNull(PairingCode.normalize(input.jsonPrimitive.content), input.toString())
        assertEquals(str("formatted"), PairingCode.format(code))
        assertEquals(code, PairingCode.fromScan(PairingCode.pairingUri(code)))
        assertEquals(code, PairingCode.fromScan(PairingCode.format(code).lowercase()))
        repeat(50) { assertNotNull(PairingCode.normalize(PairingCode.generate())) }
    }

    @Test
    fun turkishLocaleDoesNotBreakNormalization() {
        val saved = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"))
            assertEquals("ABCDE23456FGHJK789MN", PairingCode.normalize("abcde-23456-fghjk-789mn"))
            assertTrue(Coordinator.isEndConfirmation("BİTİR"))
            assertTrue(Coordinator.isEndConfirmation(" bitir "))
            assertTrue(Coordinator.isEndConfirmation("BITIR"))
            assertTrue(!Coordinator.isEndConfirmation("bit"))
        } finally {
            java.util.Locale.setDefault(saved)
        }
    }

    @Test
    fun youtubeLinks() {
        for (case in vectors["urls"]!!.jsonArray) {
            val o = case.jsonObject
            val input = o["in"]!!.jsonPrimitive.content
            val parsed = YouTubeLinks.parse(input)
            val expectVideo = o["video"]?.jsonPrimitive?.content
            val expectList = o["playlist"]?.jsonPrimitive?.content
            if (expectVideo == null && expectList == null) {
                assertNull(parsed, "expected no match for '$input'")
                continue
            }
            assertNotNull(parsed, "expected a match for '$input'")
            assertEquals(expectVideo, parsed.videoId, "video for '$input'")
            assertEquals(expectList, parsed.playlistId, "playlist for '$input'")
            assertEquals(o["start"]?.jsonPrimitive?.int, parsed.startSeconds, "start for '$input'")
            assertEquals(o["index"]?.jsonPrimitive?.int, parsed.index, "index for '$input'")
        }
    }

    @Test
    fun stateDocumentIsCompatible() {
        val text = vectors["stateDoc"]!!.jsonPrimitive.content
        val doc = ProtocolJson.decodeFromString(StateDoc.serializer(), text)
        assertEquals(42, doc.rev)
        assertEquals("mac-1234", doc.origin)
        val s = doc.session!!
        assertEquals(SessionKind.PLAYLIST, s.kind)
        assertEquals(listOf("dQw4w9WgXcQ", "abcdefghijk", "ABCDEFGHIJK"), s.items)
        assertEquals(listOf(0), s.watched)
        assertTrue(s.isActive)
        val p = doc.playback!!
        assertEquals(1, p.index)
        assertEquals(123.5, p.position)
        assertEquals(600.0, p.duration)
        assertEquals(1.25, p.rate)
        assertTrue(p.playing)
        assertEquals("MacBook", p.deviceName)
        val again = ProtocolJson.decodeFromString(StateDoc.serializer(), ProtocolJson.encodeToString(StateDoc.serializer(), doc))
        assertEquals(doc, again)
        val empty = ProtocolJson.decodeFromString(StateDoc.serializer(), """{"rev":3,"origin":"x"}""")
        assertNull(empty.session)
        assertContentEquals(listOf<String>(), StateDoc().session?.items ?: emptyList())
    }

    @Test
    fun estimates() {
        val p = PlaybackDoc(position = 100.0, duration = 130.0, playing = true, rate = 2.0, at = 1_000)
        assertEquals(110.0, estimatePosition(p, 6_000))
        assertEquals(130.0, estimatePosition(p, 60_000)) // capped by duration
        assertEquals(100.0, estimatePosition(p, 0)) // clock skew: never goes backwards
        assertEquals(100.0, estimatePosition(p.copy(playing = false), 60_000))
        assertTrue(isStale(p, 1_000 + Timing.STALE_MS + 1))
        assertEquals("1:02:03", formatTime(3723.0))
        assertEquals("0:05", formatTime(5.4))
    }
}
