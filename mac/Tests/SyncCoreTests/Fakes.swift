import Foundation
@testable import SyncCore

final class MemStore: KeyValueStore {
    var map: [String: String] = [:]
    func get(_ key: String) -> String? { map[key] }
    func put(_ key: String, _ value: String?) { map[key] = value }
}

final class FakeTitles: TitleFetcher {
    func videoTitle(_ videoId: String, completion: @escaping (String?) -> Void) { completion("Video \(videoId)") }
    func playlistTitle(_ listId: String, completion: @escaping (String?) -> Void) { completion("Liste \(listId)") }
}

/// Virtual clock: blocks run only when the test advances time.
final class ManualScheduler: Scheduler {
    final class Token: Cancellable {
        var cancelled = false
        func cancel() { cancelled = true }
    }

    private struct Job {
        let at: Int64
        let seq: Int
        let block: () -> Void
        let token: Token
    }

    var nowMs: Int64 = 1_765_000_000_000
    var nowMillis: Int64 { nowMs }
    private var seq = 0
    private var jobs: [Job] = []

    func post(_ block: @escaping () -> Void) { after(0, block) }

    @discardableResult
    func after(_ seconds: Double, _ block: @escaping () -> Void) -> Cancellable {
        seq += 1
        let t = Token()
        jobs.append(Job(at: nowMs + Int64(seconds * 1000), seq: seq, block: block, token: t))
        return t
    }

    func runCurrent() { advance(ms: 0) }

    func advance(ms: Int64) {
        let target = nowMs + ms
        while true {
            let due = jobs.indices.filter { jobs[$0].at <= target }
            guard let i = due.min(by: { (jobs[$0].at, jobs[$0].seq) < (jobs[$1].at, jobs[$1].seq) }) else { break }
            let job = jobs.remove(at: i)
            nowMs = max(nowMs, job.at)
            if !job.token.cancelled { job.block() }
        }
        nowMs = target
    }
}

/// In-memory MQTT broker with retained messages and last wills.
final class FakeBroker {
    var retained: [String: Data] = [:]
    var clients: [FakeTransport] = []
    /// While true, deliveries are queued (messages "on the wire"); `flush()` delivers them.
    var hold = false
    private var queued: [(FakeTransport, String, Data)] = []

    /// False simulates a broker that does not deliver retained messages.
    var keepsRetained = true

    func publish(_ topic: String, _ payload: Data, retain: Bool) {
        if retain && keepsRetained {
            if payload.isEmpty { retained.removeValue(forKey: topic) } else { retained[topic] = payload }
        }
        for c in clients where c.matches(topic) {
            if hold { queued.append((c, topic, payload)) } else { c.deliver(topic, payload) }
        }
    }

    func flush() {
        hold = false
        let q = queued
        queued.removeAll()
        for (c, t, p) in q { c.deliver(t, p) }
    }
}

final class FakeTransport: Transport {
    let broker: FakeBroker
    private weak var listener: TransportListener?
    private var filter = ""
    private var will: (() -> MqttCodec.Will)?
    private(set) var up = false
    let linkCount = 1

    init(_ broker: FakeBroker) { self.broker = broker }

    func start(subscribeFilter: String, will: @escaping () -> MqttCodec.Will, listener: TransportListener) {
        filter = subscribeFilter
        self.will = will
        self.listener = listener
        up = true
        broker.clients.append(self)
        listener.onLinkUp(0)
        for (t, p) in broker.retained where matches(t) { listener.onMessage(0, topic: t, payload: p) }
    }

    func publish(topic: String, payload: Data, retain: Bool, linkId: Int?) {
        if up { broker.publish(topic, payload, retain: retain) }
    }

    func stop(finalMessages: [(String, Data)]) {
        guard up else { return }
        for (t, p) in finalMessages { broker.publish(t, p, retain: true) }
        up = false
        broker.clients.removeAll { $0 === self }
    }

    func crash() {
        up = false
        broker.clients.removeAll { $0 === self }
        if let w = will?() { broker.publish(w.topic, w.payload, retain: w.retain) }
    }

    func matches(_ topic: String) -> Bool { filter.hasSuffix("/#") && topic.hasPrefix(String(filter.dropLast())) }

    func deliver(_ topic: String, _ payload: Data) {
        if up { listener?.onMessage(0, topic: topic, payload: payload) }
    }
}

/// Simulates the YouTube IFrame player: commands are logged, events are posted asynchronously.
final class FakePlayer: PlayerPort {
    weak var coordinator: Coordinator?
    let scheduler: ManualScheduler
    var log: [String] = []
    var videoId: String?
    var time = 0.0
    var duration = 600.0
    var state = PlayerState.unstarted
    var playbackRate = 1.0
    var playlists: [String: [String]] = [:]

    init(_ scheduler: ManualScheduler) { self.scheduler = scheduler }

    private func emit(_ s: Int) {
        state = s
        let id = videoId, t = time, d = duration, r = playbackRate
        scheduler.post { [weak self] in self?.coordinator?.onPlayerState(s, videoId: id, time: t, duration: d, rate: r) }
    }

    func cue(_ videoId: String, start: Double, rate: Double) {
        log.append("cue \(videoId) \(Int(start))")
        self.videoId = videoId
        time = start
        playbackRate = rate
        emit(PlayerState.cued)
    }

    func load(_ videoId: String, start: Double, rate: Double) {
        log.append("load \(videoId) \(Int(start))")
        self.videoId = videoId
        time = start
        playbackRate = rate
        emit(PlayerState.buffering)
        emit(PlayerState.playing)
    }

    func play() {
        log.append("play")
        emit(PlayerState.playing)
    }

    func pause() {
        log.append("pause")
        if state == PlayerState.playing || state == PlayerState.buffering { emit(PlayerState.paused) }
    }

    func seek(_ seconds: Double) {
        log.append("seek \(Int(seconds))")
        time = seconds
    }

    func stop() {
        log.append("stop")
        videoId = nil
        state = PlayerState.unstarted
    }

    func setRate(_ rate: Double) {
        log.append("rate \(rate)")
        playbackRate = rate
    }

    func resolvePlaylist(_ listId: String, requestId: Int) {
        log.append("resolve \(listId)")
        let ids = playlists[listId] ?? []
        scheduler.post { [weak self] in
            self?.coordinator?.onPlaylistResolved(requestId: requestId, ids: ids, error: ids.isEmpty ? "not found" : nil)
        }
    }

    func advance(_ seconds: Double) {
        guard state == PlayerState.playing else { return }
        time += seconds * playbackRate
        let id = videoId, t = time, d = duration, r = playbackRate
        scheduler.post { [weak self] in self?.coordinator?.onPlayerTick(PlayerState.playing, videoId: id, time: t, duration: d, rate: r) }
    }

    func end() {
        time = duration
        emit(PlayerState.ended)
    }

    func userOpensForeign(_ id: String) {
        videoId = id
        time = 0
        emit(PlayerState.playing)
    }
}
