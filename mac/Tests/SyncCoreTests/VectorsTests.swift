import Foundation
import XCTest
@testable import SyncCore

/// Checks the Swift implementation against protocol/test-vectors.json (shared with Kotlin).
final class VectorsTests: XCTestCase {
    private var vectors: [String: Any] = [:]
    private var crypto: [String: Any] { vectors["crypto"] as! [String: Any] }
    private func str(_ k: String) -> String { crypto[k] as! String }

    override func setUpWithError() throws {
        let root = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let data = try Data(contentsOf: root.appendingPathComponent("protocol/test-vectors.json"))
        vectors = try JSONSerialization.jsonObject(with: data) as! [String: Any]
    }

    func testKeyAndTopicDerivation() {
        let c = ChannelCrypto(code: str("code"))
        XCTAssertEqual(c.keyData.hexString, str("keyHex"))
        XCTAssertEqual(c.topicId, str("topicId"))
        XCTAssertEqual(c.topicBase, "cwsync/v1/" + str("topicId"))
    }

    func testSealWithFixedNonceMatchesVector() {
        let c = ChannelCrypto(code: str("code"))
        let sealed = c.seal(Data(str("plaintext").utf8), nonce: Data(hex: str("nonceHex"))!)
        XCTAssertEqual(sealed.base64EncodedString(), str("sealedBase64"))
    }

    func testOpenVectorAndRejectTampering() {
        let c = ChannelCrypto(code: str("code"))
        let sealed = Data(base64Encoded: str("sealedBase64"))!
        XCTAssertEqual(String(decoding: c.open(sealed)!, as: UTF8.self), str("plaintext"))
        var tampered = sealed
        tampered[tampered.count - 1] ^= 1
        XCTAssertNil(c.open(tampered))
        XCTAssertNil(ChannelCrypto(code: "ZZZZZ23456FGHJK789MN").open(sealed))
        XCTAssertNil(c.open(Data()))
    }

    func testRandomNonceRoundTrip() {
        let c = ChannelCrypto(code: PairingCode.generate())
        let a = c.seal(Data("merhaba dünya".utf8))
        let b = c.seal(Data("merhaba dünya".utf8))
        XCTAssertNotEqual(a, b)
        XCTAssertEqual(String(decoding: c.open(a)!, as: UTF8.self), "merhaba dünya")
    }

    func testPairingCodeRules() {
        let code = str("code")
        for input in crypto["codeInputs"] as! [String] { XCTAssertEqual(PairingCode.normalize(input), code, input) }
        for input in crypto["invalidCodes"] as! [String] { XCTAssertNil(PairingCode.normalize(input), input) }
        XCTAssertEqual(PairingCode.format(code), str("formatted"))
        XCTAssertEqual(PairingCode.fromScan(PairingCode.pairingURI(code)), code)
        XCTAssertEqual(PairingCode.fromScan(PairingCode.format(code).lowercased()), code)
        for _ in 0..<50 { XCTAssertNotNil(PairingCode.normalize(PairingCode.generate())) }
    }

    func testEndConfirmation() {
        XCTAssertTrue(Coordinator.isEndConfirmation("BİTİR"))
        XCTAssertTrue(Coordinator.isEndConfirmation(" bitir "))
        XCTAssertTrue(Coordinator.isEndConfirmation("BITIR"))
        XCTAssertTrue(Coordinator.isEndConfirmation("bıtır"))
        XCTAssertFalse(Coordinator.isEndConfirmation("bit"))
    }

    func testYouTubeLinks() {
        for case let o as [String: Any] in vectors["urls"] as! [Any] {
            let input = o["in"] as! String
            let parsed = YouTubeLinks.parse(input)
            let expectVideo = o["video"] as? String
            let expectList = o["playlist"] as? String
            if expectVideo == nil && expectList == nil {
                XCTAssertNil(parsed, "expected no match for '\(input)'")
                continue
            }
            guard let p = parsed else {
                XCTFail("expected a match for '\(input)'")
                continue
            }
            XCTAssertEqual(p.videoId, expectVideo, "video for '\(input)'")
            XCTAssertEqual(p.playlistId, expectList, "playlist for '\(input)'")
            XCTAssertEqual(p.startSeconds, o["start"] as? Int, "start for '\(input)'")
            XCTAssertEqual(p.index, o["index"] as? Int, "index for '\(input)'")
        }
    }

