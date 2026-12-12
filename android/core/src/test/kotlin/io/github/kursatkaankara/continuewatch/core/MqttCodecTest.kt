package io.github.kursatkaankara.continuewatch.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MqttCodecTest {
    @Test
    fun remainingLengthBoundaries() {
        val cases = mapOf(
            0 to "00", 127 to "7f", 128 to "8001", 16383 to "ff7f", 16384 to "808001",
            2097151 to "ffff7f", 2097152 to "80808001", 268435455 to "ffffff7f",
        )
        for ((n, hex) in cases) assertEquals(hex, MqttCodec.encodeRemainingLength(n).toHex(), "n=$n")
    }

    @Test
    fun connectPacketLayout() {
        val will = MqttCodec.Will("t/w", byteArrayOf(9), qos = 1, retain = true)
        val p = MqttCodec.connect("cid", 30, will)
        assertEquals(0x10, p[0].toInt() and 0xff)
        // protocol name "MQTT", level 4, flags: clean(0x02) | will(0x04) | qos1(0x08) | retain(0x20)
        assertEquals("00044d51545404", p.copyOfRange(2, 9).toHex())
        assertEquals(0x2e, p[9].toInt() and 0xff)
        assertEquals("001e", p.copyOfRange(10, 12).toHex())
    }

    @Test
    fun publishRoundTripThroughDecoder() {
        val payload = ByteArray(300) { it.toByte() }
        val bytes = MqttCodec.publish("a/b/ç", payload, qos = 1, retain = true, packetId = 513)
        val packets = MqttCodec.Decoder().feed(bytes)
        val p = assertIs<MqttCodec.Packet.Publish>(packets.single())
        assertEquals("a/b/ç", p.topic)
        assertEquals(1, p.qos)
        assertTrue(p.retain)
        assertEquals(513, p.packetId)
        assertContentEquals(payload, p.payload)
    }

    @Test
    fun decoderHandlesFragmentsAndBatches() {
        val a = MqttCodec.publish("x", "one".toByteArray(), 0, false)
        val b = byteArrayOf(0x90.toByte(), 3, 0, 1, 1) // SUBACK
        val c = byteArrayOf(0xD0.toByte(), 0) // PINGRESP
        val d = byteArrayOf(0x20, 2, 0, 0) // CONNACK
        val all = a + b + c + d + MqttCodec.publish("y", ByteArray(200) { 7 }, 1, true, 9)
        // byte by byte
        val dec = MqttCodec.Decoder()
        val out = ArrayList<MqttCodec.Packet>()
        for (byte in all) out += dec.feed(byteArrayOf(byte))
        assertEquals(5, out.size)
        assertIs<MqttCodec.Packet.Publish>(out[0])
        assertEquals(MqttCodec.Packet.SubAck(1, listOf(1)), out[1])
        assertEquals(MqttCodec.Packet.PingResp, out[2])
        assertEquals(MqttCodec.Packet.ConnAck(false, 0), out[3])
        assertEquals(200, (out[4] as MqttCodec.Packet.Publish).payload.size)
        // all at once
        assertEquals(5, MqttCodec.Decoder().feed(all).size)
    }

    @Test
    fun smallControlPackets() {
        assertEquals("c000", MqttCodec.pingreq().toHex())
        assertEquals("e000", MqttCodec.disconnect().toHex())
        assertEquals("40020102", MqttCodec.puback(258).toHex())
        assertEquals("8206000100016101", MqttCodec.subscribe(1, "a", 1).toHex())
    }
}
