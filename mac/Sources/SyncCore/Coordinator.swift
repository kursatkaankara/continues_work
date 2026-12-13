import Combine
import Foundation

/// YouTube IFrame API player states.
public enum PlayerState {
    public static let unstarted = -1
    public static let ended = 0
    public static let playing = 1
    public static let paused = 2
    public static let buffering = 3
    public static let cued = 5
}

public struct PendingStart: Equatable {
    public var kind: String
    public var title: String
    public var items: [String]
    public var playlistId: String?
    public var startIndex: Int
    public var startSeconds: Double
}

public struct PlayerError: Equatable {
    public var code: Int
    public var videoId: String
    public var index: Int
    public var message: String
}

public struct Notice: Equatable {
    public var id: Int
    public var text: String
}

public struct UiState: Equatable {
    public var deviceId: String
    public var deviceName: String
    public var pairingCode: String?
    public var brokers: [String]
    public var linksUp: Int
    public var linksTotal: Int
    public var peers: [PresenceDoc]
    public var session: SessionDoc?
    public var playback: PlaybackDoc?
    public var localPlaying: Bool
    public var playerReady: Bool
    public var titles: [String: String]
    public var busy: String?
    public var pendingStart: PendingStart?
    public var playerError: PlayerError?
    public var notice: Notice?
    public var history: [HistoryEntry]
    /// Speed new sessions started on this device play at.
    public var defaultRate: Double = 1

    public var paired: Bool { pairingCode != nil }
    /// True when another device owns the playback of the active session.
    public var remoteOwns: Bool {
        guard session != nil, let p = playback else { return false }
        return p.device != deviceId
    }
    public var currentIndex: Int { playback?.index ?? 0 }
    public var currentVideoId: String? {
        guard let s = session, currentIndex >= 0, currentIndex < s.items.count else { return nil }
        return s.items[currentIndex]
    }
    public func titleOf(_ videoId: String) -> String { titles[videoId] ?? videoId }
}

/// Platform independent heart of the app (Swift port of android/core Coordinator).
/// Confined to the scheduler's thread (the main thread in the app).
public final class Coordinator: ObservableObject {
    public static let defaultBrokers = [
        "wss://broker.emqx.io:8084/mqtt",
        "wss://broker.hivemq.com:8884/mqtt",
    ]
    static let historyLimit = 50
    static let titleCacheLimit = 500

    public static func isEndConfirmation(_ text: String) -> Bool {
        let lowered = text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let scalars = lowered.unicodeScalars.filter { $0 != "\u{0307}" }
        return String(String.UnicodeScalarView(scalars)).replacingOccurrences(of: "ı", with: "i") == "bitir"
    }

    private enum K {
        static let deviceId = "deviceId", deviceName = "deviceName", code = "code", brokers = "brokers"
        static let state = "state", clock = "clock", history = "history", titles = "titles"
        static let defaultRate = "defaultRate"
    }

    @Published public private(set) var state: UiState

    public let deviceId: String
    private var deviceName: String
    private var code: String?
    private var crypto: ChannelCrypto?
    private var brokers: [String]
    private var defaultRate: Double = 1
    /// Speed last given to the player; a different reported speed was picked in YouTube's menu.
    private var requestedRate: Double = 1

    private let store: KeyValueStore
    private let player: PlayerPort
    private let titleFetcher: TitleFetcher
    private let transportFactory: ([String]) -> Transport
    private let scheduler: Scheduler
    private let platform: String

    private var transport: Transport?
    private var transportEpoch = 0
    private var wantConnected = false
    private var running = false
    private var linksUp = Set<Int>()
    private var stateSeenOnLink = Set<Int>()

    private var clock: Int64 = 0
    private var local: StateDoc?
    private var peers: [String: PresenceDoc] = [:]
    private var history: [HistoryEntry] = []
    private var titles: [String: String] = [:]
    private var titleOrder: [String] = []
    private var titleRequests = Set<String>()
    private var titleQueue: [String] = []
    private var titleInFlight = 0

    private var playerReady = false
    private var localPlaying = false
    private var lastPlayerState = PlayerState.unstarted
    private var lastTime = 0.0
    private var lastDuration = 0.0
    private var loadedVideo: String?
    private var positionedRev: Int64 = -1

    private var busy: String?
    private var pendingStart: PendingStart?
    private var playerError: PlayerError?
    private var notice: Notice?
    private var noticeSeq = 0
    private var resolveReq = 0
    private var resolvingLink: YouTubeLink?
    private var republishPending = false
    private var republishFrame = false
    private var resumeRequested = false
    private var resumeTimer: Cancellable?

    /// Latest scene frame this device published; re-sent when a peer comes online.
    private var ownFrame: FrameDoc?

    /// Called (on the scheduler's thread) with scene frames other devices publish.
    public var onFrame: ((FrameDoc) -> Void)?