    func testStateDocumentIsCompatible() throws {
        let text = vectors["stateDoc"] as! String
        let doc = try XCTUnwrap(ProtocolJSON.decode(StateDoc.self, Data(text.utf8)))
        XCTAssertEqual(doc.rev, 42)
        XCTAssertEqual(doc.origin, "mac-1234")
        let s = try XCTUnwrap(doc.session)
        XCTAssertEqual(s.kind, SessionKind.playlist)
        XCTAssertEqual(s.items, ["dQw4w9WgXcQ", "abcdefghijk", "ABCDEFGHIJK"])
        XCTAssertEqual(s.watched, [0])
        XCTAssertTrue(s.isActive)
        let p = try XCTUnwrap(doc.playback)
        XCTAssertEqual(p.index, 1)
        XCTAssertEqual(p.position, 123.5)
        XCTAssertEqual(p.duration, 600)
        XCTAssertEqual(p.rate, 1.25)
        XCTAssertTrue(p.playing)
        XCTAssertEqual(p.deviceName, "MacBook")
        XCTAssertEqual(ProtocolJSON.decode(StateDoc.self, ProtocolJSON.encode(doc)), doc)
        let minimal = try XCTUnwrap(ProtocolJSON.decode(StateDoc.self, Data(#"{"rev":3,"origin":"x"}"#.utf8)))
        XCTAssertNil(minimal.session)
        XCTAssertEqual(minimal.rev, 3)
    }

    func testEstimates() {
        let p = PlaybackDoc(position: 100, duration: 130, playing: true, rate: 2, at: 1_000)
        XCTAssertEqual(estimatePosition(p, now: 6_000), 110)
        XCTAssertEqual(estimatePosition(p, now: 60_000), 130)
        XCTAssertEqual(estimatePosition(p, now: 0), 100)
        var paused = p
        paused.playing = false
        XCTAssertEqual(estimatePosition(paused, now: 60_000), 100)
        XCTAssertTrue(isStale(p, now: 1_000 + Timing.staleMs + 1))
        XCTAssertEqual(formatTime(3723), "1:02:03")
        XCTAssertEqual(formatTime(5.4), "0:05")
    }
}

final class MqttCodecTests: XCTestCase {
    func testRemainingLengthBoundaries() {
        let cases: [Int: String] = [0: "00", 127: "7f", 128: "8001", 16383: "ff7f", 16384: "808001",
                                    2_097_151: "ffff7f", 2_097_152: "80808001", 268_435_455: "ffffff7f"]
        for (n, hex) in cases { XCTAssertEqual(MqttCodec.encodeRemainingLength(n).hexString, hex, "n=\(n)") }
    }

    func testConnectPacketLayout() {
        let p = [UInt8](MqttCodec.connect(clientId: "cid", keepAlive: 30, will: MqttCodec.Will(topic: "t/w", payload: Data([9]))))
        XCTAssertEqual(p[0], 0x10)
        XCTAssertEqual(Data(p[2..<9]).hexString, "00044d51545404")
        XCTAssertEqual(p[9], 0x2e)
        XCTAssertEqual(Data(p[10..<12]).hexString, "001e")
    }

    func testSmallPackets() {
        XCTAssertEqual(MqttCodec.pingReq().hexString, "c000")
        XCTAssertEqual(MqttCodec.disconnect().hexString, "e000")
        XCTAssertEqual(MqttCodec.pubAck(258).hexString, "40020102")
        XCTAssertEqual(MqttCodec.subscribe(packetId: 1, filter: "a", qos: 1).hexString, "8206000100016101")
    }

    func testDecoderHandlesFragmentsAndBatches() throws {
        var all = MqttCodec.publish(topic: "x", payload: Data("one".utf8), qos: 0, retain: false)
        all.append(Data([0x90, 3, 0, 1, 1]))
        all.append(Data([0xD0, 0]))
        all.append(Data([0x20, 2, 0, 0]))
        all.append(MqttCodec.publish(topic: "a/b/ç", payload: Data(repeating: 7, count: 300), qos: 1, retain: true, packetId: 513))
        var dec = MqttCodec.Decoder()
        var out: [MqttCodec.Packet] = []
        for b in all { out += try dec.feed(Data([b])) }
        XCTAssertEqual(out.count, 5)
        XCTAssertEqual(out[1], .subAck(packetId: 1, codes: [1]))
        XCTAssertEqual(out[2], .pingResp)
        XCTAssertEqual(out[3], .connAck(sessionPresent: false, returnCode: 0))
        guard case let .publish(topic, payload, qos, retain, pid) = out[4] else { return XCTFail("publish expected") }
        XCTAssertEqual(topic, "a/b/ç")
        XCTAssertEqual(payload.count, 300)
        XCTAssertEqual(qos, 1)
        XCTAssertTrue(retain)
        XCTAssertEqual(pid, 513)
        var dec2 = MqttCodec.Decoder()
        XCTAssertEqual(try dec2.feed(all).count, 5)
    }
}
