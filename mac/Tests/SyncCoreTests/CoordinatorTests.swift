import Foundation
import XCTest
@testable import SyncCore

/// Same scenarios as android/core CoordinatorTest, on a virtual clock.
final class CoordinatorTests: XCTestCase {
    final class Device {
        let player: FakePlayer
        let store: MemStore
        var transports: [FakeTransport] = []
        var c: Coordinator!
        var ui: UiState { c.state }

        init(_ scheduler: ManualScheduler, _ broker: FakeBroker, _ name: String, _ platform: String, store: MemStore = MemStore()) {
            self.store = store
            player = FakePlayer(scheduler)
            c = Coordinator(store: store, player: player, titleFetcher: FakeTitles(),
                            transportFactory: { [unowned self] _ in
                                let t = FakeTransport(broker)
                                self.transports.append(t)
                                return t
                            },
                            scheduler: scheduler, platform: platform, defaultDeviceName: name)
            player.coordinator = c
        }
    }

    var scheduler: ManualScheduler!
    var broker: FakeBroker!

    override func setUp() {
        scheduler = ManualScheduler()
        broker = FakeBroker()
    }

    private func settle() {
        scheduler.runCurrent()
        scheduler.advance(ms: Int64((Timing.retainedWait + Timing.republishDebounce) * 1000) + 100)
    }

    private func play(_ d: Device, _ seconds: Int) {
        for _ in 0..<seconds {
            scheduler.advance(ms: 1000)
            d.player.advance(1)
            scheduler.runCurrent()
        }
    }

    private func pair() -> (Device, Device) {
        let mac = Device(scheduler, broker, "MacBook", "mac")
        let phone = Device(scheduler, broker, "Pixel", "android")
        let code = mac.c.createPairing()
        XCTAssertTrue(phone.c.joinPairing(PairingCode.format(code).lowercased()))
        mac.c.start()
        phone.c.start()
        mac.c.onPlayerReady()
        phone.c.onPlayerReady()
        settle()
        return (mac, phone)
    }

    /// The device's persisted state document.
    private func doc(_ d: Device) -> StateDoc? {
        d.store.get("state").flatMap { ProtocolJSON.decode(StateDoc.self, Data($0.utf8)) }
    }

    private func startVideo(_ d: Device, _ link: String) {
        d.c.submitLink(link)
        scheduler.runCurrent()
        XCTAssertNotNil(d.ui.pendingStart)
        d.c.confirmStart()
        scheduler.runCurrent()
    }

    func testPairedDevicesSeeEachOther() {
        let (mac, phone) = pair()
        XCTAssertEqual(mac.ui.linksUp, 1)
        XCTAssertEqual(mac.ui.peers.filter { $0.online }.map { $0.name }, ["Pixel"])
        XCTAssertEqual(phone.ui.peers.filter { $0.online }.map { $0.name }, ["MacBook"])
        phone.transports.last!.crash()
        scheduler.runCurrent()
        XCTAssertFalse(mac.ui.peers[0].online)
    }

    func testVideoSessionSyncsAndLocksBothDevices() {
        let (mac, phone) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk?t=20")
        XCTAssertTrue(mac.player.log.contains("load abcdefghijk 20"))
        XCTAssertEqual(mac.ui.session?.title, "Video abcdefghijk")
        play(mac, 30)
        XCTAssertEqual(phone.ui.session?.id, mac.ui.session?.id)
        XCTAssertTrue(phone.ui.remoteOwns)
        XCTAssertEqual(phone.ui.playback?.playing, true)
        XCTAssertTrue(phone.player.log.contains { $0.hasPrefix("cue abcdefghijk") })
        phone.c.submitLink("https://youtu.be/ABCDEFGHIJK")
        scheduler.runCurrent()
        XCTAssertNil(phone.ui.pendingStart)
        XCTAssertTrue(phone.ui.notice?.text.contains("🔒") ?? false)
    }

    func testHandoffToPhoneAndBack() {
        let (mac, phone) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 40)
        phone.c.continueHere()
        scheduler.runCurrent()
        let load = phone.player.log.last { $0.hasPrefix("load") }!
        XCTAssertLessThanOrEqual(abs(Int(load.split(separator: " ").last!)! - 40), 1, load)
        XCTAssertTrue(phone.ui.localPlaying)
        XCTAssertFalse(mac.ui.localPlaying)
        XCTAssertEqual(mac.player.log.last, "pause")
        XCTAssertTrue(mac.ui.remoteOwns)

