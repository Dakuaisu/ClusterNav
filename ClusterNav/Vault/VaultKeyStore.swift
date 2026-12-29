import CryptoKit
import Foundation
import LocalAuthentication
import Security

enum VaultKeyError: Error, Equatable {
    case accessControlUnavailable
    case keychain(OSStatus)
    case invalidKey
    case invalidMetadata
}

protocol VaultKeyStore: Sendable {
    func key(reason: String) async throws -> SymmetricKey
    func exists() async throws -> Bool
    func delete() async throws
    func rebind(reason: String) async throws
    var biometricState: VaultBiometricState { get }
}

final class KeychainVaultKeyStore: VaultKeyStore, @unchecked Sendable {
    private struct Fingerprint: Codable, Sendable {
        let hash: Data?
        let api: Int
        let system: Int

        func compared(with other: Fingerprint) -> VaultBiometricState {
            guard api == other.api, system == other.system else { return .unknown }
            return VaultBiometricState.compare(hash, other.hash)
        }
    }

    private struct Metadata: Codable, Sendable {
        var ready: Bool
        let generation: Int
        let fingerprint: Fingerprint
    }

    private struct Slot: Sendable {
        let account: String
        let metadata: Metadata
    }

    private static let queue = DispatchQueue(label: "ClusterNav.vault.keychain", qos: .userInitiated)
    private let service: String
    private let account: String
    private let stateLock = NSLock()
    private var lastState: VaultBiometricState = .unknown

    init(service: String = "com.n250ride.vault", account: String = "key") {
        self.service = service
        self.account = account
    }

    var biometricState: VaultBiometricState {
        stateLock.lock()
        defer { stateLock.unlock() }
        return lastState
    }

    func key(reason: String) async throws -> SymmetricKey {
        try await perform {
            let slots = try self.slots()
            if let slot = self.preferred(slots) {
                let context = self.context(reason: reason)
                let data = try self.read(slot, context: context)
                if !slot.metadata.ready { try self.markReady(slot, context: context) }
                self.setState(slot.metadata.fingerprint.compared(with: self.fingerprint(context)))
                return SymmetricKey(data: data)
            }
            let key = SymmetricKey(size: .bits256)
            let data = key.withUnsafeBytes { Data($0) }
            let context = self.context(reason: reason)
            let slot = try self.add(data, generation: 0, context: context)
            guard try self.read(slot, context: context) == data else { throw VaultKeyError.invalidKey }
            try self.markReady(slot, context: context)
            self.setState(slot.metadata.fingerprint.compared(with: self.fingerprint(context)))
            return key
        }
    }

    func exists() async throws -> Bool {
        try await perform { try !self.slots().isEmpty }
    }

    func delete() async throws {
        try await perform {
            for slot in try self.slots() { try self.delete(slot) }
            self.setState(.unknown)
        }
    }

    func rebind(reason: String) async throws {
        try await perform {
            let slots = try self.slots()
            guard let old = self.preferred(slots), old.metadata.generation < Int.max else { throw VaultKeyError.invalidKey }
            let context = self.context(reason: reason)
            let data = try self.read(old, context: context)
            let replacement = try self.add(data, generation: old.metadata.generation + 1, context: context)
            guard try self.read(replacement, context: context) == data else { throw VaultKeyError.invalidKey }
            try self.markReady(replacement, context: context)
            self.setState(replacement.metadata.fingerprint.compared(with: self.fingerprint(context)))
            for slot in slots { try self.delete(slot) }
        }
    }

    private func perform<T: Sendable>(_ work: @escaping @Sendable () throws -> T) async throws -> T {
        try await withCheckedThrowingContinuation { continuation in
            Self.queue.async {
                do { continuation.resume(returning: try work()) }
                catch { continuation.resume(throwing: error) }
            }
        }
    }

    private func setState(_ value: VaultBiometricState) {
        stateLock.lock()
        defer { stateLock.unlock() }
        lastState = value
    }

