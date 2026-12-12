import Foundation

/// Minimal MQTT 3.1.1 packet codec (only what the sync protocol needs).
public enum MqttCodec {
    public struct Will {
        public var topic: String
        public var payload: Data
        public var qos: UInt8 = 1
        public var retain: Bool = true

        public init(topic: String, payload: Data, qos: UInt8 = 1, retain: Bool = true) {
            self.topic = topic
            self.payload = payload
            self.qos = qos
            self.retain = retain
        }
    }

    public enum Packet: Equatable {
        case connAck(sessionPresent: Bool, returnCode: Int)
        case publish(topic: String, payload: Data, qos: Int, retain: Bool, packetId: Int)
        case pubAck(packetId: Int)
        case subAck(packetId: Int, codes: [Int])
        case pingResp
        case other(type: Int)
    }

    public static func connect(clientId: String, keepAlive: Int, will: Will?, cleanSession: Bool = true) -> Data {
        var body = Data()
        body.appendString("MQTT")
        body.append(4)
        var flags: UInt8 = cleanSession ? 0x02 : 0
        if let w = will {
            flags |= 0x04 | ((w.qos & 3) << 3) | (w.retain ? 0x20 : 0)
        }
        body.append(flags)
        body.appendU16(keepAlive)
        body.appendString(clientId)
        if let w = will {
            body.appendString(w.topic)
            body.appendBinary(w.payload)
        }
        return packet(0x10, body)
    }

    public static func publish(topic: String, payload: Data, qos: Int, retain: Bool, packetId: Int = 0) -> Data {
        var body = Data()
        body.appendString(topic)
        if qos > 0 { body.appendU16(packetId) }
        body.append(payload)
        let header = UInt8(0x30 | ((qos & 3) << 1) | (retain ? 1 : 0))
        return packet(header, body)
    }

    public static func subscribe(packetId: Int, filter: String, qos: Int) -> Data {
        var body = Data()
        body.appendU16(packetId)
        body.appendString(filter)
        body.append(UInt8(qos))
        return packet(0x82, body)
    }

    public static func pubAck(_ packetId: Int) -> Data { Data([0x40, 2, UInt8((packetId >> 8) & 0xff), UInt8(packetId & 0xff)]) }
    public static func pingReq() -> Data { Data([0xC0, 0]) }
    public static func disconnect() -> Data { Data([0xE0, 0]) }

    public static func encodeRemainingLength(_ length: Int) -> Data {
        var out = Data()
        var x = length
        repeat {
            var b = UInt8(x % 128)
            x /= 128
            if x > 0 { b |= 0x80 }
            out.append(b)
        } while x > 0
        return out
    }

    private static func packet(_ header: UInt8, _ body: Data) -> Data {
        var out = Data([header])
        out.append(encodeRemainingLength(body.count))
        out.append(body)
        return out
    }

    /// Stream decoder: WebSocket frames may carry partial or multiple packets.
    public struct Decoder {
        private var buf = [UInt8]()

        public init() {}

        public enum DecodeError: Error { case malformed }

        public mutating func feed(_ data: Data) throws -> [Packet] {
            buf.append(contentsOf: data)
            var out: [Packet] = []
            while buf.count >= 2 {
                var multiplier = 1
                var length = 0
                var i = 1
                var complete = false
                while i < buf.count && i <= 4 {
                    let b = Int(buf[i])
                    length += (b & 0x7f) * multiplier
                    multiplier *= 128
                    i += 1
                    if b & 0x80 == 0 { complete = true; break }
                }
                if !complete {
                    if i > 4 { throw DecodeError.malformed }
                    break
                }
                let total = i + length
                if buf.count < total { break }
                let header = Int(buf[0])
                let body = Array(buf[i..<total])
                buf.removeFirst(total)
                out.append(Decoder.decode(header, body))
            }
            return out
        }

        private static func u16(_ b: [UInt8], _ at: Int) -> Int {
            guard at + 1 < b.count else { return 0 }
            return (Int(b[at]) << 8) | Int(b[at + 1])
        }

        private static func decode(_ header: Int, _ body: [UInt8]) -> Packet {
            let type = header >> 4
            switch type {
            case 2:
                let sp = body.count > 0 && body[0] & 1 == 1
                let rc = body.count > 1 ? Int(body[1]) : 0
                return .connAck(sessionPresent: sp, returnCode: rc)
            case 3:
                let qos = (header >> 1) & 3
                let retain = header & 1 == 1
                let tLen = u16(body, 0)
                guard 2 + tLen <= body.count else { return .other(type: type) }
                let topic = String(decoding: body[2..<(2 + tLen)], as: UTF8.self)
                var p = 2 + tLen
                var pid = 0
                if qos > 0 { pid = u16(body, p); p += 2 }
                let payload = p <= body.count ? Data(body[p...]) : Data()
                return .publish(topic: topic, payload: payload, qos: qos, retain: retain, packetId: pid)
            case 4:
                return .pubAck(packetId: u16(body, 0))
            case 9:
                return .subAck(packetId: u16(body, 0), codes: body.count > 2 ? body[2...].map { Int($0) } : [])
            case 13:
                return .pingResp
            default:
                return .other(type: type)
            }
        }
    }
}

extension Data {
    mutating func appendU16(_ v: Int) {
        append(UInt8((v >> 8) & 0xff))
        append(UInt8(v & 0xff))
    }

    mutating func appendBinary(_ d: Data) {
        appendU16(d.count)
        append(d)
    }

    mutating func appendString(_ s: String) {
        appendBinary(Data(s.utf8))
    }
}
