import CommonCrypto
import Foundation
import Security

/// Honda RoadSync. Link after ScooterLink, screens after OpenRideSync; see docs/protocol/provenance.md.
/// The firmware service beside these is never looked for.
enum HondaGATT {
    static let security = "592C1017-9C7B-4A35-ABA6-F268592FB8FC"
    static let securityControl = "4FA28B27-6938-48F8-980E-7C7C9ACC6C1E"
    static let securityAnswer = "EBB3656F-03A5-44CE-A22C-70CFCCF5E247"
    static let securityStatus = "A65B7152-589E-4933-A426-8F729BFAD439"
    static let assignment = "F0746E98-61D6-4570-BE7E-7635C65C21CB"
    static let assign = "4F5FBE6B-474B-4820-833F-95BFBF525D9F"
    static let screen = "D2E23443-F1AD-4293-A70B-A9FD163F7B00"
    static let buttons = "6C060578-D1D9-460A-B86F-EB97F01B2227"

    /// One byte a press, after ScooterLink's protocol notes; see docs/protocol/provenance.md. Nil for the volume, which is
    /// iOS's, and for 9 and 10, which only say whose screen is shown.
    static func button(_ byte: UInt8) -> HandlebarButton? {
        switch byte {
        case 0x01: .previous
        case 0x02: .next
        case 0x03: .back
        case 0x04: .select
        case 0x07: .mute
        case 0x08: .menu
        default: nil
        }
    }
}

struct HondaDriver: ClusterDriver {
    var profile: ClusterProfile { .honda }
    var keepaliveInterval: Duration { .seconds(8) }
    var keepaliveOnlyWhenQuiet: Bool { true }
    var repeatInterval: Duration { .seconds(3) }

    static func icon(_ maneuver: Maneuver) -> UInt8? {
        switch maneuver {
        case .straight: 39
        case .turnLeft: 53
        case .turnRight: 44
        case .slightLeft: 55
        case .slightRight: 46
        case .sharpLeft: 54
        case .sharpRight: 45
        case .uTurnLeft: 56
        case .uTurnRight: 47
        case .keepLeft, .forkLeft: 57
        case .keepRight, .forkRight: 48
        case .rampLeft: 59
        case .rampRight: 50
        case .merge: 42
        case .ferry: 78
        case .arrival: 40
        // Its pictures for these are numbered; what the numbers stand for isn't known.
        case .roundaboutClockwise, .roundaboutCounterClockwise, .ferryTrain, .unsupported: nil
        }
    }

    static func distance(_ metres: Int) -> String {
        let m = min(max(metres, 0), 99_999_999)
        return m < 1_000 ? "\(m) m" : "\(m / 1_000).\(m / 100 % 10) km"
    }

    /// The second byte is a number that `numbered` fills in.
    static func screen(_ icon: UInt8, _ text: String) -> [UInt8] {
        let text = GeneralStatusEncoder.utf8Prefix(text, maxBytes: 32)
        return [0x01, 0, 0x05, 0x0A] + Array("Navigating".utf8) + [0, 1, 4, 3, 1, 4, 1, 0, 5, 0, icon, 0, UInt8(text.count)] + text + [0, 0]
    }

    func display(_ g: ClusterGuidance) -> ClusterDisplay? {
        switch g.phase {
        case .rerouting: nil
        case .arrived: ClusterDisplay(name: "Destination", packets: [Self.screen(40, "0 m")])
        case .turn: Self.icon(g.maneuver).map { ClusterDisplay(name: g.maneuver.rawValue, packets: [Self.screen($0, Self.distance(g.stepMetres))]) }
        }
    }

    /// Pop-up, signs, pop-up, then the navigation menu without an arrow.
    var clear: [[UInt8]] {
        [[2, 0, 0, 0, 0], [3, 0, 0, 0], [2, 0, 0, 0, 0],
         [0x01, 0, 0x05, 0x0A] + Array("Navigation".utf8) + [0, 1, 4, 3, 1, 4, 1, 0, 2, 1, 2, 0, 0, 0]]
    }

    func keepalive(clock: ClusterClock, batteryBars: Int) -> [UInt8] { [0x0A, 1] }
    func numbered(_ packet: [UInt8], _ count: Int) -> [UInt8] {
        guard packet.count > 1 else { return packet }
        var b = packet
        b[1] = 0x70 + UInt8(count & 0x7F)
        return b
    }

