import Foundation

enum VaultBiometricState: Sendable, Equatable {
    case unknown, unchanged, changed

    static func compare(_ saved: Data?, _ current: Data?) -> Self {
        guard let saved, let current else { return .unknown }
        return saved == current ? .unchanged : .changed
    }
}
