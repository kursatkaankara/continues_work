package io.github.kursatkaankara.continuewatch.core

import java.io.ByteArrayOutputStream

/** Minimal MQTT 3.1.1 packet codec (only what the sync protocol needs). */
object MqttCodec {
    const val CONNECT = 1
    const val CONNACK = 2
    const val PUBLISH = 3
    const val PUBACK = 4
    const val SUBSCRIBE = 8
    const val SUBACK = 9
    const val PINGREQ = 12
    const val PINGRESP = 13
    const val DISCONNECT = 14

    data class Will(val topic: String, val payload: ByteArray, val qos: Int = 1, val retain: Boolean = true)

    sealed class Packet {
        data class ConnAck(val sessionPresent: Boolean, val returnCode: Int) : Packet()
        class Publish(val topic: String, val payload: ByteArray, val qos: Int, val retain: Boolean, val packetId: Int) : Packet()
        data class PubAck(val packetId: Int) : Packet()
        data class SubAck(val packetId: Int, val codes: List<Int>) : Packet()
        object PingResp : Packet()
        data class Other(val type: Int) : Packet()
    }

    fun connect(clientId: String, keepAliveSeconds: Int, will: Will?, cleanSession: Boolean = true): ByteArray {
        val body = ByteArrayOutputStream()
        body.writeString("MQTT")
        body.write(4) // protocol level 3.1.1
        var flags = if (cleanSession) 0x02 else 0
        if (will != null) {
            flags = flags or 0x04 or ((will.qos and 3) shl 3) or (if (will.retain) 0x20 else 0)
        }
        body.write(flags)
        body.writeU16(keepAliveSeconds)
        body.writeString(clientId)
        if (will != null) {
            body.writeString(will.topic)
            body.writeBinary(will.payload)
        }
        return packet(CONNECT shl 4, body.toByteArray())
    }

    fun publish(topic: String, payload: ByteArray, qos: Int, retain: Boolean, packetId: Int = 0): ByteArray {
        val body = ByteArrayOutputStream()
        body.writeString(topic)
        if (qos > 0) body.writeU16(packetId)
        body.write(payload)
        val header = (PUBLISH shl 4) or ((qos and 3) shl 1) or (if (retain) 1 else 0)
        return packet(header, body.toByteArray())
    }

    fun subscribe(packetId: Int, filter: String, qos: Int): ByteArray {
        val body = ByteArrayOutputStream()
        body.writeU16(packetId)
        body.writeString(filter)
        body.write(qos)
        return packet((SUBSCRIBE shl 4) or 0x02, body.toByteArray())
    }

    fun puback(packetId: Int): ByteArray = packet(PUBACK shl 4, byteArrayOf((packetId shr 8).toByte(), packetId.toByte()))

    fun pingreq(): ByteArray = byteArrayOf(0xC0.toByte(), 0)

    fun disconnect(): ByteArray = byteArrayOf(0xE0.toByte(), 0)

    fun encodeRemainingLength(length: Int): ByteArray {
        require(length in 0..268_435_455)
        val out = ByteArrayOutputStream()
        var x = length
        do {
            var b = x % 128
            x /= 128
            if (x > 0) b = b or 0x80
            out.write(b)
        } while (x > 0)
        return out.toByteArray()
    }

    private fun packet(header: Int, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(header)
        out.write(encodeRemainingLength(body.size))
        out.write(body)
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeU16(v: Int) {
        write((v shr 8) and 0xff)
        write(v and 0xff)
    }

    private fun ByteArrayOutputStream.writeString(s: String) = writeBinary(s.toByteArray(Charsets.UTF_8))

    private fun ByteArrayOutputStream.writeBinary(b: ByteArray) {
        writeU16(b.size)
        write(b)
    }

    /** Stream decoder: WebSocket frames may carry partial or multiple packets. */
    class Decoder {
        private var buf = ByteArray(0)

        fun feed(bytes: ByteArray): List<Packet> {
            buf += bytes
            val out = ArrayList<Packet>()
            while (true) {
                if (buf.size < 2) break
                var multiplier = 1
                var length = 0
                var i = 1
                var complete = false
                while (i < buf.size && i <= 4) {
                    val b = buf[i].toInt() and 0xff
                    length += (b and 0x7f) * multiplier
                    multiplier *= 128
                    i++
                    if (b and 0x80 == 0) { complete = true; break }
                }
                if (!complete) {
                    if (i > 4) throw IllegalStateException("malformed remaining length")
                    break
                }
                val total = i + length
                if (buf.size < total) break
                val header = buf[0].toInt() and 0xff
                val body = buf.copyOfRange(i, total)
                buf = buf.copyOfRange(total, buf.size)
                out += decode(header, body)
            }
            return out
        }

        private fun decode(header: Int, body: ByteArray): Packet {
            val type = header ushr 4
            return when (type) {
                CONNACK -> Packet.ConnAck(body.getOrElse(0) { 0 }.toInt() and 1 == 1, body.getOrElse(1) { 0 }.toInt() and 0xff)
                PUBLISH -> {
                    val qos = (header shr 1) and 3
                    val retain = header and 1 == 1
                    val tLen = u16(body, 0)
                    val topic = String(body, 2, tLen, Charsets.UTF_8)
                    var p = 2 + tLen
                    var pid = 0
                    if (qos > 0) { pid = u16(body, p); p += 2 }
                    Packet.Publish(topic, body.copyOfRange(p, body.size), qos, retain, pid)
                }
                PUBACK -> Packet.PubAck(u16(body, 0))
                SUBACK -> Packet.SubAck(u16(body, 0), (2 until body.size).map { body[it].toInt() and 0xff })
                PINGRESP -> Packet.PingResp
                else -> Packet.Other(type)
            }
        }

        private fun u16(b: ByteArray, at: Int): Int = ((b[at].toInt() and 0xff) shl 8) or (b[at + 1].toInt() and 0xff)
    }
}