    private func context(reason: String) -> LAContext {
        let context = LAContext()
        context.localizedReason = reason
        return context
    }

    private func fingerprint(_ context: LAContext) -> Fingerprint {
        var error: NSError?
        let available = context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: &error)
        let hash: Data?
        let api: Int
        if #available(iOS 18, *) {
            api = 18
            hash = available ? context.domainState.biometry.stateHash : nil
        } else {
            api = 17
            hash = available ? context.evaluatedPolicyDomainState : nil
        }
        return Fingerprint(hash: hash, api: api, system: ProcessInfo.processInfo.operatingSystemVersion.majorVersion)
    }

    private func query(_ account: String? = nil) -> [CFString: Any] {
        var query: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: service,
                                      kSecAttrSynchronizable: false]
        if let account { query[kSecAttrAccount] = account }
        return query
    }

    private func slots() throws -> [Slot] {
        let context = LAContext()
        context.interactionNotAllowed = true
        var request = query()
        request[kSecReturnAttributes] = true
        request[kSecMatchLimit] = kSecMatchLimitAll
        request[kSecUseAuthenticationContext] = context
        var result: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &result)
        if status == errSecItemNotFound { return [] }
        guard status == errSecSuccess else { throw VaultKeyError.keychain(status) }
        guard let rows = result as? [[String: Any]] else { throw VaultKeyError.invalidMetadata }
        return try rows.compactMap { row in
            guard let name = row[kSecAttrAccount as String] as? String, name.hasPrefix(account + ".") else { return nil }
            guard let data = row[kSecAttrGeneric as String] as? Data,
                  let metadata = try? JSONDecoder().decode(Metadata.self, from: data) else { throw VaultKeyError.invalidMetadata }
            return Slot(account: name, metadata: metadata)
        }
    }

    private func preferred(_ slots: [Slot]) -> Slot? {
        let ready = slots.filter { $0.metadata.ready }
        return (ready.isEmpty ? slots : ready).max { ($0.metadata.generation, $0.account) < ($1.metadata.generation, $1.account) }
    }

    private func read(_ slot: Slot, context: LAContext) throws -> Data {
        var request = query(slot.account)
        request[kSecReturnData] = true
        request[kSecUseAuthenticationContext] = context
        var result: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &result)
        guard status == errSecSuccess else { throw VaultKeyError.keychain(status) }
        guard let data = result as? Data, data.count == 32 else { throw VaultKeyError.invalidKey }
        return data
    }

    private func add(_ data: Data, generation: Int, context: LAContext) throws -> Slot {
        var error: Unmanaged<CFError>?
        guard let access = SecAccessControlCreateWithFlags(nil, kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly,
                                                           [.biometryCurrentSet, .or, .devicePasscode], &error) else {
            throw VaultKeyError.accessControlUnavailable
        }
        let slot = Slot(account: account + "." + UUID().uuidString,
                        metadata: Metadata(ready: false, generation: generation, fingerprint: fingerprint(context)))
        var request = query(slot.account)
        request[kSecAttrAccessControl] = access
        request[kSecAttrGeneric] = try JSONEncoder().encode(slot.metadata)
        request[kSecValueData] = data
        let status = SecItemAdd(request as CFDictionary, nil)
        guard status == errSecSuccess else { throw VaultKeyError.keychain(status) }
        return slot
    }

    private func markReady(_ slot: Slot, context: LAContext) throws {
        var metadata = slot.metadata
        metadata.ready = true
        var request = query(slot.account)
        request[kSecUseAuthenticationContext] = context
        let changes: [CFString: Any] = [kSecAttrGeneric: try JSONEncoder().encode(metadata)]
        let status = SecItemUpdate(request as CFDictionary, changes as CFDictionary)
        guard status == errSecSuccess else { throw VaultKeyError.keychain(status) }
    }

    private func delete(_ slot: Slot) throws {
        let status = SecItemDelete(query(slot.account) as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw VaultKeyError.keychain(status) }
    }
}