    func session(key: [UInt8]?) -> (any ClusterSession)? { HondaSession(key: key) }
}

/// First pairing: the phone makes a key pair, the bike answers with a key of its own for this phone.
/// Later the phone shows it still has that. Nothing in it belongs to Honda's app.
struct HondaSession: ClusterSession {
    private enum Stage: Equatable { case status, exchange, proof, assigning(Int), screen(tries: Int), ready }
    private var stage = Stage.status
    private var key: [UInt8]?
    private var privateKey: Data?

    init(key: [UInt8]?) { self.key = key }

    static let notPaired = "This Honda is paired with another phone or app. Delete the phone pairing in the dashboard's Bluetooth menu, turn the ignition off and on, then connect again."
    private static let failed = "The Honda didn't accept this phone. Delete the phone pairing in the dashboard's Bluetooth menu and connect again."

    /// Which buttons and colours the screens may use, exactly as RoadSync registers them.
    static let assignments: [[UInt8]] = {
        let functions: [[UInt8]] = [[5, 1, 7, 0x80, 0], [6, 1, 7, 0x81, 0], [1, 2], [2, 2], [3, 2], [4, 2], [7, 2], [8, 2], [9, 2], [10, 2]]
        let colours: [UInt32] = [0xD64747, 0x38A843, 0x309A87, 0x247365, 0x0B2722, 0x7846A3, 0x57327A, 0x271637, 0x457AB1, 0x345C86, 0x121F2C,
                                 0xD8842B, 0xAA6927, 0x4C280A, 0x717171, 0x4B4B4B, 0x272727]
        return functions.enumerated().map { [1, UInt8($0 + 1), 0] + $1 }
            + colours.enumerated().map { [2, UInt8($0 + 11), 0, UInt8($0 + 2), UInt8($1 >> 16), UInt8($1 >> 8 & 0xFF), UInt8($1 & 0xFF)] }
    }()

    mutating func start() -> [ClusterStep] { [.read(HondaGATT.securityStatus)] }

    private mutating func prove(_ key: [UInt8]) -> [ClusterStep] {
        guard let proof = HondaCrypto.proof(key) else { return [.refuse(Self.failed)] }
        stage = .proof
        return [.write(proof, to: HondaGATT.securityControl, response: true), .read(HondaGATT.securityAnswer)]
    }

    private mutating func assign(_ index: Int) -> [ClusterStep] {
        guard index < Self.assignments.count else {
            stage = .screen(tries: 1)
            return [.write([3], to: HondaGATT.assign, response: false), .wait(milliseconds: 300), .write([0x0A, 0], to: HondaGATT.screen, response: false),
                    .timer(milliseconds: 5_000)]
        }
        stage = .assigning(index)
        return [.write(Self.assignments[index], to: HondaGATT.assign, response: false), .timer(milliseconds: 3_000)]
    }

    mutating func received(_ bytes: [UInt8], from characteristic: String) -> [ClusterStep] {
        switch (stage, characteristic) {
        case (.status, HondaGATT.securityStatus):
            if bytes == [1] { return key.map { prove($0) } ?? [.refuse(Self.notPaired)] }
            guard let made = HondaCrypto.makeKey() else { return [.refuse(Self.failed)] }
            privateKey = made.key
            stage = .exchange
            return [.write([2] + made.modulus, to: HondaGATT.securityControl, response: true), .read(HondaGATT.securityAnswer)]
        case (.exchange, HondaGATT.securityAnswer):
            guard let privateKey, let received = HondaCrypto.sharedKey(bytes, privateKey: privateKey) else { return [.refuse(Self.failed)] }
            key = received
            self.privateKey = nil
            return prove(received)
        case (.proof, HondaGATT.securityAnswer):
            guard let key, HondaCrypto.isAccepted(bytes, key) else { return [.refuse(Self.failed)] }
            return [.remember(key), .listen(HondaGATT.assign), .listen(HondaGATT.buttons), .listen(HondaGATT.screen)] + assign(0)
        case (.assigning(let index), HondaGATT.assign):
            guard bytes.count >= 4, Array(bytes[0...2]) == Array(Self.assignments[index][0...2]) else { return [] }
            // 13: already registered since the ignition was turned on.
            return bytes[3] == 1 || bytes[3] == 13 ? assign(index + 1) : [.refuse("This Honda's dashboard didn't accept the app's screens.")]
        case (.screen, HondaGATT.screen):
            guard bytes.count >= 3, bytes[0] == 0x0A, bytes[2] == 1 else { return [] }
            stage = .ready
            return [.ready]
        case (.ready, HondaGATT.buttons):
            guard bytes.count == 1, let button = HondaGATT.button(bytes[0]) else { return [] }
            return [.button(HandlebarEvent(button, .tap))]
        default:
            return []
        }
    }

