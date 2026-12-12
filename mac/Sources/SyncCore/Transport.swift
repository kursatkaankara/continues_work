import Foundation

public protocol TransportListener: AnyObject {
    func onLinkUp(_ linkId: Int)
    func onLinkDown(_ linkId: Int)
    func onMessage(_ linkId: Int, topic: String, payload: Data)
}

/// One or more broker links. Implementations may call the listener from any thread.
public protocol Transport: AnyObject {
    var linkCount: Int { get }
    func start(subscribeFilter: String, will: @escaping () -> MqttCodec.Will, listener: TransportListener)
    func publish(topic: String, payload: Data, retain: Bool, linkId: Int?)
    func stop(finalMessages: [(String, Data)])
}

/// Publishes to and subscribes on every configured broker at the same time.
public final class MqttTransport: Transport {
    private let urls: [URL]
    private var links: [MqttLink] = []
    private let lock = NSLock()

    public init(urls: [String]) {
        self.urls = urls.compactMap { URL(string: $0) }
    }

    public var linkCount: Int { urls.count }

    public func start(subscribeFilter: String, will: @escaping () -> MqttCodec.Will, listener: TransportListener) {
        lock.lock()
        let old = links
        links = urls.enumerated().map { MqttLink(id: $0.offset, url: $0.element, listener: listener) }
        let current = links
        lock.unlock()
        old.forEach { $0.stop(finalMessages: []) }
        current.forEach { $0.start(filter: subscribeFilter, will: will) }
    }

    public func publish(topic: String, payload: Data, retain: Bool, linkId: Int?) {
        lock.lock()
        let current = links
        lock.unlock()
        for l in current where linkId == nil || l.id == linkId { l.publish(topic: topic, payload: payload, retain: retain) }
    }

    public func stop(finalMessages: [(String, Data)]) {
        lock.lock()
        let current = links
        links = []
        lock.unlock()
        current.forEach { $0.stop(finalMessages: finalMessages) }
    }
}

/// A single MQTT 3.1.1 connection over a WebSocket with automatic reconnect.
/// All state lives on a private serial queue.
final class MqttLink: NSObject, URLSessionWebSocketDelegate {
    static let keepAlive = 30
    static let pingEvery: TimeInterval = 20
    static let deadAfter: TimeInterval = 50
    static let handshakeTimeout: TimeInterval = 15
    static let maxBackoff: TimeInterval = 30

    let id: Int
    private let url: URL
    private weak var listener: TransportListener?
    private let queue: DispatchQueue
    private var session: URLSession!
    private var task: URLSessionWebSocketTask?
    private var generation = 0
    private var running = false
    private var up = false
    private var decoder = MqttCodec.Decoder()
    private var backoff: TimeInterval = 1
    private var lastRx = Date()
    private var lastPing = Date()
    private var nextPacketId = 1
    private var filter = ""
    private var willProvider: () -> MqttCodec.Will = { MqttCodec.Will(topic: "", payload: Data()) }
    private var timer: DispatchSourceTimer?

    init(id: Int, url: URL, listener: TransportListener) {
        self.id = id
        self.url = url
        self.listener = listener
        self.queue = DispatchQueue(label: "cw.mqtt.link.\(id)")
        super.init()
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 20
        config.waitsForConnectivity = false
        let delegateQueue = OperationQueue()
        delegateQueue.underlyingQueue = queue
        delegateQueue.maxConcurrentOperationCount = 1
        session = URLSession(configuration: config, delegate: self, delegateQueue: delegateQueue)
    }

    func start(filter: String, will: @escaping () -> MqttCodec.Will) {
        queue.async {
            guard !self.running else { return }
            self.running = true
            self.filter = filter
            self.willProvider = will
            self.backoff = 1
            self.connect()
        }
    }

    func publish(topic: String, payload: Data, retain: Bool) {
        queue.async {
            guard self.up, let t = self.task else { return }
            let pid = self.nextPacketId
            self.nextPacketId = self.nextPacketId >= 65535 ? 1 : self.nextPacketId + 1
            t.send(.data(MqttCodec.publish(topic: topic, payload: payload, qos: 1, retain: retain, packetId: pid))) { _ in }
        }
    }

