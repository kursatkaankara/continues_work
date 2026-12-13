import AppKit
import CoreImage
import SwiftUI
import SyncCore
import WebKit

private let accent = Color(red: 0.90, green: 0.22, blue: 0.21)
private let onlineGreen = Color(red: 0.18, green: 0.72, blue: 0.45)

struct ContentView: View {
    @ObservedObject var coordinator: Coordinator
    let webView: WKWebView

    @State private var showSettings = false
    @State private var showForceEnd = false
    @State private var toast: String?
    @State private var shownNotice = 0
    @State private var now = Date()
    private let ticker = Timer.publish(every: 1, on: .main, in: .common).autoconnect()

    private var state: UiState { coordinator.state }

    var body: some View {
        HStack(spacing: 0) {
            VStack(spacing: 0) {
                ZStack {
                    Color.black
                    PlayerView(webView: webView)
                    if state.session == nil { IdleOverlay() }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                ControlBar(state: state, now: now, coordinator: coordinator)
            }
            .frame(minWidth: 520)
            .sheet(isPresented: Binding(get: { state.pendingStart != nil },
                                        set: { if !$0 && coordinator.state.pendingStart != nil { coordinator.cancelPendingStart() } })) {
                if let p = state.pendingStart { ConfirmStartView(pending: p, coordinator: coordinator) }
            }
            Divider()
            Sidebar(state: state, coordinator: coordinator, showSettings: $showSettings, showForceEnd: $showForceEnd)
                .frame(width: 340)
                .sheet(isPresented: $showForceEnd) { ForceEndView(coordinator: coordinator) }
        }
        .overlay(alignment: .top) {
            if let t = toast {
                Text(t)
                    .font(.callout.weight(.medium))
                    .padding(.horizontal, 16).padding(.vertical, 10)
                    .background(.regularMaterial, in: Capsule())
                    .shadow(radius: 6)
                    .padding(.top, 12)
                    .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .toolbar {
            ToolbarItem(placement: .automatic) { ConnectionBadge(state: state) }
            ToolbarItem(placement: .automatic) {
                Button { showSettings = true } label: { Label("Ayarlar", systemImage: "gearshape") }
                    .help("Eşleştirme ve ayarlar")
            }
        }
        .sheet(isPresented: $showSettings) { SettingsView(state: state, coordinator: coordinator) }
        .dropDestination(for: URL.self) { urls, _ in
            guard let u = urls.first else { return false }
            coordinator.submitLink(u.absoluteString)
            return true
        }
        .onReceive(ticker) { now = $0 }
        .onChange(of: state.notice) { notice in
            guard let n = notice, n.id != shownNotice else { return }
            shownNotice = n.id
            withAnimation { toast = n.text }
            DispatchQueue.main.asyncAfter(deadline: .now() + 3.5) {
                if toast == n.text { withAnimation { toast = nil } }
            }
        }
    }
}

struct PlayerView: NSViewRepresentable {
    let webView: WKWebView

    func makeNSView(context: Context) -> NSView {
        let container = NSView()
        container.wantsLayer = true
        container.layer?.backgroundColor = NSColor.black.cgColor
        attach(to: container)
        return container
    }

    func updateNSView(_ nsView: NSView, context: Context) {
        if webView.superview !== nsView { attach(to: nsView) }
    }

    private func attach(to container: NSView) {
        webView.removeFromSuperview()
        webView.frame = container.bounds
        webView.autoresizingMask = [.width, .height]
        container.addSubview(webView)
    }
}

private struct IdleOverlay: View {
    var body: some View {
        ZStack {
            Color(white: 0.07)
            VStack(spacing: 10) {
                Image(systemName: "play.rectangle.on.rectangle").font(.system(size: 46)).foregroundStyle(accent)
                Text("Aktif oturum yok").font(.title3.weight(.semibold)).foregroundStyle(.white)
                Text("Sağdaki alana bir YouTube video ya da oynatma listesi linki yapıştır\nveya linki pencereye sürükle.")
                    .multilineTextAlignment(.center).font(.callout).foregroundStyle(.gray)
            }
        }
    }
}

private struct ConnectionBadge: View {
    let state: UiState

    var body: some View {
        let online = state.peers.filter { $0.online }
        let (color, text): (Color, String) = {
            if !state.paired { return (.gray, "Eşleşmedi") }
            if state.linksUp == 0 { return (.orange, "Bağlanıyor…") }
            return (onlineGreen, online.isEmpty ? "Bağlı (\(state.linksUp)/\(state.linksTotal))" : online.map { $0.name }.joined(separator: ", "))
        }()
        HStack(spacing: 6) {
            Circle().fill(color).frame(width: 8, height: 8)
            Text(text).font(.callout).lineLimit(1)
        }
        .padding(.horizontal, 8)
        .help(state.paired ? "Sunucu: \(state.linksUp)/\(state.linksTotal) bağlı" : "Telefonla eşleştirmek için Ayarlar'ı aç")
    }
}

private struct ControlBar: View {
    let state: UiState
    let now: Date
    let coordinator: Coordinator

    var body: some View {
        HStack(spacing: 14) {
            if let s = state.session {
                Button { coordinator.previous() } label: { Image(systemName: "backward.end.fill") }
                    .disabled(state.currentIndex == 0)
                    .help("Önceki video")
                Button { coordinator.togglePlay() } label: {
                    Label(state.localPlaying ? "Duraklat" : (state.remoteOwns ? "Burada devam et" : "Oynat"),
                          systemImage: state.localPlaying ? "pause.fill" : "play.fill")
                        .frame(minWidth: 150)
                }
                .buttonStyle(.borderedProminent)
                .tint(accent)
                Button { coordinator.next() } label: { Image(systemName: "forward.end.fill") }
                    .disabled(state.currentIndex >= s.items.count - 1)
                    .help("Sonraki video")
                Spacer()
                Text(statusLine).font(.callout).foregroundStyle(.secondary).lineLimit(1)
                if let pb = state.playback, abs(pb.rate - 1) > 0.01 {
                    Text(PlaybackRates.label(pb.rate))
                        .font(.caption.weight(.semibold).monospacedDigit())
                        .padding(.horizontal, 6).padding(.vertical, 2)
                        .background(Color.secondary.opacity(0.15), in: Capsule())
                        .help("Oynatma hızı")
                }
            } else {
                Label("Odak oturumu başlatıldığında burada kontroller görünür.", systemImage: "info.circle")
                    .font(.callout).foregroundStyle(.secondary)
                Spacer()
            }
        }
        .padding(.horizontal, 16)
        .frame(height: 52)
        .background(.bar)
    }

    private var statusLine: String {
        guard let pb = state.playback else { return "" }
        if state.localPlaying { return "Bu Mac'te oynatılıyor" }
        if state.remoteOwns {
            let ms = Int64(now.timeIntervalSince1970 * 1000)
            let who = pb.deviceName.isEmpty ? "Diğer cihaz" : pb.deviceName
            let pos = formatTime(estimatePosition(pb, now: ms))
            let dur = pb.duration > 0 ? " / " + formatTime(pb.duration) : ""
            if pb.playing && !isStale(pb, now: ms) { return "\(who) üzerinde oynatılıyor · \(pos)\(dur)" }
            if pb.playing { return "\(who) · son konum \(pos)\(dur)" }
            return "\(who) üzerinde duraklatıldı · \(pos)\(dur)"
        }
        return "Duraklatıldı · " + formatTime(pb.position)
    }
}

private struct Sidebar: View {
    let state: UiState
    let coordinator: Coordinator
    @Binding var showSettings: Bool
    @Binding var showForceEnd: Bool

    var body: some View {
        Group {
            if let s = state.session {
                SessionPanel(state: state, session: s, coordinator: coordinator, showForceEnd: $showForceEnd)
            } else {
                StartPanel(state: state, coordinator: coordinator, showSettings: $showSettings)
            }
        }
        .frame(maxHeight: .infinity, alignment: .top)
        .background(Color(nsColor: .windowBackgroundColor))
    }
}

private struct SessionPanel: View {
    let state: UiState
    let session: SessionDoc
    let coordinator: Coordinator
    @Binding var showForceEnd: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                Image(systemName: "lock.fill")
                Text(session.kind == SessionKind.playlist ? "Odak modu: liste bitene kadar başka video açılamaz"
                                                         : "Odak modu: video bitene kadar başka video açılamaz")
                    .font(.caption)
            }
            .padding(10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(accent.opacity(0.15), in: RoundedRectangle(cornerRadius: 8))

            VStack(alignment: .leading, spacing: 4) {
                Text(session.title.isEmpty ? (state.currentVideoId.map { state.titleOf($0) } ?? "") : session.title)
                    .font(.headline).lineLimit(3)
                if session.kind == SessionKind.playlist {
                    Text("Video \(state.currentIndex + 1) / \(session.items.count) · \(session.watched.count) izlendi")
                        .font(.caption).foregroundStyle(.secondary)
                    ProgressView(value: Double(session.watched.count), total: Double(max(session.items.count, 1)))
                        .tint(onlineGreen)
                }
            }

            if state.remoteOwns {
                Button { coordinator.continueHere() } label: {
                    Label("Burada devam et", systemImage: "laptopcomputer.and.arrow.down").frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent).tint(accent).controlSize(.large)
            }

            if let err = state.playerError {
                VStack(alignment: .leading, spacing: 8) {
                    Label(err.message, systemImage: "exclamationmark.triangle.fill").foregroundStyle(.red)
                    HStack {
                        Button("Tekrar dene") { coordinator.retryCurrent() }
                        Button("YouTube'da aç") { NSWorkspace.shared.open(YouTubeLinks.watchURL(err.videoId)) }
                        Button("Atla") { coordinator.skipCurrent() }.buttonStyle(.borderedProminent)
                    }
                }
                .padding(10)
                .background(Color.red.opacity(0.08), in: RoundedRectangle(cornerRadius: 8))
            }

            if session.kind == SessionKind.playlist {
                Divider()
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 2) {
                            ForEach(Array(session.items.enumerated()), id: \.offset) { i, id in
                                ItemRow(index: i, title: state.titleOf(id), current: i == state.currentIndex,
                                        watched: session.watched.contains(i))
                                    .id(i)
                            }
                        }
                    }
                    .onAppear { proxy.scrollTo(state.currentIndex, anchor: .center) }
                    .onChange(of: state.currentIndex) { i in withAnimation { proxy.scrollTo(i, anchor: .center) } }
                }
            } else {
                Spacer()
            }

