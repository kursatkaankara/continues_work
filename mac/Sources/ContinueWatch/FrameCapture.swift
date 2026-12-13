import AppKit
import Combine
import SyncCore
import WebKit

/// Turns a snapshot of the player into a small JPEG of the video picture.
enum FrameCapture {
    static let maxWidth = 640
    static let maxBytes = 120_000

    struct Output {
        let jpeg: Data?
        let analysis: FrameAnalysis.Result?
        let pixelSize: CGSize
    }

    static func capture(_ webView: WKWebView, completion: @escaping (Output) -> Void) {
        guard webView.window != nil, webView.bounds.width > 10, webView.bounds.height > 10 else {
            completion(Output(jpeg: nil, analysis: nil, pixelSize: .zero))
            return
        }
        let config = WKSnapshotConfiguration()
        config.snapshotWidth = NSNumber(value: Double(min(CGFloat(maxWidth), webView.bounds.width)))
        webView.takeSnapshot(with: config) { image, error in
            if let error = error { NSLog("ContinueWatch snapshot failed: %@", error.localizedDescription) }
            guard let image = image, let cg = image.cgImage(forProposedRect: nil, context: nil, hints: nil) else {
                completion(Output(jpeg: nil, analysis: nil, pixelSize: .zero))
                return
            }
            let (jpeg, analysis) = encode(cg)
            completion(Output(jpeg: jpeg, analysis: analysis, pixelSize: CGSize(width: cg.width, height: cg.height)))
        }
    }

    /// Crops black bars, rejects empty frames and encodes at most `maxWidth` pixels wide.
    static func encode(_ image: CGImage) -> (Data?, FrameAnalysis.Result?) {
        let sw = 64, sh = 36
        var lum = [UInt8](repeating: 0, count: sw * sh)
        let drawn: Bool = lum.withUnsafeMutableBytes { buf in
            guard let ctx = CGContext(data: buf.baseAddress, width: sw, height: sh, bitsPerComponent: 8, bytesPerRow: sw,
                                      space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return false }
            ctx.interpolationQuality = .medium
            ctx.draw(image, in: CGRect(x: 0, y: 0, width: sw, height: sh))
            return true
        }
        guard drawn else { return (nil, nil) }
        let a = FrameAnalysis.analyze(lum, width: sw, height: sh)
        guard a.usable else { return (nil, a) }

        let w = Double(image.width), h = Double(image.height)
        let crop = CGRect(x: (a.left * w).rounded(), y: (a.top * h).rounded(),
                          width: ((a.right - a.left) * w).rounded(), height: ((a.bottom - a.top) * h).rounded())
        guard let cropped = image.cropping(to: crop) else { return (nil, a) }
        let outW = min(maxWidth, cropped.width)
        let outH = max(1, Int((Double(cropped.height) * Double(outW) / Double(cropped.width)).rounded()))
        guard let ctx = CGContext(data: nil, width: outW, height: outH, bitsPerComponent: 8, bytesPerRow: 0,
                                  space: CGColorSpaceCreateDeviceRGB(),
                                  bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return (nil, a) }
        ctx.interpolationQuality = .high
        ctx.draw(cropped, in: CGRect(x: 0, y: 0, width: outW, height: outH))
        guard let scaled = ctx.makeImage() else { return (nil, a) }
        let rep = NSBitmapImageRep(cgImage: scaled)
        for quality in [0.75, 0.55, 0.4] {
            if let data = rep.representation(using: .jpeg, properties: [.compressionFactor: quality]), data.count <= maxBytes {
                return (data, a)
            }
        }
        return (nil, a)
    }
}

/// Shares a still of the scene every now and then while this Mac plays, so the
/// Android widget can show where playback is. Captured only while playing: a paused
/// embed is covered by YouTube's overlays.
final class FrameSharer {
    static let firstDelay: TimeInterval = 4
    static let interval: TimeInterval = 20

    private let webView: WKWebView
    private let coordinator: Coordinator
    private var timer: Timer?
    private var cancellable: AnyCancellable?

    init(webView: WKWebView, coordinator: Coordinator) {
        self.webView = webView
        self.coordinator = coordinator
        cancellable = coordinator.$state
            .map { $0.localPlaying ? $0.currentVideoId : nil }
            .removeDuplicates()
            .sink { [weak self] video in self?.restart(playing: video != nil) }
    }

    private func restart(playing: Bool) {
        timer?.invalidate()
        timer = nil
        guard playing else { return }
        // First still once YouTube's start-up overlays (title, controls) have faded.
        timer = Timer.scheduledTimer(withTimeInterval: FrameSharer.firstDelay, repeats: false) { [weak self] _ in
            guard let self = self else { return }
            self.share()
            self.timer = Timer.scheduledTimer(withTimeInterval: FrameSharer.interval, repeats: true) { [weak self] _ in self?.share() }
        }
    }

    private func share() {
        let st = coordinator.state
        guard st.localPlaying, let videoId = st.currentVideoId, let pb = st.playback, pb.device == st.deviceId else { return }
        let position = estimatePosition(pb, now: Int64(Date().timeIntervalSince1970 * 1000))
        FrameCapture.capture(webView) { [weak self] out in
            guard let self = self, let jpeg = out.jpeg else { return }
            self.coordinator.publishFrame(jpeg: jpeg, videoId: videoId, position: position)
        }
    }
}