    func stop(finalMessages: [(String, Data)]) {
        queue.async {
            self.running = false
            self.generation += 1
            self.timer?.cancel()
            self.timer = nil
            if let t = self.task {
                if self.up {
                    for (topic, payload) in finalMessages {
                        t.send(.data(MqttCodec.publish(topic: topic, payload: payload, qos: 0, retain: true))) { _ in }
                    }
                    t.send(.data(MqttCodec.disconnect())) { _ in
                        t.cancel(with: .normalClosure, reason: nil)
                    }
                } else {
                    t.cancel(with: .goingAway, reason: nil)
                }
            }
            self.task = nil
            self.up = false
            let s = self.session
            self.queue.asyncAfter(deadline: .now() + 2) { s?.invalidateAndCancel() }
        }
    }

    // MARK: - connection (on queue)

    private func connect() {
        generation += 1
        let gen = generation
        decoder = MqttCodec.Decoder()
        up = false
        lastRx = Date()
        let t = session.webSocketTask(with: url, protocols: ["mqtt"])
        t.maximumMessageSize = 4 * 1024 * 1024
        task = t
        t.resume()
        receive(t, gen)

        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + 5, repeating: 5)
        timer.setEventHandler { [weak self] in self?.tick(gen) }
        timer.resume()
        self.timer?.cancel()
        self.timer = timer
    }

    private func tick(_ gen: Int) {
        guard gen == generation, let t = task else { return }
        let silent = Date().timeIntervalSince(lastRx)
        if silent > (up ? MqttLink.deadAfter : MqttLink.handshakeTimeout) {
            t.cancel(with: .goingAway, reason: nil)
            drop(gen)
            return
        }
        if up && Date().timeIntervalSince(lastPing) >= MqttLink.pingEvery {
            lastPing = Date()
            t.send(.data(MqttCodec.pingReq())) { _ in }
        }
    }

    private func receive(_ t: URLSessionWebSocketTask, _ gen: Int) {
        t.receive { [weak self] result in
            guard let self = self else { return }
            self.queue.async {
                guard gen == self.generation else { return }
                switch result {
                case .success(.data(let d)):
                    self.handle(d, t, gen)
                    if gen == self.generation { self.receive(t, gen) }
                case .success:
                    self.receive(t, gen)
                case .failure:
                    self.drop(gen)
                }
            }
        }
    }

    private func handle(_ data: Data, _ t: URLSessionWebSocketTask, _ gen: Int) {
        lastRx = Date()
        let packets: [MqttCodec.Packet]
        do {
            packets = try decoder.feed(data)
        } catch {
            t.cancel(with: .protocolError, reason: nil)
            drop(gen)
            return
        }
        for p in packets {
            switch p {
            case .connAck(_, let rc):
                if rc != 0 {
                    t.cancel(with: .goingAway, reason: nil)
                    drop(gen)
                    return
                }
                t.send(.data(MqttCodec.subscribe(packetId: 1, filter: filter, qos: 1))) { _ in }
            case .subAck:
                up = true
                backoff = 1
                lastPing = Date()
                listener?.onLinkUp(id)
            case .publish(let topic, let payload, let qos, _, let pid):
                if qos == 1 { t.send(.data(MqttCodec.pubAck(pid))) { _ in } }
                listener?.onMessage(id, topic: topic, payload: payload)
            default:
                break
            }
        }
    }

    private func drop(_ gen: Int) {
        guard gen == generation else { return }
        generation += 1
        let wasUp = up
        up = false
        task = nil
        timer?.cancel()
        timer = nil
        if running {
            let delay = backoff
            backoff = min(backoff * 2, MqttLink.maxBackoff)
            queue.asyncAfter(deadline: .now() + delay) { [weak self] in
                guard let self = self, self.running, self.task == nil else { return }
                self.connect()
            }
        }
        if wasUp { listener?.onLinkDown(id) }
    }

    // MARK: - URLSessionWebSocketDelegate (called on queue)

    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didOpenWithProtocol protocol: String?) {
        guard webSocketTask === task else { return }
        lastRx = Date()
        let clientId = "cw-" + (0..<8).map { _ in String(format: "%02x", UInt8.random(in: 0...255)) }.joined()
        webSocketTask.send(.data(MqttCodec.connect(clientId: clientId, keepAlive: MqttLink.keepAlive, will: willProvider()))) { _ in }
    }

    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didCloseWith closeCode: URLSessionWebSocketTask.CloseCode, reason: Data?) {
        guard webSocketTask === task else { return }
        drop(generation)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard task === self.task else { return }
        drop(generation)
    }
}
