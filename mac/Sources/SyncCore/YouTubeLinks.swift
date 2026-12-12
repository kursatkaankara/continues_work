import Foundation

/// Result of parsing a YouTube link: a video, a playlist or a video inside a playlist.
public struct YouTubeLink: Equatable {
    public var videoId: String?
    public var playlistId: String?
    public var startSeconds: Int?
    public var index: Int?

    public init(videoId: String? = nil, playlistId: String? = nil, startSeconds: Int? = nil, index: Int? = nil) {
        self.videoId = videoId
        self.playlistId = playlistId
        self.startSeconds = startSeconds
        self.index = index
    }
}

public enum YouTubeLinks {
    private static func regex(_ p: String) -> NSRegularExpression {
        // swiftlint:disable:next force_try
        try! NSRegularExpression(pattern: p)
    }

    private static let videoIdRe = regex("^[A-Za-z0-9_-]{11}$")
    private static let listIdRe = regex("^[A-Za-z0-9_-]{2,}$")
    private static let rawPlaylistRe = regex("^(PL|OL|UU|RD|FL)[A-Za-z0-9_-]{10,}$")
    private static let urlTokenRe = regex(
        "(?i)(?<![A-Za-z0-9.-])(?:https?://)?(?:[a-z0-9-]+\\.)*(?:youtube\\.com|youtu\\.be|youtube-nocookie\\.com)(?:[/?#][^\\s]*)?"
    )
    private static let timeRe = regex("^(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+)s?)?$")
    private static let trailing = Set(")]}.,;:!?'\"<>")

    static func matches(_ re: NSRegularExpression, _ s: String) -> Bool {
        re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) != nil
    }

    public static func parse(_ input: String) -> YouTubeLink? {
        let text = input.trimmingCharacters(in: .whitespacesAndNewlines)
        if text.isEmpty { return nil }
        if matches(videoIdRe, text) { return YouTubeLink(videoId: text) }
        if matches(rawPlaylistRe, text) { return YouTubeLink(playlistId: text) }

        guard let m = urlTokenRe.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
              let r = Range(m.range, in: text) else { return nil }
        var token = String(text[r])
        while let last = token.last, trailing.contains(last) { token.removeLast() }

        let afterScheme: Substring
        if let schemeRange = token.range(of: "://") {
            afterScheme = token[schemeRange.upperBound...]
        } else {
            afterScheme = token[...]
        }
        let hostEnd = afterScheme.firstIndex(where: { $0 == "/" || $0 == "?" || $0 == "#" }) ?? afterScheme.endIndex
        var host = afterScheme[..<hostEnd].lowercased()
        let rest = String(afterScheme[hostEnd...])
        for prefix in ["www.", "m.", "music."] where host.hasPrefix(prefix) {
            host.removeFirst(prefix.count)
        }
        let beforeFragment = rest.split(separator: "#", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? ""
        let pathAndQuery = beforeFragment.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
        let path = pathAndQuery.first ?? ""
        let query = pathAndQuery.count > 1 ? pathAndQuery[1] : ""
        let params = parseQuery(query)
        let segments = path.split(separator: "/").map(String.init)

        var video: String?
        switch host {
        case "youtu.be":
            video = segments.first
        case "youtube.com", "youtube-nocookie.com":
            switch segments.first {
            case "watch": video = params["v"]
            case "shorts", "live", "embed", "v", "e": video = segments.count > 1 ? segments[1] : nil
            default: video = nil
            }
        default:
            return nil
        }
        if let v = video, !matches(videoIdRe, v) { video = nil }
        var list = params["list"]
        if let l = list, !matches(listIdRe, l) { list = nil }
        if video == nil && list == nil { return nil }

        let start = (params["t"] ?? params["start"]).flatMap { parseTime($0) }.flatMap { $0 > 0 ? $0 : nil }
        let index = params["index"].flatMap { Int($0) }
        return YouTubeLink(videoId: video, playlistId: list, startSeconds: start, index: index)
    }

    public static func parseTime(_ s: String) -> Int? {
        let t = s.trimmingCharacters(in: .whitespaces).lowercased()
        guard !t.isEmpty, let m = timeRe.firstMatch(in: t, range: NSRange(t.startIndex..., in: t)) else { return nil }
        func group(_ i: Int) -> Int {
            guard let r = Range(m.range(at: i), in: t) else { return 0 }
            return Int(t[r]) ?? 0
        }
        return group(1) * 3600 + group(2) * 60 + group(3)
    }

    private static func parseQuery(_ q: String) -> [String: String] {
        var out: [String: String] = [:]
        for part in q.split(separator: "&") where !part.isEmpty {
            let kv = part.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
            let key = decode(kv[0])
            let value = kv.count > 1 ? decode(kv[1]) : ""
            if out[key] == nil { out[key] = value }
        }
        return out
    }

    private static func decode(_ s: String) -> String {
        let plus = s.replacingOccurrences(of: "+", with: " ")
        return plus.removingPercentEncoding ?? plus
    }

    public static func watchURL(_ videoId: String) -> URL {
        URL(string: "https://www.youtube.com/watch?v=\(videoId)")!
    }

    public static func playlistURL(_ listId: String) -> URL {
        URL(string: "https://www.youtube.com/playlist?list=\(listId)")!
    }
}