    public init(store: KeyValueStore, player: PlayerPort, titleFetcher: TitleFetcher,
                transportFactory: @escaping ([String]) -> Transport, scheduler: Scheduler,
                platform: String, defaultDeviceName: String) {
        self.store = store
        self.player = player
        self.titleFetcher = titleFetcher
        self.transportFactory = transportFactory
        self.scheduler = scheduler
        self.platform = platform

        if let id = store.get(K.deviceId) {
            deviceId = id
        } else {
            let id = "\(platform)-" + (0..<6).map { _ in String(format: "%02x", UInt8.random(in: 0...255)) }.joined()
            store.put(K.deviceId, id)
            deviceId = id
        }
        let storedName = store.get(K.deviceName)?.trimmingCharacters(in: .whitespaces)
        deviceName = (storedName?.isEmpty == false) ? storedName! : defaultDeviceName
        code = store.get(K.code).flatMap { PairingCode.normalize($0) }
        crypto = code.map { ChannelCrypto(code: $0) }
        let storedBrokers = store.get(K.brokers)?.split(separator: "\n").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty } ?? []
        brokers = storedBrokers.isEmpty ? Coordinator.defaultBrokers : storedBrokers
        clock = Int64(store.get(K.clock) ?? "") ?? 0
        if let r = store.get(K.defaultRate).flatMap({ Double($0) }) { defaultRate = PlaybackRates.normalize(r) }
        local = store.get(K.state).flatMap { ProtocolJSON.decode(StateDoc.self, Data($0.utf8)) }
        history = store.get(K.history).flatMap { ProtocolJSON.decode([HistoryEntry].self, Data($0.utf8)) } ?? []
        if let t = store.get(K.titles).flatMap({ ProtocolJSON.decode([String: String].self, Data($0.utf8)) }) {
            titles = t
            titleOrder = Array(t.keys)
        }
        if let r = local?.rev, r > clock { clock = r }

