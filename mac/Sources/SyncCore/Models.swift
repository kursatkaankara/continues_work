import Foundation

// Shared protocol documents (see protocol/PROTOCOL.md). Decoders tolerate
// missing keys and ignore unknown ones, exactly like the Kotlin side.

public enum SessionStatus {
    public static let active = "active"
    public static let completed = "completed"
    public static let ended = "ended"
}

public enum SessionKind {
    public static let video = "video"
    public static let playlist = "playlist"
}

public struct SessionDoc: Codable, Equatable {
    public var id: String
    public var kind: String
    public var title: String
    public var playlistId: String?
    public var items: [String]
    public var watched: [Int]
    public var status: String
    public var createdAt: Int64

    public init(id: String, kind: String = SessionKind.video, title: String = "", playlistId: String? = nil,
                items: [String] = [], watched: [Int] = [], status: String = SessionStatus.active, createdAt: Int64 = 0) {
        self.id = id
        self.kind = kind
        self.title = title
        self.playlistId = playlistId
        self.items = items
        self.watched = watched
        self.status = status
        self.createdAt = createdAt
    }

    public var isActive: Bool { status == SessionStatus.active && !items.isEmpty }

    enum CodingKeys: String, CodingKey { case id, kind, title, playlistId, items, watched, status, createdAt }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        kind = try c.decodeIfPresent(String.self, forKey: .kind) ?? SessionKind.video
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        playlistId = try c.decodeIfPresent(String.self, forKey: .playlistId)
        items = try c.decodeIfPresent([String].self, forKey: .items) ?? []
        watched = try c.decodeIfPresent([Int].self, forKey: .watched) ?? []
        status = try c.decodeIfPresent(String.self, forKey: .status) ?? SessionStatus.active
        createdAt = try c.decodeIfPresent(Int64.self, forKey: .createdAt) ?? 0
    }
}

public struct PlaybackDoc: Codable, Equatable {
    public var index: Int
    public var position: Double
    public var duration: Double
    public var playing: Bool
    public var rate: Double
    public var at: Int64
    public var device: String
    public var deviceName: String
    /// The speed was picked in the player's own menu during this session (it then wins over device defaults).
    public var manualRate: Bool

    public init(index: Int = 0, position: Double = 0, duration: Double = 0, playing: Bool = false, rate: Double = 1,
                at: Int64 = 0, device: String = "", deviceName: String = "", manualRate: Bool = false) {
        self.index = index
        self.position = position
        self.duration = duration
        self.playing = playing
        self.rate = rate
        self.at = at
        self.device = device
        self.deviceName = deviceName
        self.manualRate = manualRate
    }

    enum CodingKeys: String, CodingKey { case index, position, duration, playing, rate, at, device, deviceName, manualRate }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        index = try c.decodeIfPresent(Int.self, forKey: .index) ?? 0
        position = try c.decodeIfPresent(Double.self, forKey: .position) ?? 0
        duration = try c.decodeIfPresent(Double.self, forKey: .duration) ?? 0
        playing = try c.decodeIfPresent(Bool.self, forKey: .playing) ?? false
        rate = try c.decodeIfPresent(Double.self, forKey: .rate) ?? 1
        at = try c.decodeIfPresent(Int64.self, forKey: .at) ?? 0
        device = try c.decodeIfPresent(String.self, forKey: .device) ?? ""
        deviceName = try c.decodeIfPresent(String.self, forKey: .deviceName) ?? ""
        manualRate = try c.decodeIfPresent(Bool.self, forKey: .manualRate) ?? false
    }
}

public struct StateDoc: Codable, Equatable {
    public var v: Int
    public var rev: Int64
    public var origin: String
    public var session: SessionDoc?
    public var playback: PlaybackDoc?

    public init(v: Int = 1, rev: Int64 = 0, origin: String = "", session: SessionDoc? = nil, playback: PlaybackDoc? = nil) {
        self.v = v
        self.rev = rev
        self.origin = origin
        self.session = session
        self.playback = playback
    }

    enum CodingKeys: String, CodingKey { case v, rev, origin, session, playback }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        v = try c.decodeIfPresent(Int.self, forKey: .v) ?? 1
        rev = try c.decodeIfPresent(Int64.self, forKey: .rev) ?? 0
        origin = try c.decodeIfPresent(String.self, forKey: .origin) ?? ""
        session = try c.decodeIfPresent(SessionDoc.self, forKey: .session)
        playback = try c.decodeIfPresent(PlaybackDoc.self, forKey: .playback)
    }
}

public struct PresenceDoc: Codable, Equatable {
    public var device: String
    public var name: String
    public var platform: String
    public var online: Bool
    public var at: Int64

    public init(device: String, name: String = "", platform: String = "", online: Bool = false, at: Int64 = 0) {
        self.device = device
        self.name = name
        self.platform = platform
        self.online = online
        self.at = at
    }

    enum CodingKeys: String, CodingKey { case device, name, platform, online, at }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        device = try c.decode(String.self, forKey: .device)
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        platform = try c.decodeIfPresent(String.self, forKey: .platform) ?? ""
        online = try c.decodeIfPresent(Bool.self, forKey: .online) ?? false
        at = try c.decodeIfPresent(Int64.self, forKey: .at) ?? 0
    }
}

/// A still of the scene a device is playing (JPEG, base64), published retained on
/// `<base>/frame/<device>`. The Android widget shows it as "where you left off".
public struct FrameDoc: Codable, Equatable {
    public var v: Int
    public var sessionId: String
    public var videoId: String
    public var index: Int
    public var position: Double
    public var at: Int64
    public var device: String
    public var deviceName: String
    public var jpeg: String