        play(phone, 25)
        mac.player.play()
        scheduler.runCurrent()
        let seek = mac.player.log.last { $0.hasPrefix("seek") }!
        XCTAssertLessThanOrEqual(abs(Int(seek.split(separator: " ").last!)! - 65), 1, seek)
        XCTAssertTrue(mac.ui.localPlaying)
        XCTAssertFalse(phone.ui.localPlaying)
        XCTAssertEqual(phone.ui.playback?.device, mac.c.deviceId)
    }

    func testBackgroundPublishesPausedPosition() {
        let (mac, phone) = pair()
        startVideo(phone, "https://youtu.be/abcdefghijk")
        play(phone, 12)
        phone.c.onBackground()
        scheduler.runCurrent()
        XCTAssertEqual(mac.ui.playback?.playing, false)
        XCTAssertEqual(mac.ui.playback?.position, 12)
        XCTAssertEqual(mac.ui.peers.first?.online, false)
    }

    func testPlaylistNavigationAndCompletion() {
        let (mac, phone) = pair()
        let ids = ["aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc"]
        mac.player.playlists = ["PLtestlist123": ids]
        mac.c.submitLink("https://www.youtube.com/watch?v=bbbbbbbbbbb&list=PLtestlist123&index=2")
        scheduler.runCurrent()
        XCTAssertEqual(mac.ui.pendingStart?.startIndex, 1)
        XCTAssertEqual(mac.ui.pendingStart?.title, "Liste PLtestlist123")
        mac.c.confirmStart()
        scheduler.runCurrent()
        XCTAssertEqual(phone.ui.session?.items, ids)
        XCTAssertEqual(phone.ui.currentIndex, 1)
        mac.player.end()
        scheduler.runCurrent()
        XCTAssertEqual(phone.ui.currentIndex, 2)
        XCTAssertEqual(phone.ui.session?.watched, [1])
        mac.player.end()
        scheduler.runCurrent()
        XCTAssertNil(mac.ui.session)
        XCTAssertNil(phone.ui.session)
        XCTAssertEqual(phone.ui.history.first?.status, SessionStatus.completed)
        XCTAssertEqual(phone.ui.history.first?.watchedCount, 2)
        phone.c.submitLink("https://youtu.be/ddddddddddd")
        scheduler.runCurrent()
        XCTAssertNotNil(phone.ui.pendingStart)
    }

    func testForeignVideoIsReplaced() {
        let (mac, _) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 10)
        mac.player.userOpensForeign("zzzzzzzzzzz")
        scheduler.runCurrent()
        XCTAssertEqual(mac.player.log.last, "load abcdefghijk 10")
        XCTAssertEqual(mac.player.videoId, "abcdefghijk")
    }

    func testForceEndNeedsConfirmationWord() {
        let (mac, phone) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        XCTAssertFalse(mac.c.forceEnd("tamam"))
        XCTAssertNotNil(mac.ui.session)
        XCTAssertTrue(phone.c.forceEnd("BİTİR"))
        scheduler.runCurrent()
        XCTAssertNil(mac.ui.session)
        XCTAssertEqual(mac.ui.history.first?.status, SessionStatus.ended)
    }

    func testLateDeviceReceivesEncryptedRetainedState() {
        let mac = Device(scheduler, broker, "MacBook", "mac")
        let code = mac.c.createPairing()
        mac.c.start()
        mac.c.onPlayerReady()
        settle()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 15)
        let phone = Device(scheduler, broker, "Pixel", "android")
        XCTAssertTrue(phone.c.joinPairing(code))
        phone.c.start()
        phone.c.onPlayerReady()
        settle()
        XCTAssertEqual(phone.ui.session?.id, mac.ui.session?.id)
        for payload in broker.retained.values {
            XCTAssertFalse(String(decoding: payload, as: UTF8.self).contains("abcdefghijk"))
        }
    }

    func testOlderRetainedDocumentIsRepaired() {
        let (mac, phone) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 3)
        let crypto = ChannelCrypto(code: mac.ui.pairingCode!)
        let stale = StateDoc(rev: 1, origin: "old-device")
        broker.publish("\(crypto.topicBase)/state", crypto.seal(ProtocolJSON.encode(stale)), retain: true)
        settle()
        let retained = crypto.open(broker.retained["\(crypto.topicBase)/state"]!)!
        let doc = ProtocolJSON.decode(StateDoc.self, retained)!
        XCTAssertGreaterThan(doc.rev, 1)
        XCTAssertNotNil(doc.session)
        XCTAssertNotNil(phone.ui.session)
    }

    func testWorksWithoutPairing() {
        let solo = Device(scheduler, broker, "Solo", "mac")
        solo.c.start()
        solo.c.onPlayerReady()
        startVideo(solo, "abcdefghijk")
        XCTAssertTrue(solo.ui.localPlaying)
        XCTAssertEqual(solo.ui.linksTotal, 0)
        solo.player.end()
        scheduler.runCurrent()
        XCTAssertNil(solo.ui.session)
    }

    func testTakeoverWinsAgainstConcurrentHeartbeat() {
        let (mac, phone) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        settle()
        play(mac, 5)
        XCTAssertTrue(phone.ui.remoteOwns)

        // The phone takes over while the Mac's next heartbeat is already on the wire.
        broker.hold = true
        phone.c.continueHere()
        scheduler.runCurrent()
        XCTAssertTrue(phone.ui.localPlaying)
        play(mac, 11) // crosses the heartbeat interval: the Mac commits concurrently
        broker.flush()
        settle()

        XCTAssertTrue(phone.ui.localPlaying, "phone keeps playing")
        XCTAssertFalse(mac.ui.localPlaying, "mac yields")
        XCTAssertTrue(mac.ui.remoteOwns)
        XCTAssertFalse(phone.ui.remoteOwns)
        XCTAssertEqual(doc(mac), doc(phone), "both converge on one document")
    }

    func testEndedSessionIsNotRevivedByConcurrentTakeover() {
        let (mac, phone) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        settle()
        play(mac, 3)

        broker.hold = true
        XCTAssertTrue(mac.c.forceEnd("bitir"))
        scheduler.runCurrent()
        phone.c.continueHere() // concurrent: the phone has not seen the end yet
        scheduler.runCurrent()
        broker.flush()
        settle()

        XCTAssertNil(mac.ui.session)
        XCTAssertNil(phone.ui.session, "the end must win on the phone too")
        XCTAssertFalse(phone.ui.localPlaying)
        XCTAssertEqual(doc(mac), doc(phone), "both converge on one document")
        XCTAssertEqual(phone.ui.history.count, 1)
    }

    /// Random plays, pauses and takeovers with messages held "on the wire" must always converge.
    func testRandomConcurrencyConverges() {
        for seed in 1...40 {
            setUp()
            var rng = SplitMix64(seed: UInt64(seed))
            let (mac, phone) = pair()
            startVideo(mac, "https://youtu.be/abcdefghijk")
            settle()
            for _ in 0..<60 {
                switch rng.next() % 6 {
                case 0, 1:
                    scheduler.advance(ms: 1000 + Int64(rng.next() % 4000))
                    mac.player.advance(1)
                    phone.player.advance(1)
                    scheduler.runCurrent()
                case 2: phone.c.togglePlay(); scheduler.runCurrent()
                case 3: mac.c.togglePlay(); scheduler.runCurrent()
                case 4: broker.hold = true
                default: broker.flush(); scheduler.runCurrent()
                }
            }
            broker.flush()
            settle()
            XCTAssertEqual(doc(mac), doc(phone), "seed \(seed): same document")
            XCTAssertFalse(mac.ui.localPlaying && phone.ui.localPlaying, "seed \(seed): only one device plays")
            if let pb = mac.ui.playback, pb.playing {
                let owner = pb.device == mac.c.deviceId ? mac : phone
                XCTAssertTrue(owner.ui.localPlaying, "seed \(seed): the owner named in the document plays")
            }
        }
    }

    func testNewDeviceGetsStateWithoutRetainedMessages() {
        broker.keepsRetained = false
        let mac = Device(scheduler, broker, "MacBook", "mac")
        let code = mac.c.createPairing()
        mac.c.start()
        mac.c.onPlayerReady()
        settle()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 5)

        // A freshly installed phone has no state of its own to publish.
        let phone = Device(scheduler, broker, "Pixel", "android")
        XCTAssertTrue(phone.c.joinPairing(code))
        phone.c.start()
        phone.c.onPlayerReady()
        settle()
        XCTAssertEqual(phone.ui.session?.id, mac.ui.session?.id)
        XCTAssertNotNil(phone.ui.session)
        XCTAssertTrue(phone.ui.remoteOwns)
    }

    func testDefaultRateIsUsedWheneverPlaybackStartsHere() {
        let (mac, phone) = pair()
        mac.c.setDefaultRate(1.5)
        XCTAssertEqual(mac.ui.defaultRate, 1.5)
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 3)
        XCTAssertEqual(mac.player.playbackRate, 1.5)
        XCTAssertEqual(mac.ui.playback?.rate, 1.5)
        XCTAssertEqual(phone.ui.playback?.rate, 1.5)
        XCTAssertEqual(mac.ui.playback?.manualRate, false)

        // Each device starts at its own default speed.
        XCTAssertEqual(phone.ui.defaultRate, 1)
        phone.c.continueHere()
        play(phone, 2)
        XCTAssertEqual(phone.player.playbackRate, 1)
        XCTAssertEqual(mac.ui.playback?.rate, 1)
        XCTAssertEqual(mac.ui.playback?.device, phone.c.deviceId)

        // Changing the default while playing applies right away.
        phone.c.setDefaultRate(1.25)
        scheduler.runCurrent()
        XCTAssertEqual(phone.player.playbackRate, 1.25)
        XCTAssertEqual(mac.ui.playback?.rate, 1.25)

        mac.c.continueHere()
        play(mac, 2)
        XCTAssertEqual(mac.player.playbackRate, 1.5)
        XCTAssertEqual(phone.ui.playback?.rate, 1.5)

        // Stored per device; unsupported values snap to the closest YouTube speed.
        XCTAssertEqual(Device(scheduler, FakeBroker(), "MacBook", "mac", store: mac.store).ui.defaultRate, 1.5)
        mac.c.setDefaultRate(0.8)
        XCTAssertEqual(mac.ui.defaultRate, 0.75)
        XCTAssertEqual(PlaybackRates.label(0.75), "0,75x")
        XCTAssertEqual(PlaybackRates.label(1.5), "1,5x")
        XCTAssertEqual(PlaybackRates.label(2), "2x")
    }

    func testDefaultRateAppliesToASessionStartedBefore() {
        let (mac, _) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 5)
        mac.player.pause()
        scheduler.runCurrent()
        XCTAssertEqual(mac.ui.playback?.rate, 1)

        // The default is set afterwards: the waiting video picks it up...
        mac.c.setDefaultRate(1.75)
        scheduler.runCurrent()
        XCTAssertEqual(mac.player.playbackRate, 1.75)

        // ...and so does the app opened again later.
        mac.c.onBackground()
        scheduler.runCurrent()
        let again = Device(scheduler, broker, "MacBook", "mac", store: mac.store)
        again.c.start()
        again.c.onPlayerReady()
        settle()
        XCTAssertTrue(again.player.log.contains { $0.hasPrefix("cue abcdefghijk") })
        XCTAssertEqual(again.player.playbackRate, 1.75)
        again.player.play()
        play(again, 2)
        XCTAssertEqual(again.player.playbackRate, 1.75)
        XCTAssertEqual(again.ui.playback?.rate, 1.75)
        XCTAssertEqual(again.ui.playback?.manualRate, false)
    }

    func testSpeedPickedInThePlayerTravelsWithTheSession() {
        let (mac, phone) = pair()
        mac.c.setDefaultRate(1.5)
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 3)

        // Picked in YouTube's own menu.
        mac.player.playbackRate = 2
        play(mac, 2)
        XCTAssertEqual(mac.ui.playback?.rate, 2)
        XCTAssertEqual(mac.ui.playback?.manualRate, true)
        XCTAssertEqual(phone.ui.playback?.manualRate, true)

        // It wins over the other device's default and over default changes.
        phone.c.continueHere()
        play(phone, 2)
        XCTAssertEqual(phone.player.playbackRate, 2)
        phone.c.setDefaultRate(1.25)
        scheduler.runCurrent()
        XCTAssertEqual(phone.player.playbackRate, 2)

        // A new session starts at the default again.
        XCTAssertTrue(phone.c.forceEnd("bitir"))
        scheduler.runCurrent()
        startVideo(phone, "https://youtu.be/ABCDEFGHIJK")
        play(phone, 2)
        XCTAssertEqual(phone.player.playbackRate, 1.25)
        XCTAssertEqual(mac.ui.playback?.rate, 1.25)
        XCTAssertEqual(mac.ui.playback?.manualRate, false)
    }

    func testPlaylistItemsStartAtTheDefaultOrPickedRate() {
        let (mac, _) = pair()
        mac.c.setDefaultRate(1.25)
        mac.player.playlists = ["PLtestlist123": ["aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc"]]
        mac.c.submitLink("https://www.youtube.com/playlist?list=PLtestlist123")
        scheduler.runCurrent()
        mac.c.confirmStart()
        scheduler.runCurrent()
        play(mac, 2)
        mac.player.playbackRate = 1 // a fresh video would start at 1x without the bridge
        mac.player.end()
        scheduler.runCurrent()
        XCTAssertEqual(mac.ui.currentIndex, 1)
        XCTAssertEqual(mac.player.playbackRate, 1.25)
        XCTAssertEqual(mac.ui.playback?.rate, 1.25)

        mac.player.playbackRate = 1.75 // picked in the player
        play(mac, 2)
        mac.player.end()
        scheduler.runCurrent()
        XCTAssertEqual(mac.ui.currentIndex, 2)
        XCTAssertEqual(mac.player.playbackRate, 1.75)
        XCTAssertEqual(mac.ui.playback?.rate, 1.75)
    }

    func testFramesReachTheOtherDevice() {
        broker.keepsRetained = false
        let (mac, phone) = pair()
        var frames: [FrameDoc] = []
        phone.c.onFrame = { frames.append($0) }
        mac.c.onFrame = { _ in XCTFail("own frame delivered back") }
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 5)

        let jpeg = Data([0xFF, 0xD8, 1, 2, 3])
        XCTAssertFalse(mac.c.publishFrame(jpeg: jpeg, videoId: "zzzzzzzzzzz", position: 5), "not the current item")
        XCTAssertTrue(mac.c.publishFrame(jpeg: jpeg, videoId: "abcdefghijk", position: 5))
        scheduler.runCurrent()
        XCTAssertEqual(frames.count, 1)
        XCTAssertEqual(frames.first?.sessionId, mac.ui.session?.id)
        XCTAssertEqual(frames.first?.videoId, "abcdefghijk")
        XCTAssertEqual(frames.first?.position, 5)
        XCTAssertEqual(frames.first?.deviceName, "MacBook")
        XCTAssertEqual(frames.first?.jpegData, jpeg)

        // A device that comes back online gets the frame again, even from a broker without retained messages.
        phone.c.onBackground()
        scheduler.runCurrent()
        scheduler.advance(ms: 1000)
        phone.c.onForeground()
        settle()
        XCTAssertEqual(frames.count, 2)
    }

    func testResumeWaitsForTheLatestState() {
        let (mac, phone) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 5)
        phone.c.onBackground()
        scheduler.runCurrent()
        play(mac, 55)
        mac.c.togglePlay() // pause at 60 s
        scheduler.runCurrent()
        XCTAssertEqual(mac.ui.playback?.playing, false)

        // Widget tap: the app comes to the foreground and asks to continue right away.
        phone.player.log.removeAll()
        phone.c.requestResume()
        XCTAssertFalse(phone.player.log.contains { $0.hasPrefix("load") }, "must wait for the shared state")
        phone.c.onForeground()
        scheduler.runCurrent()
        XCTAssertEqual(phone.player.log.first { $0.hasPrefix("load") }, "load abcdefghijk 60")
        XCTAssertEqual(phone.ui.playback?.device, phone.c.deviceId)
        XCTAssertEqual(phone.ui.playback?.playing, true)
        XCTAssertEqual(mac.ui.playback?.device, phone.c.deviceId)
    }

    func testResumeFallsBackToLocalStateWhenOffline() {
        let (mac, phone) = pair()
        startVideo(mac, "https://youtu.be/abcdefghijk")
        play(mac, 20)
        mac.c.togglePlay()
        scheduler.runCurrent()
        phone.c.onBackground()
        scheduler.runCurrent()

        broker.retained.removeAll()
        broker.hold = true // nothing gets through
        phone.player.log.removeAll()
        phone.c.requestResume()
        phone.c.onForeground()
        scheduler.runCurrent()
        XCTAssertFalse(phone.player.log.contains { $0.hasPrefix("load") })
        scheduler.advance(ms: Int64(Timing.resumeWait * 1000) + 10)
        XCTAssertEqual(phone.player.log.first { $0.hasPrefix("load") }, "load abcdefghijk 20")
    }

    func testResumeWithoutSessionShowsNotice() {
        let (_, phone) = pair()
        phone.c.requestResume()
        scheduler.advance(ms: Int64(Timing.resumeWait * 1000) + 10)
        XCTAssertEqual(phone.ui.notice?.text, "Devam edilecek aktif oturum yok.")
        XCTAssertFalse(phone.player.log.contains { $0.hasPrefix("load") })
    }
}

/// Small deterministic generator for reproducible random tests.
struct SplitMix64 {
    private var state: UInt64
    init(seed: UInt64) { state = seed }
    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
}
