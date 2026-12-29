import Foundation
import LocalAuthentication

enum VaultBiometricState: Sendable, Equatable {
    case unknown, unchanged, changed

    static func compare(_ saved: Data?, _ current: Data?) -> Self {
        guard let saved, let current else { return .unknown }
        return saved == current ? .unchanged : .changed
    }
}

struct VaultBiometricFingerprint: Codable, Equatable, Sendable {
    let hash: Data?
    let api: Int
    let system: Int

    func compared(with other: Self) -> VaultBiometricState {
        guard api == other.api, system == other.system else { return .unknown }
        return VaultBiometricState.compare(hash, other.hash)
    }

    static func read(_ context: LAContext) -> Self {
        let available = context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: nil)
        let system = ProcessInfo.processInfo.operatingSystemVersion.majorVersion
        if #available(iOS 18, *) {
            return Self(hash: available ? context.domainState.biometry.stateHash : nil, api: 18, system: system)
        }
        return Self(hash: available ? context.evaluatedPolicyDomainState : nil, api: 17, system: system)
    }
}