    public init(v: Int = 1, sessionId: String = "", videoId: String = "", index: Int = 0, position: Double = 0, at: Int64 = 0,
                device: String = "", deviceName: String = "", jpeg: String = "") {
        self.v = v
        self.sessionId = sessionId
        self.videoId = videoId
        self.index = index
        self.position = position
        self.at = at
        self.device = device
        self.deviceName = deviceName
        self.jpeg = jpeg
    }

    enum CodingKeys: String, CodingKey { case v, sessionId, videoId, index, position, at, device, deviceName, jpeg }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        v = try c.decodeIfPresent(Int.self, forKey: .v) ?? 1
        sessionId = try c.decodeIfPresent(String.self, forKey: .sessionId) ?? ""
        videoId = try c.decodeIfPresent(String.self, forKey: .videoId) ?? ""
        index = try c.decodeIfPresent(Int.self, forKey: .index) ?? 0
        position = try c.decodeIfPresent(Double.self, forKey: .position) ?? 0
        at = try c.decodeIfPresent(Int64.self, forKey: .at) ?? 0
        device = try c.decodeIfPresent(String.self, forKey: .device) ?? ""
        deviceName = try c.decodeIfPresent(String.self, forKey: .deviceName) ?? ""
        jpeg = try c.decodeIfPresent(String.self, forKey: .jpeg) ?? ""
    }

    public var jpegData: Data? {
        guard let d = Data(base64Encoded: jpeg), !d.isEmpty else { return nil }
        return d
    }
}

/// Playback speeds offered by the YouTube player.
public enum PlaybackRates {
    public static let all: [Double] = [0.25, 0.5, 0.75, 1, 1.25, 1.5, 1.75, 2]

    /// The closest supported speed.
    public static func normalize(_ rate: Double) -> Double {
        guard rate.isFinite else { return 1 }
        return all.min(by: { abs($0 - rate) < abs($1 - rate) }) ?? 1
    }

    /// "1x", "1,25x" (Turkish decimal comma).
    public static func label(_ rate: Double) -> String {
        let r = normalize(rate)
        if r == r.rounded() { return "\(Int(r))x" }
        var text = String(format: "%.2f", locale: Locale(identifier: "en_US_POSIX"), r)
        while text.hasSuffix("0") { text.removeLast() }
        return text.replacingOccurrences(of: ".", with: ",") + "x"
    }
}

public struct HistoryEntry: Codable, Equatable, Identifiable {
    public var sessionId: String
    public var title: String
    public var kind: String
    public var count: Int
    public var watchedCount: Int
    public var status: String
    public var finishedAt: Int64
    public var id: String { sessionId }
}

public enum Timing {
    public static let heartbeatMs: Int64 = 10_000
    public static let extrapolateCapMs: Int64 = 15_000
    public static let staleMs: Int64 = 30_000
    public static let retainedWait: Double = 2.0
    public static let republishDebounce: Double = 1.5
    public static let seekThreshold: Double = 2.5
    public static let correctionThreshold: Double = 3.0
    /// Revision step of a commit that moves playback to this device. It outranks the
    /// few commits (heartbeat, seek, ...) the previous owner may still have on the wire.
    public static let takeoverRevJump: Int64 = 10
    /// A resume request waits at most this long (seconds) for the latest shared state.
    public static let resumeWait: Double = 5.0
}

public enum ProtocolJSON {
    public static func encode<T: Encodable>(_ value: T) -> Data {
        let e = JSONEncoder()
        e.outputFormatting = [.sortedKeys] // deterministic output
        return (try? e.encode(value)) ?? Data()
    }

    public static func decode<T: Decodable>(_ type: T.Type, _ data: Data) -> T? {
        try? JSONDecoder().decode(type, from: data)
    }
}

/// Ordering of state documents: (rev, origin).
public func compareDocs(_ a: StateDoc, _ b: StateDoc) -> Int {
    if a.rev != b.rev { return a.rev < b.rev ? -1 : 1 }
    if a.origin == b.origin { return 0 }
    return a.origin < b.origin ? -1 : 1
}

/// Merge an incoming (newer) document with our local one (protocol §6).
public func mergeDocs(_ local: StateDoc?, _ incoming: StateDoc) -> StateDoc {
    guard let ls = local?.session, var inc = incoming.session, ls.id == inc.id else { return incoming }
    let all = Set(ls.watched + inc.watched).filter { $0 >= 0 && $0 < inc.items.count }
    inc.watched = all.sorted()
    if inc.title.isEmpty { inc.title = ls.title }
    if ls.status != SessionStatus.active && inc.status == SessionStatus.active { inc.status = ls.status }
    var out = incoming
    out.session = inc
    return out
}

/// Best estimate of where the owner's playback is right now.
public func estimatePosition(_ p: PlaybackDoc, now: Int64, capMs: Int64 = Timing.extrapolateCapMs) -> Double {
    guard p.playing else { return p.position }
    let elapsed = Double(min(max(now - p.at, 0), capMs)) / 1000.0
    let v = p.position + elapsed * p.rate
    return p.duration > 0 ? min(v, p.duration) : v
}

public func isStale(_ p: PlaybackDoc, now: Int64) -> Bool { p.playing && now - p.at > Timing.staleMs }

public func formatTime(_ seconds: Double) -> String {
    let total = Int(max(seconds, 0))
    let h = total / 3600, m = (total % 3600) / 60, s = total % 60
    return h > 0 ? String(format: "%d:%02d:%02d", h, m, s) : String(format: "%d:%02d", m, s)
}
