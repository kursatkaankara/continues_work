import AppKit
import SwiftUI
import SyncCore

/// Owns the long-lived objects: the player web view and the coordinator.
final class AppModel {
    static let shared = AppModel()
    static let origin = URL(string: "https://io.github.kursatkaankara.continuewatch")!

    let player: WebPlayer
    let coordinator: Coordinator
    let frameSharer: FrameSharer

    private init() {
        player = WebPlayer(origin: AppModel.origin)
        coordinator = Coordinator(
            store: UserDefaultsStore(),
            player: player,
            titleFetcher: OEmbedTitleFetcher(),
            transportFactory: { MqttTransport(urls: $0) },
            scheduler: MainQueueScheduler(),
            platform: "mac",
            defaultDeviceName: Host.current().localizedName ?? "Mac"
        )
        player.coordinator = coordinator
        frameSharer = FrameSharer(webView: player.webView, coordinator: coordinator)
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    private var observers: [NSObjectProtocol] = []

    func applicationDidFinishLaunching(_ notification: Notification) {
        SingleInstance.resolve { [weak self] in self?.startUp() }
    }

    private func startUp() {
        let model = AppModel.shared
        model.coordinator.start()
        let ws = NSWorkspace.shared.notificationCenter
        observers.append(ws.addObserver(forName: NSWorkspace.willSleepNotification, object: nil, queue: .main) { _ in
            model.coordinator.pauseLocalAndPublish()
        })
        observers.append(ws.addObserver(forName: NSWorkspace.screensDidSleepNotification, object: nil, queue: .main) { _ in
            model.coordinator.pauseLocalAndPublish()
        })
        let env = ProcessInfo.processInfo.environment
        // CI self-test of the frame capture with a local video file.
        if let video = env["CW_SELFTEST_VIDEO"] {
            let out = env["CW_SELFTEST_OUT"] ?? (NSTemporaryDirectory() as NSString).appendingPathComponent("cw-frame.jpg")
            do {
                try model.player.loadSelfTest(video: URL(fileURLWithPath: video))
            } catch {
                NSLog("frame selftest: setup failed: %@", String(describing: error))
            }
            DispatchQueue.main.asyncAfter(deadline: .now() + 8) {
                FrameCapture.capture(model.player.webView) { o in
                    if let d = o.jpeg { try? d.write(to: URL(fileURLWithPath: out)) }
                    NSLog("frame selftest: snapshot %dx%d, jpeg %d bytes, analysis %@",
                          Int(o.pixelSize.width), Int(o.pixelSize.height), o.jpeg?.count ?? -1, String(describing: o.analysis))
                }
            }
        }
        // CI smoke test hook: start a session automatically.
        if let link = env["CW_AUTOTEST_LINK"] {
            DispatchQueue.main.asyncAfter(deadline: .now() + 3) {
                model.coordinator.submitLink(link)
                DispatchQueue.main.asyncAfter(deadline: .now() + 5) { model.coordinator.confirmStart() }
            }
        }
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { true }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        // Tell the other devices where we stopped before quitting.
        AppModel.shared.coordinator.onBackground()
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.8) { sender.reply(toApplicationShouldTerminate: true) }
        return .terminateLater
    }
}

/// Two copies of the app (say one in Applications, an old one on the Desktop) share one
/// device identity and settings, and would fight over the session when open together.
/// Only the newest build keeps running.
enum SingleInstance {
    static func resolve(then proceed: @escaping () -> Void) {
        let me = NSRunningApplication.current
        guard let id = Bundle.main.bundleIdentifier else { proceed(); return }
        let others = NSRunningApplication.runningApplications(withBundleIdentifier: id)
            .filter { $0.processIdentifier != me.processIdentifier && !$0.isTerminated }
        guard !others.isEmpty else { proceed(); return }
        let mine = build(Bundle.main.bundleURL)
        if let keep = others.first(where: { build($0.bundleURL) >= mine }) {
            NSLog("ContinueWatch: another copy is already open (%@), quitting this one", keep.bundleURL?.path ?? "?")
            keep.activate(options: [])
            NSApp.terminate(nil)
            return
        }
        for other in others {
            NSLog("ContinueWatch: closing an older copy (%@)", other.bundleURL?.path ?? "?")
            if !other.terminate() { other.forceTerminate() }
        }
        // Start once they are gone, so their goodbye messages come before our hello.
        let deadline = Date().addingTimeInterval(5)
        func wait() {
            if others.allSatisfy({ $0.isTerminated }) || Date() > deadline {
                others.filter { !$0.isTerminated }.forEach { $0.forceTerminate() }
                proceed()
            } else {
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.2, execute: wait)
            }
        }
        wait()
    }

    private static func build(_ url: URL?) -> Int {
        guard let url = url, let info = NSDictionary(contentsOf: url.appendingPathComponent("Contents/Info.plist")),
              let v = info["CFBundleVersion"] as? String else { return 0 }
        return Int(v) ?? 0
    }
}

@main
struct ContinueWatchApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var delegate

    var body: some Scene {
        Window("Continue Watch", id: "main") {
            ContentView(coordinator: AppModel.shared.coordinator, webView: AppModel.shared.player.webView)
                .frame(minWidth: 900, minHeight: 560)
        }
        .defaultSize(width: 1200, height: 720)
        .commands {
            CommandGroup(replacing: .newItem) {}
        }
    }
}