    mutating func timedOut() -> [ClusterStep] {
        switch stage {
        case .assigning: return [.refuse("This Honda's dashboard stopped answering. Turn the ignition off and on, then connect again.")]
        case .screen(let tries) where tries < 3:
            stage = .screen(tries: tries + 1)
            return [.write([0x0A, UInt8(tries)], to: HondaGATT.screen, response: false), .timer(milliseconds: 5_000)]
        case .screen: return [.refuse("Switch the Honda's dashboard to its phone screen with the Mode button, then connect again.")]
        default: return []
        }
    }
}

enum HondaCrypto {
    static func crc(_ bytes: [UInt8]) -> [UInt8] {
        var crc: UInt16 = 0
        for byte in bytes {
            crc ^= UInt16(byte)
            for _ in 0..<8 { crc = crc & 1 == 1 ? crc >> 1 ^ 0xA001 : crc >> 1 }
        }
        return [UInt8(crc & 0xFF), UInt8(crc >> 8)]
    }

    /// The size is what the bike takes. The key is used for this one exchange, over an already paired link.
    static func makeKey() -> (key: Data, modulus: [UInt8])? {
        guard let key = SecKeyCreateRandomKey([kSecAttrKeyType: kSecAttrKeyTypeRSA, kSecAttrKeySizeInBits: 1_024] as CFDictionary, nil),
              let data = SecKeyCopyExternalRepresentation(key, nil) as Data?, let modulus = modulus(key) else { return nil }
        return (data, modulus)
    }

    /// 128 bytes out of SEQUENCE { INTEGER modulus, INTEGER exponent }.
    private static func modulus(_ key: SecKey) -> [UInt8]? {
        guard let open = SecKeyCopyPublicKey(key), let data = SecKeyCopyExternalRepresentation(open, nil) as Data? else { return nil }
        let der = [UInt8](data), start: [UInt8] = [0x02, 0x81, 0x81, 0x00]
        guard der.count >= 135, Array(der[3..<7]) == start else { return nil }
        return Array(der[7..<135])
    }

    /// Padding, 16 bytes of key at 110, and their checksum.
    static func sharedKey(_ answer: [UInt8], privateKey: Data) -> [UInt8]? {
        let kind = [kSecAttrKeyType: kSecAttrKeyTypeRSA, kSecAttrKeyClass: kSecAttrKeyClassPrivate] as CFDictionary
        guard answer.count == 128, let key = SecKeyCreateWithData(privateKey as CFData, kind, nil),
              let plain = SecKeyCreateDecryptedData(key, .rsaEncryptionRaw, Data(answer) as CFData, nil) as Data?, plain.count == 128 else { return nil }
        let bytes = [UInt8](plain), shared = Array(bytes[110..<126])
        return crc(shared) == Array(bytes[126...]) ? shared : nil
    }

    static func proof(_ key: [UInt8]) -> [UInt8]? { aes(kCCEncrypt, key, [3] + crc([3])).map { [1, 0] + $0 } }

    static func isAccepted(_ answer: [UInt8], _ key: [UInt8]) -> Bool {
        guard answer.count > 2, let plain = aes(kCCDecrypt, key, Array(answer[2...])) else { return false }
        return plain.first == 1
    }

    static func aes(_ operation: Int, _ key: [UInt8], _ input: [UInt8]) -> [UInt8]? {
        var output = [UInt8](repeating: 0, count: input.count + kCCBlockSizeAES128), count = 0
        let status = CCCrypt(CCOperation(operation), CCAlgorithm(kCCAlgorithmAES), CCOptions(kCCOptionECBMode | kCCOptionPKCS7Padding),
                             key, key.count, nil, input, input.count, &output, output.count, &count)
        return status == kCCSuccess ? Array(output.prefix(count)) : nil
    }
}