            Button(role: .destructive) { showForceEnd = true } label: { Text("Oturumu zorla bitir…") }
                .buttonStyle(.plain).foregroundStyle(.red).font(.callout)
        }
        .padding(16)
    }
}

private struct ItemRow: View {
    let index: Int
    let title: String
    let current: Bool
    let watched: Bool

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: watched ? "checkmark.circle.fill" : (current ? "play.circle.fill" : "circle"))
                .foregroundStyle(watched ? onlineGreen : (current ? accent : .secondary))
            Text("\(index + 1).").font(.caption.monospacedDigit()).foregroundStyle(.secondary)
            Text(title).lineLimit(1).fontWeight(current ? .semibold : .regular)
            Spacer(minLength: 0)
        }
        .padding(.vertical, 5).padding(.horizontal, 6)
        .background(current ? Color.secondary.opacity(0.15) : .clear, in: RoundedRectangle(cornerRadius: 6))
    }
}

private struct StartPanel: View {
    let state: UiState
    let coordinator: Coordinator
    @Binding var showSettings: Bool
    @State private var link = ""

    private static let dateFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "tr_TR")
        f.dateStyle = .short
        f.timeStyle = .short
        return f
    }()

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if !state.paired {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Telefonla eşleştir").font(.headline)
                        Text("Telefonda kaldığın yerden devam etmek için eşleştirme QR kodunu Android uygulamasıyla okut.")
                            .font(.callout).foregroundStyle(.secondary)
                        Button("Eşleştir…") { showSettings = true }.buttonStyle(.borderedProminent).tint(accent)
                    }
                    .padding(12)
                    .background(accent.opacity(0.12), in: RoundedRectangle(cornerRadius: 10))
                }

                VStack(alignment: .leading, spacing: 8) {
                    Text("Yeni odak oturumu").font(.headline)
                    TextField("YouTube video ya da oynatma listesi linki", text: $link)
                        .textFieldStyle(.roundedBorder)
                        .onSubmit { submit() }
                    HStack {
                        Button {
                            if let s = NSPasteboard.general.string(forType: .string) { link = s }
                        } label: { Label("Yapıştır", systemImage: "doc.on.clipboard") }
                        Spacer()
                        Button("Başlat") { submit() }
                            .buttonStyle(.borderedProminent).tint(accent)
                            .disabled(link.trimmingCharacters(in: .whitespaces).isEmpty || state.busy != nil)
                    }
                    if let busy = state.busy {
                        HStack {
                            ProgressView().controlSize(.small)
                            Text(busy).font(.caption)
                            Spacer()
                            Button("İptal") { coordinator.cancelPendingStart() }.controlSize(.small)
                        }
                    }
                    Text("Oturum başladıktan sonra video (ya da liste) bitene kadar başka video açılamaz; bu kural eşleşmiş tüm cihazlarda geçerlidir.")
                        .font(.caption).foregroundStyle(.secondary)
                }

                if !state.history.isEmpty {
                    Divider()
                    Text("Geçmiş").font(.headline)
                    ForEach(state.history) { h in
                        VStack(alignment: .leading, spacing: 2) {
                            Text(h.title).lineLimit(1)
                            Text(historyLine(h)).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
            }
            .padding(16)
        }
    }

    private func submit() {
        coordinator.submitLink(link)
        link = ""
    }

    private func historyLine(_ h: HistoryEntry) -> String {
        let status = h.status == SessionStatus.completed ? "tamamlandı" : "sonlandırıldı"
        let count = h.kind == SessionKind.playlist ? "\(h.watchedCount)/\(h.count) video" : "video"
        let date = StartPanel.dateFormatter.string(from: Date(timeIntervalSince1970: Double(h.finishedAt) / 1000))
        return "\(count) · \(status) · \(date)"
    }
}

