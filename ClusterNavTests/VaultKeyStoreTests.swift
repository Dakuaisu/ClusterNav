import CryptoKit
import Foundation
import Testing
@testable import ClusterNav

@MainActor
struct VaultKeyStoreTests {
    /// A newly created key is reused until the rider explicitly deletes it.
    @Test func simulatorKeychainKeepsOneDeviceKey() async throws {
        let store = KeychainVaultKeyStore(service: "vault-test-\(UUID().uuidString)", account: "key")
        let initiallyExists = try await store.exists()
        #expect(!initiallyExists)
        let first = try await store.key(reason: "Open test documents")
        let second = try await store.key(reason: "Open test documents")
        let exists = try await store.exists()
        #expect(exists && first.bitCount == 256 && first == second)
        try await store.rebind(reason: "Rebind test documents")
        let rebound = try await store.key(reason: "Open test documents")
        #expect(rebound == first)
        try await store.delete()
        let afterDelete = try await store.exists()
        #expect(!afterDelete)
    }

    /// Two first unlocks in the same process must never create different vault keys.
    @Test func concurrentFirstUseReturnsTheSameKey() async throws {
        let store = KeychainVaultKeyStore(service: "vault-test-\(UUID().uuidString)", account: "key")
        async let first = store.key(reason: "Open test documents")
        async let second = store.key(reason: "Open test documents")
        let (a, b) = try await (first, second)
        #expect(a == b)
        try await store.delete()
    }

    /// An unavailable biometric state is unknown, not proof of a changed enrolment.
    @Test func biometricChangeRequiresTwoComparableStates() {
        let original = Data([1, 2]), changed = Data([1, 3])
        #expect(VaultBiometricState.compare(original, original) == .unchanged)
        #expect(VaultBiometricState.compare(original, changed) == .changed)
        #expect(VaultBiometricState.compare(nil, original) == .unknown)
        #expect(VaultBiometricState.compare(original, nil) == .unknown)
    }

    /// The operating system needs a purpose before allowing Face ID.
    @Test func faceIDUsageIsDeclared() {
        let reason = Bundle.main.object(forInfoDictionaryKey: "NSFaceIDUsageDescription") as? String
        #expect(reason == "ClusterNav uses Face ID to open the documents you keep in it.")
    }
}
