import Foundation
import XCTest
@testable import SyncCore

/// Runs against real brokers listed in CW_MQTT_TEST_URLS (comma separated).
final class IntegrationTests: XCTestCase {
    private var urls: [String] {
        (ProcessInfo.processInfo.environment["CW_MQTT_TEST_URLS"] ?? "")
            .split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
    }

    /// Public brokers: a missing retained delivery is reported, not failed.
    private var retainedBestEffort: Bool {
        ProcessInfo.processInfo.environment["CW_MQTT_RETAINED_BEST_EFFORT"] == "1"
    }

    final class Recorder: TransportListener {
        let up = XCTestExpectation(description: "link up")
        private let lock = NSLock()
        private var messages: [(String, Data)] = []

        func onLinkUp(_ linkId: Int) { up.fulfill() }
        func onLinkDown(_ linkId: Int) {}
        func onMessage(_ linkId: Int, topic: String, payload: Data) {
            lock.lock()
            messages.append((topic, payload))
            lock.unlock()
        }

        func next(_ topic: String, timeout: TimeInterval = 15) -> Data? {
            let deadline = Date().addingTimeInterval(timeout)
            while Date() < deadline {
                lock.lock()
                if let i = messages.firstIndex(where: { $0.0 == topic }) {
                    let m = messages.remove(at: i)
                    lock.unlock()
                    return m.1
                }
                lock.unlock()
                Thread.sleep(forTimeInterval: 0.1)
            }
            return nil
        }
    }

    func testRetainedMessagesAndLargePayloads() throws {
        if urls.isEmpty { throw XCTSkip("CW_MQTT_TEST_URLS not set") }
        for url in urls {
            let base = "cwtest/swift-\(UUID().uuidString.prefix(8))"
            let ra = Recorder()
            let a = MqttTransport(urls: [url])
            a.start(subscribeFilter: "\(base)/#", will: { MqttCodec.Will(topic: "\(base)/will", payload: Data("gone".utf8)) }, listener: ra)
            XCTAssertEqual(XCTWaiter.wait(for: [ra.up], timeout: 25), .completed, "connect \(url)")
            a.publish(topic: "\(base)/state", payload: Data("hello".utf8), retain: true, linkId: nil)
            XCTAssertEqual(ra.next("\(base)/state").map { String(decoding: $0, as: UTF8.self) }, "hello")

            let rb = Recorder()
            let b = MqttTransport(urls: [url])
            b.start(subscribeFilter: "\(base)/#", will: { MqttCodec.Will(topic: "\(base)/willb", payload: Data("gone".utf8)) }, listener: rb)
            XCTAssertEqual(XCTWaiter.wait(for: [rb.up], timeout: 25), .completed)
            let retained = rb.next("\(base)/state").map { String(decoding: $0, as: UTF8.self) }
            if retained == nil && retainedBestEffort {
                // Some public brokers drop retained deliveries; the app re-publishes live instead.
                print("WARN: \(url) did not deliver the retained message to a late subscriber")
            } else {
                XCTAssertEqual(retained, "hello", "retained for late subscriber")
            }

            let big = Data((0..<8000).map { UInt8($0 % 251) })
            a.publish(topic: "\(base)/big", payload: big, retain: false, linkId: nil)
            XCTAssertEqual(rb.next("\(base)/big"), big)

            a.stop(finalMessages: [("\(base)/bye", Data("x".utf8))])
            XCTAssertEqual(rb.next("\(base)/bye").map { String(decoding: $0, as: UTF8.self) }, "x")
            b.publish(topic: "\(base)/state", payload: Data(), retain: true, linkId: nil)
            b.publish(topic: "\(base)/bye", payload: Data(), retain: true, linkId: nil)
            Thread.sleep(forTimeInterval: 0.5)
            b.stop(finalMessages: [])
        }
    }
}