private struct ConfirmStartView: View {
    let pending: PendingStart
    let coordinator: Coordinator

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Label("Odak oturumu başlatılsın mı?", systemImage: "lock.fill").font(.title3.weight(.semibold))
            Text(pending.title.isEmpty ? "YouTube videosu" : pending.title).font(.headline)
            Text(pending.kind == SessionKind.playlist ? "\(pending.items.count) videoluk oynatma listesi" : "Tek video")
                .foregroundStyle(.secondary)
            Text("Oturum bitene kadar bu Mac'te ve eşleşmiş cihazlarda başka video açılamaz.")
                .font(.callout)
            HStack {
                Spacer()
                Button("Vazgeç") { coordinator.cancelPendingStart() }.keyboardShortcut(.cancelAction)
                Button("Başlat") { coordinator.confirmStart() }
                    .keyboardShortcut(.defaultAction).buttonStyle(.borderedProminent).tint(accent)
            }
        }
        .padding(24)
        .frame(width: 440)
    }
}

private struct ForceEndView: View {
    let coordinator: Coordinator
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Oturumu zorla bitir").font(.title3.weight(.semibold))
            Text("Odak oturumları video/liste bitene kadar sürer. Yine de bitirmek istiyorsan aşağıya \"bitir\" yaz.")
                .font(.callout)
            TextField("bitir", text: $text).textFieldStyle(.roundedBorder)
            HStack {
                Spacer()
                Button("Vazgeç") { dismiss() }.keyboardShortcut(.cancelAction)
                Button("Bitir") {
                    if coordinator.forceEnd(text) { dismiss() }
                }
                .disabled(!Coordinator.isEndConfirmation(text))
                .buttonStyle(.borderedProminent).tint(.red)
            }
        }
        .padding(24)
        .frame(width: 420)
    }
}

