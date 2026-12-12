import AppKit
import SwiftUI
import SyncCore

/// Owns the long-lived objects: the player web view and the coordinator.
final class AppModel {
    static let shared = AppModel()
    static let origin = URL(string: "https://io.github.kursatkaankara.continuewatch")!

    let player: WebPlayer
    let coordinator: Coordinator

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
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    private var observers: [NSObjectProtocol] = []

    func applicationDidFinishLaunching(_ notification: Notification) {
        let model = AppModel.shared
        model.coordinator.start()
        let ws = NSWorkspace.shared.notificationCenter
        observers.append(ws.addObserver(forName: NSWorkspace.willSleepNotification, object: nil, queue: .main) { _ in
            model.coordinator.pauseLocalAndPublish()
        })
        observers.append(ws.addObserver(forName: NSWorkspace.screensDidSleepNotification, object: nil, queue: .main) { _ in
            model.coordinator.pauseLocalAndPublish()
        })
        // CI smoke test hook: start a session automatically.
        if let link = ProcessInfo.processInfo.environment["CW_AUTOTEST_LINK"] {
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
