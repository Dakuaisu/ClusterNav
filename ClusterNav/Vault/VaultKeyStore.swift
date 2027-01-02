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
    func takeBiometricRebindOffer() async throws -> Bool
    var biometricState: VaultBiometricState { get }
}

extension VaultKeyStore {
    func takeBiometricRebindOffer() async throws -> Bool { false }
}

final class KeychainVaultKeyStore: VaultKeyStore, @unchecked Sendable {
    typealias CopyMatching = @Sendable ([CFString: Any], inout CFTypeRef?) -> OSStatus

    private struct Metadata: Codable, Sendable {
        var ready: Bool
        let generation: Int
        let fingerprint: VaultBiometricFingerprint
    }

    private struct Slot: Sendable {
        let account: String
        let metadata: Metadata
    }

    private static let queue = DispatchQueue(label: "ClusterNav.vault.keychain", qos: .userInitiated)
    private let service: String
    private let account: String
    private let copyMatching: CopyMatching
    private let readBiometry: @Sendable (LAContext) -> VaultBiometricFingerprint
    private let stateLock = NSLock()
    private var lastState: VaultBiometricState = .unknown
    private var lastFingerprint: VaultBiometricFingerprint?

    init(service: String = "com.n250ride.vault", account: String = "key",
         copyMatching: @escaping CopyMatching = { SecItemCopyMatching($0 as CFDictionary, &$1) },
         readBiometry: @escaping @Sendable (LAContext) -> VaultBiometricFingerprint = VaultBiometricFingerprint.read) {
        self.service = service
        self.account = account
        self.copyMatching = copyMatching
        self.readBiometry = readBiometry
    }

    var biometricState: VaultBiometricState {
        stateLock.lock()
        defer { stateLock.unlock() }
        return lastState
    }

    func key(reason: String) async throws -> SymmetricKey {
        try await perform {
            let context = self.context(reason: reason)
            let slots = try self.slots(context: context)
            if let slot = self.preferred(slots) {
                let data = try self.read(slot, context: context)
                if !slot.metadata.ready { try self.markReady(slot, context: context) }
                let current = self.readBiometry(context)
                self.setState(slot.metadata.fingerprint.compared(with: current), fingerprint: current)
                return SymmetricKey(data: data)
            }
            let key = SymmetricKey(size: .bits256)
            let data = key.withUnsafeBytes { Data($0) }
            let slot = try self.add(data, generation: 0, context: context)
            guard try self.read(slot, context: context) == data else { throw VaultKeyError.invalidKey }
            try self.markReady(slot, context: context)
            let current = self.readBiometry(context)
            self.setState(slot.metadata.fingerprint.compared(with: current), fingerprint: current)
            return key
        }
    }

    func exists() async throws -> Bool {
        try await perform {
            let context = LAContext()
            context.interactionNotAllowed = true
            do { return try !self.slots(context: context).isEmpty }
            catch VaultKeyError.keychain(errSecInteractionNotAllowed) {
                // Protected attributes are not evidence that the key was lost.
                return true
            }
        }
    }

    func delete() async throws {
        try await perform {
            // The service is dedicated to this vault; reset need not read protected attributes.
            try self.deleteItems(matching: self.query())
            try self.deleteItems(matching: self.offerQuery())
            self.setState(.unknown)
        }
    }

    func rebind(reason: String) async throws {
        try await perform {
            let context = self.context(reason: reason)
            let slots = try self.slots(context: context)
            guard let old = self.preferred(slots), old.metadata.generation < Int.max else { throw VaultKeyError.invalidKey }
            let data = try self.read(old, context: context)
            let replacement = try self.add(data, generation: old.metadata.generation + 1, context: context)
            do {
                guard try self.read(replacement, context: context) == data else { throw VaultKeyError.invalidKey }
                try self.markReady(replacement, context: context)
            } catch {
                try? self.deleteItems(matching: self.query(replacement.account))
                throw error
            }
            let current = self.readBiometry(context)
            self.setState(replacement.metadata.fingerprint.compared(with: current), fingerprint: current)
            for slot in slots { try self.deleteItems(matching: self.query(slot.account)) }
        }
    }

    func takeBiometricRebindOffer() async throws -> Bool {
        try await perform {
            guard let fingerprint = self.offerFingerprint(), fingerprint != (try self.readOffer()) else { return false }
            let token = try JSONEncoder().encode(fingerprint)
            let query = self.offerQuery()
            let changes: [CFString: Any] = [kSecValueData: token]
            let updated = SecItemUpdate(query as CFDictionary, changes as CFDictionary)
            if updated == errSecSuccess { return true }
            guard updated == errSecItemNotFound else { throw VaultKeyError.keychain(updated) }
            var item = query
            item[kSecAttrAccessible] = kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly
            item[kSecValueData] = token
            let added = SecItemAdd(item as CFDictionary, nil)
            guard added == errSecSuccess else { throw VaultKeyError.keychain(added) }
            return true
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

    private func setState(_ value: VaultBiometricState, fingerprint: VaultBiometricFingerprint? = nil) {
        stateLock.lock()
        defer { stateLock.unlock() }
        lastState = value
        lastFingerprint = fingerprint
    }

    private func offerFingerprint() -> VaultBiometricFingerprint? {
        stateLock.lock()
        let fingerprint = lastState == .changed ? lastFingerprint : nil
        stateLock.unlock()
        guard let fingerprint, fingerprint.hash != nil else { return nil }
        let current = readBiometry(LAContext())
        guard fingerprint.compared(with: current) == .unchanged else {
            setState(.unknown)
            return nil
        }
        return current
    }

    private func offerQuery() -> [CFString: Any] {
        [kSecClass: kSecClassGenericPassword, kSecAttrService: service + ".biometry-offer",
         kSecAttrAccount: account, kSecAttrSynchronizable: false]
    }

    private func readOffer() throws -> VaultBiometricFingerprint? {
        let context = LAContext()
        context.interactionNotAllowed = true
        var request = offerQuery()
        request[kSecReturnData] = true
        request[kSecUseAuthenticationContext] = context
        var result: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess else { throw VaultKeyError.keychain(status) }
        guard let data = result as? Data else { throw VaultKeyError.invalidMetadata }
        return try JSONDecoder().decode(VaultBiometricFingerprint.self, from: data)
    }

    private func context(reason: String) -> LAContext {
        let context = LAContext()
        context.localizedReason = reason
        return context
    }

    private func query(_ account: String? = nil) -> [CFString: Any] {
        var query: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: service,
                                      kSecAttrSynchronizable: false]
        if let account { query[kSecAttrAccount] = account }
        return query
    }

    private func slots(context: LAContext) throws -> [Slot] {
        var request = query()
        request[kSecReturnAttributes] = true
        request[kSecMatchLimit] = kSecMatchLimitAll
        request[kSecUseAuthenticationContext] = context
        var result: CFTypeRef?
        let status = copyMatching(request, &result)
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
        let status = copyMatching(request, &result)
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
                        metadata: Metadata(ready: false, generation: generation, fingerprint: readBiometry(context)))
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

    private func deleteItems(matching request: [CFString: Any]) throws {
        let status = SecItemDelete(request as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw VaultKeyError.keychain(status) }
    }
}
