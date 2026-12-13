import AppKit
import SyncCore
import WebKit

/// The YouTube IFrame player (shared/player.html) inside a WKWebView.
/// Navigation away from the embedded player is blocked (focus lock).
final class WebPlayer: NSObject, PlayerPort, WKNavigationDelegate, WKUIDelegate, WKScriptMessageHandler {
    let webView: WKWebView
    weak var coordinator: Coordinator?
    private let origin: URL
    /// CI self-test: a local test page is shown instead of the YouTube player.
    private var selfTestDirectory: URL?
    private var pageReady = false
    private var pending: [String] = []

    init(origin: URL) {
        self.origin = origin
        let config = WKWebViewConfiguration()
        config.mediaTypesRequiringUserActionForPlayback = []
        config.applicationNameForUserAgent = "Version/17.0 Safari/605.1.15"
        config.preferences.isElementFullscreenEnabled = true
        let content = WKUserContentController()
        config.userContentController = content
        webView = WKWebView(frame: .zero, configuration: config)
        super.init()
        content.add(WeakMessageHandler(self), name: "cw")
        webView.navigationDelegate = self
        webView.uiDelegate = self
        if #available(macOS 13.3, *) { webView.isInspectable = true }
        reload()
    }

    /// CI self-test of the frame capture: plays a local video file instead of YouTube.
    func loadSelfTest(video: URL) throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("cw-selftest-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let copy = dir.appendingPathComponent("sample." + video.pathExtension)
        try FileManager.default.copyItem(at: video, to: copy)
        let html = """
        <!DOCTYPE html><html><body style="margin:0;background:#000;overflow:hidden">
        <video src="\(copy.lastPathComponent)" autoplay muted loop playsinline
          style="position:absolute;inset:0;width:100%;height:100%;object-fit:contain"></video>
        </body></html>
        """
        let page = dir.appendingPathComponent("index.html")
        try html.write(to: page, atomically: true, encoding: .utf8)
        selfTestDirectory = dir
        webView.loadFileURL(page, allowingReadAccessTo: dir)
    }

    func reload() {
        if let dir = selfTestDirectory {
            webView.loadFileURL(dir.appendingPathComponent("index.html"), allowingReadAccessTo: dir)
            return
        }
        pageReady = false
        let html = WebPlayer.loadPlayerHTML()
            .replacingOccurrences(of: "/*CW_CONFIG*/", with: "window.CW_CONFIG={fs:1,platform:'mac',seekStart:1};")
        // The base URL becomes the embedding origin/referrer YouTube requires.
        webView.loadHTMLString(html, baseURL: origin)
    }

    /// Logs bridge traffic (CI smoke test / debugging): CW_DEBUG=1 or CW_AUTOTEST_LINK set.
    static let verbose: Bool = {
        let env = ProcessInfo.processInfo.environment
        return env["CW_DEBUG"] != nil || env["CW_AUTOTEST_LINK"] != nil || env["CW_SELFTEST_VIDEO"] != nil
    }()

    static func loadPlayerHTML() -> String {
        var candidates: [URL] = []
        if let u = Bundle.main.url(forResource: "player", withExtension: "html") { candidates.append(u) }
        let cwd = URL(fileURLWithPath: FileManager.default.currentDirectoryPath)
        candidates.append(cwd.appendingPathComponent("../shared/player.html"))
        candidates.append(cwd.appendingPathComponent("shared/player.html"))
        for u in candidates {
            if let s = try? String(contentsOf: u, encoding: .utf8) { return s }
        }
        return "<html><body style='background:#000;color:#fff;font-family:-apple-system'>player.html bulunamadı</body></html>"
    }

    private func js(_ code: String) {
        if pageReady { webView.evaluateJavaScript(code, completionHandler: nil) } else { pending.append(code) }
    }

    private func q(_ s: String) -> String {
        let data = (try? JSONSerialization.data(withJSONObject: [s])) ?? Data("[\"\"]".utf8)
        let arr = String(decoding: data, as: UTF8.self)
        return String(arr.dropFirst().dropLast())
    }

    private func n(_ d: Double) -> String { d.isFinite ? String(format: "%.3f", locale: Locale(identifier: "en_US_POSIX"), d) : "0" }