struct SettingsView: View {
    let state: UiState
    let coordinator: Coordinator
    @Environment(\.dismiss) private var dismiss
    @State private var codeInput = ""
    @State private var codeError: String?
    @State private var name = ""
    @State private var brokers = ""
    @State private var confirmUnpair = false

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text("Ayarlar").font(.title2.weight(.semibold))
                Spacer()
                Button("Kapat") { dismiss() }.keyboardShortcut(.cancelAction)
            }
            .padding(20)
            Divider()
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    pairingSection
                    Divider()
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Bu cihaz").font(.headline)
                        HStack {
                            TextField("Cihaz adı", text: $name).textFieldStyle(.roundedBorder)
                            Button("Kaydet") { coordinator.setDeviceName(name) }
                                .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty || name == state.deviceName)
                        }
                    }
                    Divider()
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Oynatma").font(.headline)
                        Picker("Varsayılan hız", selection: Binding(get: { state.defaultRate },
                                                                     set: { coordinator.setDefaultRate($0) })) {
                            ForEach(PlaybackRates.all, id: \.self) { r in
                                Text(r == 1 ? "Normal (1x)" : PlaybackRates.label(r)).tag(r)
                            }
                        }
                        .pickerStyle(.menu)
                        .frame(maxWidth: 280)
                        Text("Video bu Mac'te her başladığında (yeni video, kaldığın yerden devam, sonraki video) bu hızla oynar. İzlerken YouTube oynatıcısının menüsünden hızı değiştirirsen o hız oturum bitene kadar iki cihazda da korunur.")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    Divider()
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Senkronizasyon sunucuları").font(.headline)
                        Text("MQTT-over-WebSocket adresleri, satır başına bir tane. Tüm cihazlarda aynı olmalı. Sunucular yalnızca uçtan uca şifrelenmiş veriyi görür.")
                            .font(.caption).foregroundStyle(.secondary)
                        TextEditor(text: $brokers)
                            .font(.system(.body, design: .monospaced))
                            .frame(height: 64)
                            .overlay(RoundedRectangle(cornerRadius: 6).stroke(Color.secondary.opacity(0.3)))
                        HStack {
                            Button("Kaydet") { coordinator.setBrokers(brokers.components(separatedBy: .newlines)) }
                            Button("Varsayılanlar") { coordinator.setBrokers([]) }
                        }
                    }
                    Divider()
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Hakkında").font(.headline)
                        Text("Continue Watch \(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "dev")")
                            .font(.caption)
                        Text("Mac ve telefon arasında YouTube izleme senkronizasyonu. Veriler AES-256-GCM ile uçtan uca şifrelenir.")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
                .padding(20)
            }
        }
        .frame(width: 520, height: 700)
        .onAppear {
            name = state.deviceName
            brokers = state.brokers.joined(separator: "\n")
        }
        .onChange(of: state.brokers) { brokers = $0.joined(separator: "\n") }
        .alert("Eşleşme kaldırılsın mı?", isPresented: $confirmUnpair) {
            Button("Kaldır", role: .destructive) { coordinator.unpair() }
            Button("Vazgeç", role: .cancel) {}
        } message: {
            Text("Bu Mac artık diğer cihazlarla senkronize olmaz.")
        }
    }

    @ViewBuilder private var pairingSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Eşleştirme").font(.headline)
            if let code = state.pairingCode {
                HStack(alignment: .top, spacing: 16) {
                    if let img = qrImage(PairingCode.pairingURI(code)) {
                        Image(nsImage: img).interpolation(.none).resizable().frame(width: 170, height: 170)
                            .padding(8).background(Color.white, in: RoundedRectangle(cornerRadius: 8))
                    }
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Android uygulamasında Ayarlar → \"QR kodu tara\" ile bu kodu okut ya da kodu elle gir:")
                            .font(.callout)
                        Text(PairingCode.format(code)).font(.system(.title3, design: .monospaced).weight(.semibold))
                            .textSelection(.enabled)
                        Text("Sunucu bağlantısı: \(state.linksUp)/\(state.linksTotal)").font(.caption).foregroundStyle(.secondary)
                        if state.peers.isEmpty {
                            Text("Henüz başka cihaz görünmedi.").font(.caption).foregroundStyle(.secondary)
                        }
                        ForEach(state.peers, id: \.device) { p in
                            HStack(spacing: 6) {
                                Circle().fill(p.online ? onlineGreen : .gray).frame(width: 8, height: 8)
                                Text("\(p.name) (\(p.platform == "android" ? "Android" : "Mac")) · \(p.online ? "çevrimiçi" : "çevrimdışı")")
                                    .font(.callout)
                            }
                        }
                        Button("Eşleşmeyi kaldır") { confirmUnpair = true }
                    }
                }
            } else {
                Text("Telefonla eşleştirmek için bir kod oluştur ve Android uygulamasıyla QR kodu okut. Kod telefonda oluşturulduysa aşağıya gir.")
                    .font(.callout)
                Button("Eşleştirme kodu oluştur") { _ = coordinator.createPairing() }
                    .buttonStyle(.borderedProminent).tint(accent)
                HStack {
                    TextField("XXXXX-XXXXX-XXXXX-XXXXX", text: $codeInput).textFieldStyle(.roundedBorder)
                        .font(.system(.body, design: .monospaced))
                    Button("Eşleştir") {
                        codeError = coordinator.joinPairing(codeInput) ? nil : "Kod geçersiz: 20 karakter olmalı (0, 1, I, O yok)."
                    }
                }
                if let e = codeError { Text(e).font(.caption).foregroundStyle(.red) }
            }
        }
    }

    private func qrImage(_ text: String) -> NSImage? {
        guard let filter = CIFilter(name: "CIQRCodeGenerator") else { return nil }
        filter.setValue(Data(text.utf8), forKey: "inputMessage")
        filter.setValue("M", forKey: "inputCorrectionLevel")
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 8, y: 8)) else { return nil }
        let rep = NSCIImageRep(ciImage: output)
        let image = NSImage(size: rep.size)
        image.addRepresentation(rep)
        return image
    }
}