        state = UiState(deviceId: deviceId, deviceName: deviceName, pairingCode: nil, brokers: [], linksUp: 0, linksTotal: 0,
                        peers: [], session: nil, playback: nil, localPlaying: false, playerReady: false, titles: [:],
                        busy: nil, pendingStart: nil, playerError: nil, notice: nil, history: [])
        state = buildUi()
    }

    // MARK: - lifecycle

    public func start() {
        if let doc = local, let pb = doc.playback, pb.device == deviceId, pb.playing {
            var p = pb
            p.playing = false
            commit(doc.session, p, publish: false)
        }
        if let s = active() { requestTitles(s) }
        wantConnected = true
        connect()
        emit()
    }

    public func onForeground() {
        wantConnected = true
        connect()
        syncPlayer(force: true)
        emit()
    }

    public func onBackground() {
        cancelResume()
        pauseLocalAndPublish()
        wantConnected = false
        disconnect()
        emit()
    }

    /// Pause local playback and tell the other devices where we stopped.
    public func pauseLocalAndPublish() {
        if localPlaying, active() != nil, let pb = local?.playback, pb.device == deviceId {
            commit(local?.session, myPlayback(pb.index, lastTime, durationOr(pb), false, pb.rate))
        }
        if localPlaying { player.pause() }
        localPlaying = false
    }

    // MARK: - pairing & settings

    @discardableResult
    public func createPairing() -> String {
        let c = PairingCode.generate()
        applyCode(c)
        return c
    }

    public func joinPairing(_ input: String) -> Bool {
        guard let c = PairingCode.fromScan(input) else { return false }
        applyCode(c)
        return true
    }

    public func unpair() {
        disconnect()
        transport = nil
        code = nil
        crypto = nil
        peers.removeAll()
        store.put(K.code, nil)
        emit()
    }

    public func setDeviceName(_ name: String) {
        let n = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !n.isEmpty, n != deviceName else { return }
        deviceName = n
        store.put(K.deviceName, n)
        disconnect()
        if wantConnected { connect() }
        emit()
    }

    /// Speed that sessions started on this device begin with.
    public func setDefaultRate(_ rate: Double) {
        let r = PlaybackRates.normalize(rate)
        guard r != defaultRate else { return }
        defaultRate = r
        store.put(K.defaultRate, String(r))
        // Takes effect right away here, unless a speed was picked in the player this session.
        if let s = active(), let pb = local?.playback, !pb.manualRate {
            if localPlaying && pb.device == deviceId {
                playerSetRate(r)
                commit(s, myPlayback(pb.index, lastTime, durationOr(pb), true, r))
                positionedRev = local?.rev ?? 0
            } else if !localPlaying && loadedVideo != nil {
                playerSetRate(r) // the video waiting here starts at it
            }
        }
        emit()
    }

    public func setBrokers(_ list: [String]) {
        let cleaned = list.map { $0.trimmingCharacters(in: .whitespaces) }.filter { $0.hasPrefix("ws://") || $0.hasPrefix("wss://") }
        brokers = cleaned.isEmpty ? Coordinator.defaultBrokers : cleaned
        store.put(K.brokers, cleaned.isEmpty ? nil : cleaned.joined(separator: "\n"))
        if transport != nil { disconnect() }
        transport = nil
        if wantConnected { connect() }
        emit()
    }

    private func applyCode(_ c: String) {
        disconnect()
        transport = nil
        code = c
        crypto = ChannelCrypto(code: c)
        peers.removeAll()
        store.put(K.code, c)
        if wantConnected { connect() }
        emit()
    }

    // MARK: - transport

    private final class Listener: TransportListener {
        weak var owner: Coordinator?
        let epoch: Int
        init(_ owner: Coordinator, _ epoch: Int) {
            self.owner = owner
            self.epoch = epoch
        }

        func onLinkUp(_ linkId: Int) {
            guard let o = owner else { return }
            let epoch = self.epoch
            o.scheduler.post { [weak o] in
                guard let o = o, epoch == o.transportEpoch else { return }
                o.handleLinkUp(linkId)
            }
        }

        func onLinkDown(_ linkId: Int) {
            guard let o = owner else { return }
            let epoch = self.epoch
            o.scheduler.post { [weak o] in
                guard let o = o, epoch == o.transportEpoch else { return }
                o.linksUp.remove(linkId)
                o.emit()
            }
        }

        func onMessage(_ linkId: Int, topic: String, payload: Data) {
            guard let o = owner else { return }
            let epoch = self.epoch
            o.scheduler.post { [weak o] in
                guard let o = o, epoch == o.transportEpoch else { return }
                o.handleMessage(linkId, topic, payload)
            }
        }
    }

    private var listener: Listener?

    private func connect() {
        guard let c = crypto, !running else { return }
        running = true
        linksUp.removeAll()
        stateSeenOnLink.removeAll()
        let t = transport ?? transportFactory(brokers)
        transport = t
        transportEpoch += 1
        let l = Listener(self, transportEpoch)
        listener = l
        let topic = presenceTopic(c)
        t.start(subscribeFilter: "\(c.topicBase)/#", will: { [weak self] in
            let payload = self.map { c.seal(ProtocolJSON.encode($0.presence(false))) } ?? Data()
            return MqttCodec.Will(topic: topic, payload: payload)
        }, listener: l)
    }

    private func disconnect() {
        guard running else { return }
        running = false
        transportEpoch += 1
        var finals: [(String, Data)] = []
        if let c = crypto { finals.append((presenceTopic(c), c.seal(ProtocolJSON.encode(presence(false))))) }
        transport?.stop(finalMessages: finals)
        linksUp.removeAll()
    }

    private func handleLinkUp(_ linkId: Int) {
        guard let c = crypto, running else { return }
        linksUp.insert(linkId)
        stateSeenOnLink.remove(linkId)
        transport?.publish(topic: presenceTopic(c), payload: c.seal(ProtocolJSON.encode(presence(true))), retain: true, linkId: linkId)
        let epoch = transportEpoch
        scheduler.after(Timing.retainedWait) { [weak self] in
            guard let self = self, epoch == self.transportEpoch, self.running,
                  self.linksUp.contains(linkId), !self.stateSeenOnLink.contains(linkId), let doc = self.local else { return }
            self.publishDoc(doc, linkId: linkId)
        }
        emit()
    }

    private func handleMessage(_ linkId: Int, _ topic: String, _ payload: Data) {
        guard let c = crypto else { return }
        let prefix = c.topicBase + "/"
        guard topic.hasPrefix(prefix), let plain = c.open(payload) else { return }
        let sub = String(topic.dropFirst(prefix.count))
        if sub == "state" {
            stateSeenOnLink.insert(linkId)
            if let doc = ProtocolJSON.decode(StateDoc.self, plain) { applyIncoming(doc) }
            if resumeRequested { finishResume() }
        } else if sub.hasPrefix("frame/") {
            guard let f = ProtocolJSON.decode(FrameDoc.self, plain), f.device != deviceId, !f.jpeg.isEmpty else { return }
            onFrame?(f)
        } else if sub.hasPrefix("presence/") {
            guard let p = ProtocolJSON.decode(PresenceDoc.self, plain), p.device != deviceId else { return }
            let prev = peers[p.device]
            if let prev = prev, p.at < prev.at { return }
            peers[p.device] = p
            // A peer (re)connected: send it our state live, retained delivery is not
            // reliable on every public broker.
            if p.online, prev == nil || p.at > prev!.at, local != nil { scheduleRepublish(withFrame: true) }
            emit()
        }
    }

    private func publishDoc(_ doc: StateDoc, linkId: Int?) {
        guard let c = crypto, running else { return }
        transport?.publish(topic: "\(c.topicBase)/state", payload: c.seal(ProtocolJSON.encode(doc)), retain: true, linkId: linkId)
    }

    private func scheduleRepublish(withFrame: Bool = false) {
        if withFrame { republishFrame = true }
        if republishPending { return }
        republishPending = true
        scheduler.after(Timing.republishDebounce) { [weak self] in
            guard let self = self else { return }
            self.republishPending = false
            if let doc = self.local { self.publishDoc(doc, linkId: nil) }
            if self.republishFrame {
                self.republishFrame = false
                if let f = self.ownFrame, f.sessionId == self.active()?.id { self.publishFrameDoc(f) }
            }
        }
    }

    private func publishFrameDoc(_ f: FrameDoc) {
        guard let c = crypto, running else { return }
        transport?.publish(topic: frameTopic(c), payload: c.seal(ProtocolJSON.encode(f)), retain: true, linkId: nil)
    }

    private func presenceTopic(_ c: ChannelCrypto) -> String { "\(c.topicBase)/presence/\(deviceId)" }

    private func frameTopic(_ c: ChannelCrypto) -> String { "\(c.topicBase)/frame/\(deviceId)" }

    private func presence(_ online: Bool) -> PresenceDoc {
        PresenceDoc(device: deviceId, name: deviceName, platform: platform, online: online, at: scheduler.nowMillis)
    }

    // MARK: - state document

    func applyIncoming(_ doc: StateDoc) {
        if doc.rev > clock {
            clock = doc.rev
            store.put(K.clock, String(clock))
        }
        let cur = local
        let cmp = cur.map { compareDocs(doc, $0) } ?? 1
        if cmp > 0 {
            let merged = mergeDocs(cur, doc)
            adopt(cur, merged, recommit: merged.session != doc.session)
        } else if cmp < 0, let cur = cur {
            // An older document can still carry progress we lack (watched items, the end).
            let merged = mergeDocs(doc, cur)
            if merged.session != cur.session { adopt(cur, merged, recommit: true) } else { scheduleRepublish() }
        }
    }

    /// Makes `doc` the local state. With `recommit` the result differs from what the
    /// sender published (we contributed to it), so it goes out under a new revision
    /// to keep every device on the same document.
    private func adopt(_ prev: StateDoc?, _ doc: StateDoc, recommit: Bool) {
        local = doc
        persistState()
        onRemoteState(prev, doc)
        if recommit {
            var pb = doc.playback
            if let s = doc.session, !s.isActive { pb?.playing = false }
            commit(doc.session, pb)
        }
    }

    private func onRemoteState(_ prev: StateDoc?, _ doc: StateDoc) {
        let prevActive = prev?.session.flatMap { $0.isActive ? $0 : nil }
        guard let s = doc.session, s.isActive else {
            if prevActive != nil {
                if localPlaying { player.pause() }
                localPlaying = false
                player.stop()
                loadedVideo = nil
                playerError = nil
                notify(doc.session?.status == SessionStatus.completed ? "Oturum tamamlandı 🎉" : "Oturum sonlandırıldı.")
            }
            ensureHistory(doc)
            emit()
            return
        }

        if prevActive?.id != s.id {
            pendingStart = nil
            busy = nil
            resolveReq += 1
            playerError = nil
            if localPlaying { player.pause() }
            localPlaying = false
            requestTitles(s)
        }
        let pb = doc.playback ?? PlaybackDoc(device: doc.origin)
        let target = pb.index >= 0 && pb.index < s.items.count ? s.items[pb.index] : s.items[0]
        if pb.device != deviceId {
            let n = scheduler.nowMillis
            if localPlaying && pb.playing && !isStale(pb, now: n) {
                player.pause()
                localPlaying = false
                notify("\(pb.deviceName.isEmpty ? "Diğer cihaz" : pb.deviceName) üzerinde devam ediyor")
            }
            if !localPlaying {
                let prevPb = prev?.playback
                if loadedVideo != target || prevActive?.id != s.id {
                    cueAt(target, estimatePosition(pb, now: n))
                } else if prevPb == nil || prevPb!.playing != pb.playing || prevPb!.index != pb.index {
                    positionAt(target, estimatePosition(pb, now: n))
                }
            }
            if prev?.playback?.index != pb.index { playerError = nil }
        }
        emit()
    }

    private func commit(_ session: SessionDoc?, _ playback: PlaybackDoc?, publish: Bool = true) {
        let prevOwner = local?.playback?.device
        let takeover = playback?.device == deviceId && prevOwner != nil && prevOwner != deviceId
        clock += takeover ? Timing.takeoverRevJump : 1
        let doc = StateDoc(rev: clock, origin: deviceId, session: session, playback: playback)
        local = doc
        store.put(K.clock, String(clock))
        persistState()
        if publish { publishDoc(doc, linkId: nil) }
        ensureHistory(doc)
        emit()
    }

    private func persistState() {
        store.put(K.state, local.map { String(decoding: ProtocolJSON.encode($0), as: UTF8.self) })
    }

    private func ensureHistory(_ doc: StateDoc) {
        guard let s = doc.session, !s.isActive, !s.items.isEmpty, !history.contains(where: { $0.sessionId == s.id }) else { return }
        let title = s.title.isEmpty ? (s.items.first.flatMap { titles[$0] } ?? "YouTube") : s.title
        let entry = HistoryEntry(sessionId: s.id, title: title, kind: s.kind, count: s.items.count, watchedCount: s.watched.count,
                                 status: s.status, finishedAt: scheduler.nowMillis)
        history = Array(([entry] + history).prefix(Coordinator.historyLimit))
        store.put(K.history, String(decoding: ProtocolJSON.encode(history), as: UTF8.self))
    }

    private func active() -> SessionDoc? {
        guard let s = local?.session, s.isActive else { return nil }
        return s
    }

    private func item(_ s: SessionDoc, _ index: Int) -> String? {
        index >= 0 && index < s.items.count ? s.items[index] : nil
    }

    private func myPlayback(_ index: Int, _ position: Double, _ duration: Double, _ playing: Bool, _ rate: Double,
                            manualRate: Bool? = nil) -> PlaybackDoc {
        PlaybackDoc(index: index, position: position, duration: duration, playing: playing, rate: rate,
                    at: scheduler.nowMillis, device: deviceId, deviceName: deviceName,
                    manualRate: manualRate ?? (local?.playback?.manualRate ?? false))
    }

    /// Speed playback starts at on this device: a speed picked in the player during this
    /// session (on any device) wins, otherwise this device's default speed.
    private func startRate() -> Double {
        if let pb = local?.playback, pb.manualRate, active() != nil { return pb.rate }
        return defaultRate
    }

    private func playerLoad(_ videoId: String, start: Double, rate: Double) {
        requestedRate = rate
        player.load(videoId, start: start, rate: rate)
    }

    private func playerCue(_ videoId: String, start: Double, rate: Double) {
        requestedRate = rate
        player.cue(videoId, start: start, rate: rate)
    }

    private func playerSetRate(_ rate: Double) {
        requestedRate = rate
        player.setRate(rate)
    }

    /// The player reports a speed nobody asked for: it was picked in YouTube's own menu.
    private func pickedInPlayer(_ rate: Double) -> Bool { abs(rate - requestedRate) > 0.01 }

    private func durationOr(_ pb: PlaybackDoc) -> Double { lastDuration > 0 ? lastDuration : pb.duration }

    // MARK: - user actions

    public func submitLink(_ text: String) {
        if active() != nil {
            notify("🔒 Aktif oturum bitmeden yeni video açılamaz.")
            return
        }
        guard let link = YouTubeLinks.parse(text) else {
            notify("Geçerli bir YouTube video ya da oynatma listesi linki bulunamadı.")
            return
        }
        pendingStart = nil
        resolveReq += 1
        let req = resolveReq
        if let listId = link.playlistId {
            busy = "Oynatma listesi okunuyor…"
            resolvingLink = link
            player.resolvePlaylist(listId, requestId: req)
        } else if let videoId = link.videoId {
            busy = "Video bilgisi alınıyor…"
            titleFetcher.videoTitle(videoId) { [weak self] title in
                self?.scheduler.post {
                    guard let self = self, req == self.resolveReq, self.active() == nil else { return }
                    if let t = title { self.rememberTitle(videoId, t) }
                    self.busy = nil
                    self.pendingStart = PendingStart(kind: SessionKind.video, title: title ?? "", items: [videoId], playlistId: nil,
                                                     startIndex: 0, startSeconds: Double(link.startSeconds ?? 0))
                    self.emit()
                }
            }
        }
        emit()
    }

    public func onPlaylistResolved(requestId: Int, ids: [String], error: String?) {
        guard requestId == resolveReq, let link = resolvingLink, let listId = link.playlistId else { return }
        resolvingLink = nil
        if active() != nil {
            busy = nil
            emit()
            return
        }
        let items = ids.filter { $0.count == 11 }
        if items.isEmpty {
            busy = nil
            player.stop()
            notify("Oynatma listesi okunamadı" + (error.map { " (\($0))" } ?? "") + ". Liste herkese açık ya da liste dışı olmalı.")
            emit()
            return
        }
        var startIndex = link.videoId.flatMap { items.firstIndex(of: $0) } ?? -1
        let exact = startIndex >= 0
        if startIndex < 0 { startIndex = min(max((link.index ?? 1) - 1, 0), items.count - 1) }
        let startSeconds = exact ? Double(link.startSeconds ?? 0) : 0
        titleFetcher.playlistTitle(listId) { [weak self] title in
            self?.scheduler.post {
                guard let self = self, requestId == self.resolveReq, self.active() == nil else { return }
                self.busy = nil
                self.pendingStart = PendingStart(kind: SessionKind.playlist, title: title ?? "Oynatma listesi", items: items,
                                                 playlistId: listId, startIndex: startIndex, startSeconds: startSeconds)
                self.emit()
            }
        }
    }

    public func cancelPendingStart() {
        resolveReq += 1
        resolvingLink = nil
        pendingStart = nil
        busy = nil
        if active() == nil { player.stop() }
        emit()
    }

    public func confirmStart() {
        guard let p = pendingStart else { return }
        pendingStart = nil
        if active() != nil {
            notify("🔒 Aktif oturum bitmeden yeni video açılamaz.")
            emit()
            return
        }
        let session = SessionDoc(id: UUID().uuidString.lowercased(), kind: p.kind, title: p.title, playlistId: p.playlistId,
                                 items: p.items, watched: [], status: SessionStatus.active, createdAt: scheduler.nowMillis)
        playerError = nil
        let videoId = p.items[p.startIndex]
        playerLoad(videoId, start: p.startSeconds, rate: defaultRate)
        loadedVideo = videoId
        lastTime = p.startSeconds
        lastDuration = 0
        commit(session, myPlayback(p.startIndex, p.startSeconds, 0, true, defaultRate, manualRate: false))
        positionedRev = local?.rev ?? 0
        requestTitles(session)
    }

    /// Take over playback on this device at the shared position.
    public func continueHere() {
        guard let s = active(), let pb = local?.playback, let target = item(s, pb.index) else { return }
        let pos: Double
        if pb.device == deviceId {
            pos = (loadedVideo == target && lastTime > 0) ? lastTime : pb.position
        } else {
            pos = estimatePosition(pb, now: scheduler.nowMillis)
        }
        playerError = nil
        playerLoad(target, start: pos, rate: startRate())
        loadedVideo = target
        positionedRev = local?.rev ?? 0
        emit()
    }

    /// "Continue here" as soon as the latest shared state is known (the app may still be
    /// connecting). Falls back to the state at hand after `Timing.resumeWait`.
    public func requestResume() {
        guard !localPlaying else { return }
        resumeRequested = true
        resumeTimer?.cancel()
        if running && !stateSeenOnLink.isEmpty {
            finishResume()
            return
        }
        resumeTimer = scheduler.after(Timing.resumeWait) { [weak self] in
            self?.resumeTimer = nil
            self?.finishResume()
        }
    }

    private func finishResume() {
        guard resumeRequested else { return }
        cancelResume()
        guard active() != nil else {
            notify("Devam edilecek aktif oturum yok.")
            return
        }
        if !localPlaying { continueHere() }
    }

    private func cancelResume() {
        resumeRequested = false
        resumeTimer?.cancel()
        resumeTimer = nil
    }

    /// Shares a still of the current scene so the other devices (the Android widget) can
    /// show where playback is. Only frames of the active session's current item are sent.
    @discardableResult
    public func publishFrame(jpeg: Data, videoId: String, position: Double) -> Bool {
        guard let s = active(), let pb = local?.playback, !jpeg.isEmpty, item(s, pb.index) == videoId else { return false }
        let frame = FrameDoc(sessionId: s.id, videoId: videoId, index: pb.index, position: position, at: scheduler.nowMillis,
                             device: deviceId, deviceName: deviceName, jpeg: jpeg.base64EncodedString())
        ownFrame = frame
        publishFrameDoc(frame)
        return true
    }

    public func togglePlay() {
        if localPlaying {
            player.pause()
            return
        }
        guard let s = active(), let pb = local?.playback else { return }
        if pb.device == deviceId && loadedVideo == item(s, pb.index) && lastPlayerState == PlayerState.paused {
            player.play()
        } else {
            continueHere()
        }
    }

    public func next() {
        guard let s = active(), let pb = local?.playback, pb.index + 1 < s.items.count else { return }
        goTo(s, pb.index + 1)
    }

    public func previous() {
        guard let s = active(), let pb = local?.playback, pb.index > 0 else { return }
        goTo(s, pb.index - 1)
    }

    /// Skip the current (unplayable) item; it counts as done.
    public func skipCurrent() {
        guard let s = active(), let pb = local?.playback else { return }
        playerError = nil
        advance(s, pb.index, markWatched: true)
    }

    public func retryCurrent() {
        playerError = nil
        continueHere()
    }

    /// Emergency exit from the focus lock; the confirmation must be "bitir".
    @discardableResult
    public func forceEnd(_ confirmation: String) -> Bool {
        guard Coordinator.isEndConfirmation(confirmation), let s = active() else { return false }
        finish(s, SessionStatus.ended)
        return true
    }

    private func goTo(_ s: SessionDoc, _ index: Int) {
        playerError = nil
        let videoId = s.items[index]
        let rate = startRate()
        playerLoad(videoId, start: 0, rate: rate)
        loadedVideo = videoId
        lastTime = 0
        lastDuration = 0
        commit(s, myPlayback(index, 0, 0, true, rate))
        positionedRev = local?.rev ?? 0
    }

    private func advance(_ s: SessionDoc, _ index: Int, markWatched: Bool) {
        var updated = s
        if markWatched { updated.watched = Array(Set(s.watched + [index])).sorted() }
        if index + 1 < updated.items.count {
            goTo(updated, index + 1)
        } else {
            finish(updated, SessionStatus.completed)
        }
    }

    private func finish(_ s: SessionDoc, _ status: String) {
        var pb = local?.playback ?? PlaybackDoc()
        if localPlaying { player.pause() }
        localPlaying = false
        player.stop()
        loadedVideo = nil
        playerError = nil
        var done = s
        done.status = status
        pb.playing = false
        pb.at = scheduler.nowMillis
        pb.device = deviceId
        pb.deviceName = deviceName
        commit(done, pb)
        notify(status == SessionStatus.completed ? "Oturum tamamlandı 🎉 Artık yeni bir video açabilirsin." : "Oturum sonlandırıldı.")
    }

    // MARK: - player events

    public func onPlayerReady() {
        playerReady = true
        syncPlayer(force: true)
        emit()
    }

    public func onPlayerApiError() {
        notify("YouTube oynatıcısı yüklenemedi. İnternet bağlantını kontrol et.")
    }

    public func onPlayerMeta(videoId: String, title: String) {
        guard !title.trimmingCharacters(in: .whitespaces).isEmpty, titles[videoId] != title else { return }
        rememberTitle(videoId, title)
        emit()
    }

    public func onPlayerState(_ state: Int, videoId: String?, time: Double, duration: Double, rate: Double) {
        lastPlayerState = state
        guard let s = active() else {
            if state == PlayerState.playing || state == PlayerState.buffering {
                player.stop()
                loadedVideo = nil
            }
            localPlaying = false
            emit()
            return
        }
        let expected = item(s, local?.playback?.index ?? 0) ?? s.items[0]
        if let v = videoId, v != expected {
            if state == PlayerState.playing || state == PlayerState.buffering { enforce(expected) }
            return
        }
        lastTime = time
        if duration > 0 { lastDuration = duration }
        switch state {
        case PlayerState.playing: onLocalPlaying(s, time, duration, rate)
        case PlayerState.paused: onLocalPaused(time)
        case PlayerState.ended: onLocalEnded(s)
        default: break
        }
        emit()
    }

    public func onPlayerTick(_ state: Int, videoId: String?, time: Double, duration: Double, rate: Double) {
        guard let s = active(), let pb = local?.playback, let expected = item(s, pb.index) else { return }
        if let v = videoId, v != expected { return }
        lastTime = time
        if duration > 0 { lastDuration = duration }
        if state == PlayerState.playing && localPlaying && pb.device == deviceId && pb.playing {
            maybePublishProgress(s, pb, time, duration, rate)
        }
    }

    public func onPlayerError(code: Int, videoId: String?) {
        guard let s = active(), let pb = local?.playback, let vid = item(s, pb.index) else { return }
        if let v = videoId, v != vid { return }
        let message: String
        switch code {
        case 2: message = "Geçersiz video."
        case 5: message = "Oynatıcı bu videoyu oynatamadı (HTML5 hatası)."
        case 100: message = "Video bulunamadı, silinmiş ya da gizli."
        case 101, 150: message = "Bu video uygulama içinde oynatılamıyor: sahibi gömülü oynatmayı kapatmış ya da YouTube oturum açma doğrulaması istiyor. YouTube'da açabilir veya atlayabilirsin."
        case 152, 153: message = "YouTube oynatıcı yapılandırma hatası (\(code))."
        default: message = "Oynatma hatası (\(code))."
        }
        localPlaying = false
        playerError = PlayerError(code: code, videoId: vid, index: pb.index, message: message)
        emit()
    }

    private func onLocalPlaying(_ s: SessionDoc, _ time: Double, _ duration: Double, _ rate: Double) {
        localPlaying = true
        playerError = nil
        let pb = local?.playback
        let mine = pb?.device == deviceId
        if let pb = pb, mine, pb.playing {
            maybePublishProgress(s, pb, time, duration, rate)
            return
        }
        var position = time
        var useRate = rate
        var manual = pb?.manualRate ?? false
        if let pb = pb, !mine {
            let est = estimatePosition(pb, now: scheduler.nowMillis)
            let dur = duration > 0 ? duration : pb.duration
            let newer = (local?.rev ?? 0) > positionedRev
            if newer && abs(est - time) > Timing.correctionThreshold && (dur <= 0 || est < dur - 2) {
                player.seek(est)
                position = est
            }
        }
        if pickedInPlayer(rate) {
            // Picked in YouTube's menu before pressing play: keep it for the session.
            manual = true
            requestedRate = rate
        } else {
            let want = startRate()
            if abs(rate - want) > 0.01 {
                playerSetRate(want)
                useRate = want
            }
        }
        let dur = duration > 0 ? duration : (pb?.duration ?? 0)
        commit(s, myPlayback(pb?.index ?? 0, position, dur, true, useRate, manualRate: manual))
        positionedRev = local?.rev ?? 0
    }

    private func onLocalPaused(_ time: Double) {
        localPlaying = false
        guard let pb = local?.playback, pb.device == deviceId, pb.playing else { return }
        commit(local?.session, myPlayback(pb.index, time, durationOr(pb), false, pb.rate))
    }

    private func onLocalEnded(_ s: SessionDoc) {
        localPlaying = false
        guard let pb = local?.playback, pb.device == deviceId else { return }
        advance(s, pb.index, markWatched: true)
    }

    private func maybePublishProgress(_ s: SessionDoc, _ pb: PlaybackDoc, _ time: Double, _ duration: Double, _ rate: Double) {
        let n = scheduler.nowMillis
        let expectedPos = pb.position + Double(n - pb.at) / 1000.0 * pb.rate
        let markWatched = duration > 0 && time >= duration * 0.9 && !s.watched.contains(pb.index)
        let picked = pickedInPlayer(rate)
        if picked { requestedRate = rate }
        let manual = pb.manualRate || picked
        let needed = abs(time - expectedPos) > Timing.seekThreshold
            || abs(rate - pb.rate) > 0.01
            || manual != pb.manualRate
            || n - pb.at >= Timing.heartbeatMs
            || (pb.duration <= 0 && duration > 0)
            || markWatched
        guard needed else { return }
        var session = s
        if markWatched { session.watched = Array(Set(s.watched + [pb.index])).sorted() }
        commit(session, myPlayback(pb.index, time, duration > 0 ? duration : pb.duration, true, rate, manualRate: manual))
        positionedRev = local?.rev ?? 0
    }

    private func enforce(_ expected: String) {
        notify("🔒 Odak modu: bu oturumda başka video açılamaz.")
        let pb = local?.playback
        if let pb = pb, pb.device == deviceId, localPlaying {
            playerLoad(expected, start: lastTime, rate: pb.rate)
        } else {
            let pos: Double
            if let pb = pb {
                pos = pb.device == deviceId ? pb.position : estimatePosition(pb, now: scheduler.nowMillis)
            } else {
                pos = 0
            }
            playerCue(expected, start: pos, rate: startRate())
            localPlaying = false
        }
        loadedVideo = expected
        emit()
    }

    private func syncPlayer(force: Bool) {
        guard playerReady, !localPlaying, let s = active(), let pb = local?.playback, let target = item(s, pb.index) else { return }
        let pos = pb.device == deviceId ? pb.position : estimatePosition(pb, now: scheduler.nowMillis)
        if force || loadedVideo != target { cueAt(target, pos) }
    }

    private func cueAt(_ videoId: String, _ position: Double) {
        playerCue(videoId, start: position, rate: startRate())
        loadedVideo = videoId
        lastTime = position
        positionedRev = local?.rev ?? 0
    }

    private func positionAt(_ videoId: String, _ position: Double) {
        if loadedVideo == videoId && lastPlayerState == PlayerState.paused {
            player.seek(position)
            lastTime = position
            positionedRev = local?.rev ?? 0
        } else {
            cueAt(videoId, position)
        }
    }

    // MARK: - titles

    private func requestTitles(_ s: SessionDoc) {
        var seen = Set<String>()
        let missing = s.items.filter { titles[$0] == nil && !titleRequests.contains($0) && seen.insert($0).inserted }
        guard !missing.isEmpty else { return }
        missing.forEach { titleRequests.insert($0) }
        titleQueue.append(contentsOf: missing)
        pumpTitles()
    }

    private func pumpTitles() {
        while titleInFlight < 4, !titleQueue.isEmpty {
            let id = titleQueue.removeFirst()
            titleInFlight += 1
            titleFetcher.videoTitle(id) { [weak self] title in
                self?.scheduler.post {
                    guard let self = self else { return }
                    self.titleInFlight -= 1
                    self.titleRequests.remove(id)
                    if let t = title {
                        self.rememberTitle(id, t)
                        self.emit()
                    }
                    self.pumpTitles()
                }
            }
        }
    }

    private func rememberTitle(_ videoId: String, _ title: String) {
        if titles[videoId] == nil { titleOrder.append(videoId) }
        titles[videoId] = title
        while titleOrder.count > Coordinator.titleCacheLimit {
            titles.removeValue(forKey: titleOrder.removeFirst())
        }
        store.put(K.titles, String(decoding: ProtocolJSON.encode(titles), as: UTF8.self))
    }

    // MARK: - ui

    private func notify(_ text: String) {
        noticeSeq += 1
        notice = Notice(id: noticeSeq, text: text)
        emit()
    }

    private func emit() {
        let ui = buildUi()
        if ui != state { state = ui }
    }

    private func buildUi() -> UiState {
        let s = active()
        return UiState(
            deviceId: deviceId,
            deviceName: deviceName,
            pairingCode: code,
            brokers: brokers,
            linksUp: linksUp.count,
            linksTotal: code == nil ? 0 : brokers.count,
            peers: peers.values.sorted { a, b in a.online != b.online ? a.online : a.name < b.name },
            session: s,
            playback: s != nil ? local?.playback : nil,
            localPlaying: localPlaying,
            playerReady: playerReady,
            titles: titles,
            busy: busy,
            pendingStart: pendingStart,
            playerError: playerError,
            notice: notice,
            history: history,
            defaultRate: defaultRate
        )
    }
}
