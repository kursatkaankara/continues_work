import CryptoKit
import Foundation

/// Pairing code rules (protocol §1).
public enum PairingCode {
    public static let alphabet = Array("23456789ABCDEFGHJKLMNPQRSTUVWXYZ")
    public static let length = 20

    public static func generate() -> String {
        var rng = SystemRandomNumberGenerator()
        return String((0..<length).map { _ in alphabet[Int(rng.next(upperBound: UInt32(alphabet.count)))] })
    }

    /// Returns the canonical code or nil when the input is not a valid code.
    public static func normalize(_ input: String) -> String? {
        let s = String(input.filter { !$0.isWhitespace && $0 != "-" }).uppercased()
        guard s.count == length, s.allSatisfy({ alphabet.contains($0) }) else { return nil }
        return s
    }

    public static func format(_ code: String) -> String {
        var parts: [String] = []
        var current = ""
        for ch in code {
            current.append(ch)
            if current.count == 5 { parts.append(current); current = "" }
        }
        if !current.isEmpty { parts.append(current) }
        return parts.joined(separator: "-")
    }

    public static func pairingURI(_ code: String) -> String { "cwatch://pair?code=\(code)" }

    /// Accepts a scanned QR payload (cwatch://pair?code=...) or a typed code.
    public static func fromScan(_ text: String) -> String? {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if t.lowercased().hasPrefix("cwatch://") {
            guard let comps = URLComponents(string: t),
                  let code = comps.queryItems?.first(where: { $0.name == "code" })?.value else { return nil }
            return normalize(code)
        }
        return normalize(t)
    }
}

/// Key/topic derivation and the AES-GCM envelope (protocol §2, §3).
public final class ChannelCrypto {
    public static let version: UInt8 = 1
    public let key: SymmetricKey
    public let keyData: Data
    public let topicId: String
    public var topicBase: String { "cwsync/v1/\(topicId)" }

    public init(code: String) {
        keyData = Data(SHA256.hash(data: Data("cwsync-v1-key|\(code)".utf8)))
        key = SymmetricKey(data: keyData)
        topicId = String(Data(SHA256.hash(data: Data("cwsync-v1-topic|\(code)".utf8))).hexString.prefix(32))
    }

    public func seal(_ plaintext: Data, nonce: Data? = nil) -> Data {
        do {
            let n = try nonce.map { try AES.GCM.Nonce(data: $0) } ?? AES.GCM.Nonce()
            let box = try AES.GCM.seal(plaintext, using: key, nonce: n)
            var out = Data([ChannelCrypto.version])
            n.withUnsafeBytes { out.append(contentsOf: $0) }
            out.append(box.ciphertext)
            out.append(box.tag)
            return out
        } catch {
            return Data()
        }
    }

    public func open(_ envelope: Data) -> Data? {
        let bytes = [UInt8](envelope)
        guard bytes.count >= 1 + 12 + 16, bytes[0] == ChannelCrypto.version else { return nil }
        do {
            let nonce = try AES.GCM.Nonce(data: Data(bytes[1..<13]))
            let ct = Data(bytes[13..<(bytes.count - 16)])
            let tag = Data(bytes[(bytes.count - 16)...])
            let box = try AES.GCM.SealedBox(nonce: nonce, ciphertext: ct, tag: tag)
            return try AES.GCM.open(box, using: key)
        } catch {
            return nil
        }
    }
}

public extension Data {
    var hexString: String { map { String(format: "%02x", $0) }.joined() }

    init?(hex: String) {
        var data = Data()
        var idx = hex.startIndex
        while idx < hex.endIndex {
            let next = hex.index(idx, offsetBy: 2, limitedBy: hex.endIndex) ?? hex.endIndex
            guard let b = UInt8(hex[idx..<next], radix: 16) else { return nil }
            data.append(b)
            idx = next
        }
        self = data
    }
}