    func cue(_ videoId: String, start: Double, rate: Double) { js("cw.cue(\(q(videoId)), \(n(start)), \(n(rate)))") }
    func load(_ videoId: String, start: Double, rate: Double) { js("cw.load(\(q(videoId)), \(n(start)), \(n(rate)))") }
    func play() { js("cw.play()") }
    func pause() { js("cw.pause()") }
    func seek(_ seconds: Double) { js("cw.seek(\(n(seconds)))") }
    func stop() { js("cw.stop()") }
    func setRate(_ rate: Double) { js("cw.rate(\(n(rate)))") }
    func resolvePlaylist(_ listId: String, requestId: Int) { js("cw.resolvePlaylist(\(q(listId)), \(requestId))") }

    // MARK: - messages from JS

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard let text = message.body as? String,
              let obj = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any],
              let type = obj["t"] as? String, let c = coordinator else { return }
        func num(_ k: String) -> Double { (obj[k] as? NSNumber)?.doubleValue ?? 0 }
        func int(_ k: String) -> Int { (obj[k] as? NSNumber)?.intValue ?? 0 }
        func str(_ k: String) -> String? { obj[k] as? String }
        let rate = num("rate") > 0 ? num("rate") : 1
        if WebPlayer.verbose && type != "tick" { NSLog("ContinueWatch js: %@", text) }
        switch type {
        case "ready":
            pageReady = true
            let queued = pending
            pending.removeAll()
            queued.forEach { webView.evaluateJavaScript($0, completionHandler: nil) }
            c.onPlayerReady()
        case "state":
            c.onPlayerState(int("s"), videoId: str("id"), time: num("time"), duration: num("dur"), rate: rate)
        case "tick":
            c.onPlayerTick(int("s"), videoId: str("id"), time: num("time"), duration: num("dur"), rate: rate)
        case "meta":
            if let id = str("id"), let title = str("title") { c.onPlayerMeta(videoId: id, title: title) }
        case "error":
            c.onPlayerError(code: int("code"), videoId: str("id"))
        case "playlist":
            c.onPlaylistResolved(requestId: int("req"), ids: (obj["ids"] as? [String]) ?? [], error: str("err"))
        case "apiError":
            c.onPlayerApiError()
        case "log":
            NSLog("ContinueWatch player: %@", str("msg") ?? "")
        default:
            break
        }
    }

    // MARK: - navigation lock

    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        guard let url = navigationAction.request.url else { return decisionHandler(.cancel) }
        let isMain = navigationAction.targetFrame?.isMainFrame ?? true
        let allowed = isAllowed(url, mainFrame: isMain)
        if WebPlayer.verbose {
            let verdict: String = allowed ? "allow" : "BLOCK"
            let frame: String = isMain ? "main" : "sub"
            NSLog("ContinueWatch nav %@ %@: %@", verdict, frame, url.absoluteString)
        }
        decisionHandler(allowed ? .allow : .cancel)
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        if WebPlayer.verbose { NSLog("ContinueWatch page loaded") }
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        NSLog("ContinueWatch page failed: %@", error.localizedDescription)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        NSLog("ContinueWatch page failed (provisional): %@", error.localizedDescription)
    }

    private func isAllowed(_ url: URL, mainFrame: Bool) -> Bool {
        if let dir = selfTestDirectory, url.isFileURL {
            return url.resolvingSymlinksInPath().path.hasPrefix(dir.resolvingSymlinksInPath().path)
        }
        if mainFrame {
            return url.absoluteString.hasPrefix(origin.absoluteString) || url.absoluteString == "about:blank"
        }
        guard let scheme = url.scheme, scheme == "https" || scheme == "http" || scheme == "about" else { return false }
        if scheme == "about" { return true }
        let host = url.host ?? ""
        if host == "youtube.com" || host.hasSuffix(".youtube.com") || host.hasSuffix("youtube-nocookie.com") {
            // URL.path drops a trailing slash ("/embed/?..." -> "/embed"), URLComponents keeps it.
            let path = URLComponents(url: url, resolvingAgainstBaseURL: false)?.path ?? url.path
            return path == "/embed" || path.hasPrefix("/embed/")
        }
        return true
    }

    /// Links that try to open a new window ("Watch on YouTube", channel links, ...) are ignored.
    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                 for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        nil
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        NSLog("ContinueWatch web content process terminated, reloading")
        reload()
    }
}

/// Breaks the retain cycle between WKUserContentController and its handler.
private final class WeakMessageHandler: NSObject, WKScriptMessageHandler {
    weak var target: WKScriptMessageHandler?
    init(_ target: WKScriptMessageHandler) { self.target = target }
    func userContentController(_ c: WKUserContentController, didReceive message: WKScriptMessage) {
        target?.userContentController(c, didReceive: message)
    }
}
