import CryptoKit
import Foundation
import LocalAuthentication
import Security
import Testing
@testable import ClusterNav

@MainActor
struct VaultKeyStoreTests {
    @Test func failedRebindRemovesOnlyTheUnverifiedReplacement() async throws {
        let service = "vault-test-\(UUID())"
        let query: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: service]
        defer { SecItemDelete(query as CFDictionary) }
        let original = KeychainVaultKeyStore(service: service)
        let key = try await original.key(reason: "Open documents")
        func accounts() throws -> [String] {
            var request = query
            request[kSecReturnAttributes] = true
            request[kSecMatchLimit] = kSecMatchLimitAll
            var result: CFTypeRef?
            try #require(SecItemCopyMatching(request as CFDictionary, &result) == errSecSuccess)
            let rows = try #require(result as? [[String: Any]])
            return rows.compactMap { $0[kSecAttrAccount as String] as? String }
        }
        let before = try accounts()
        let store = KeychainVaultKeyStore(service: service, copyMatching: { request, result in
            if let account = request[kSecAttrAccount] as? String, !before.contains(account) { return errSecUserCanceled }
            return SecItemCopyMatching(request as CFDictionary, &result)
        })
        await #expect(throws: VaultKeyError.self) { try await store.rebind(reason: "Update Face ID") }
        #expect(try accounts() == before)
        #expect(try await original.key(reason: "Open documents") == key)
    }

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

    @Test func simulatorReopensAndRebindsKeyWhenSlotAttributesRequireAuthentication() async throws {
        let service = "vault-test-\(UUID().uuidString)"
        defer {
            let query: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: service]
            SecItemDelete(query as CFDictionary)
        }
        let original = KeychainVaultKeyStore(service: service, readBiometry: { _ in
            VaultBiometricFingerprint(hash: Data([1]), api: 18, system: 27)
        })
        let key = try await original.key(reason: "Create test documents")
        let store = KeychainVaultKeyStore(service: service, copyMatching: { query, result in
            let context = query[kSecUseAuthenticationContext] as? LAContext
            if query[kSecReturnAttributes] as? Bool == true, context?.interactionNotAllowed == true {
                return errSecInteractionNotAllowed
            }
            return SecItemCopyMatching(query as CFDictionary, &result)
        }, readBiometry: { _ in
            VaultBiometricFingerprint(hash: Data([2]), api: 18, system: 27)
        })

        let reopened = try await store.key(reason: "Open test documents")
        #expect(reopened == key && store.biometricState == .changed)
        #expect(try await store.exists())
        try await store.rebind(reason: "Rebind test documents")
        let rebound = try await store.key(reason: "Open test documents")
        #expect(rebound == key && store.biometricState == .unchanged)
        try await store.delete()
        #expect(!(try await original.exists()))
    }

    @Test func cancelledSlotDiscoveryDoesNotGenerateAnotherKey() async throws {
        let service = "vault-test-\(UUID().uuidString)"
        let query: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: service]
        defer { SecItemDelete(query as CFDictionary) }
        let original = KeychainVaultKeyStore(service: service)
        let key = try await original.key(reason: "Create test documents")
        let store = KeychainVaultKeyStore(service: service, copyMatching: { request, result in
            if request[kSecReturnAttributes] as? Bool == true {
                let context = request[kSecUseAuthenticationContext] as? LAContext
                return context?.interactionNotAllowed == true ? errSecInteractionNotAllowed : errSecUserCanceled
            }
            return SecItemCopyMatching(request as CFDictionary, &result)
        })

        #expect(try await store.exists())
        do {
            _ = try await store.key(reason: "Open test documents")
            Issue.record("Cancelled discovery returned a key")
        } catch let error as VaultKeyError {
            #expect(error == .keychain(errSecUserCanceled))
        }
        var attributes = query
        attributes[kSecReturnAttributes] = true
        attributes[kSecMatchLimit] = kSecMatchLimitAll
        var result: CFTypeRef?
        let status = SecItemCopyMatching(attributes as CFDictionary, &result)
        #expect(status == errSecSuccess)
        #expect((result as? [[String: Any]])?.count == 1)
        let reopened = try await original.key(reason: "Retry opening test documents")
        #expect(reopened == key)
        try await store.delete()
        #expect(!(try await original.exists()))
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

    /// A new enrolment is offered once, including across fresh vault sessions.
    @Test func theRebindOfferSurvivesReopening() async throws {
        let service = "vault-test-\(UUID().uuidString)"
        let original = KeychainVaultKeyStore(service: service, readBiometry: { _ in
            VaultBiometricFingerprint(hash: Data([1]), api: 18, system: 27)
        })
        let key = try await original.key(reason: "Open test documents")
        let changed = KeychainVaultKeyStore(service: service, readBiometry: { _ in
            VaultBiometricFingerprint(hash: Data([2]), api: 18, system: 27)
        })
        let opened = try await changed.key(reason: "Open test documents")
        #expect(opened == key)
        #expect(try await changed.takeBiometricRebindOffer())
        let reopened = KeychainVaultKeyStore(service: service, readBiometry: { _ in
            VaultBiometricFingerprint(hash: Data([2]), api: 18, system: 27)
        })
        _ = try await reopened.key(reason: "Open test documents")
        #expect(!(try await reopened.takeBiometricRebindOffer()))
        try await reopened.rebind(reason: "Rebind test documents")
        let rebound = try await reopened.key(reason: "Open test documents")
        #expect(rebound == key && reopened.biometricState == .unchanged)
        try await reopened.delete()
    }

    /// The operating system needs a purpose before allowing Face ID.
    @Test func faceIDUsageIsDeclared() {
        let reason = Bundle.main.object(forInfoDictionaryKey: "NSFaceIDUsageDescription") as? String
        #expect(reason == "ClusterNav uses Face ID to open the documents you keep in it.")
    }
}
