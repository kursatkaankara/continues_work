import Foundation

/// The embedded YouTube player, driven by the coordinator.
public protocol PlayerPort: AnyObject {
    /// Shows the video at `start` without playing; `rate` applies once it plays.
    func cue(_ videoId: String, start: Double, rate: Double)
    /// Plays the video from `start` at `rate`.
    func load(_ videoId: String, start: Double, rate: Double)
    func play()
    func pause()
    func seek(_ seconds: Double)
    func stop()
    func setRate(_ rate: Double)
    func resolvePlaylist(_ listId: String, requestId: Int)
}

public protocol KeyValueStore: AnyObject {
    func get(_ key: String) -> String?
    func put(_ key: String, _ value: String?)
}

/// Completion handlers are called through the coordinator's scheduler.
public protocol TitleFetcher: AnyObject {
    func videoTitle(_ videoId: String, completion: @escaping (String?) -> Void)
    func playlistTitle(_ listId: String, completion: @escaping (String?) -> Void)
}

public protocol Cancellable {
    func cancel()
}

/// Where the coordinator runs. Production: the main queue. Tests: a manual clock.
public protocol Scheduler: AnyObject {
    var nowMillis: Int64 { get }
    func post(_ block: @escaping () -> Void)
    @discardableResult func after(_ seconds: Double, _ block: @escaping () -> Void) -> Cancellable
}

public final class MainQueueScheduler: Scheduler {
    public init() {}

    public var nowMillis: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

    public func post(_ block: @escaping () -> Void) {
        DispatchQueue.main.async(execute: block)
    }

    private final class Item: Cancellable {
        let work: DispatchWorkItem
        init(_ w: DispatchWorkItem) { work = w }
        func cancel() { work.cancel() }
    }

    @discardableResult
    public func after(_ seconds: Double, _ block: @escaping () -> Void) -> Cancellable {
        let w = DispatchWorkItem(block: block)
        DispatchQueue.main.asyncAfter(deadline: .now() + seconds, execute: w)
        return Item(w)
    }
}

public final class UserDefaultsStore: KeyValueStore {
    private let defaults: UserDefaults
    private let prefix = "cw."

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    public func get(_ key: String) -> String? { defaults.string(forKey: prefix + key) }

    public func put(_ key: String, _ value: String?) {
        if let v = value { defaults.set(v, forKey: prefix + key) } else { defaults.removeObject(forKey: prefix + key) }
    }
}

/// Fetches titles through YouTube's public oEmbed endpoint (no API key needed).
public final class OEmbedTitleFetcher: TitleFetcher {
    private let session: URLSession

    public init(session: URLSession = .shared) {
        self.session = session
    }

    public func videoTitle(_ videoId: String, completion: @escaping (String?) -> Void) {
        fetch(YouTubeLinks.watchURL(videoId), completion)
    }

    public func playlistTitle(_ listId: String, completion: @escaping (String?) -> Void) {
        fetch(YouTubeLinks.playlistURL(listId), completion)
    }

    private func fetch(_ target: URL, _ completion: @escaping (String?) -> Void) {
        var comps = URLComponents(string: "https://www.youtube.com/oembed")!
        comps.queryItems = [URLQueryItem(name: "url", value: target.absoluteString), URLQueryItem(name: "format", value: "json")]
        var req = URLRequest(url: comps.url!)
        req.timeoutInterval = 6
        session.dataTask(with: req) { data, resp, _ in
            var title: String?
            if let http = resp as? HTTPURLResponse, http.statusCode == 200, let data = data,
               let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               let t = obj["title"] as? String, !t.isEmpty {
                title = t
            }
            DispatchQueue.main.async { completion(title) }
        }.resume()
    }
}
