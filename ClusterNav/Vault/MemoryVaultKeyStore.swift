#if DEBUG && targetEnvironment(simulator)
import CryptoKit

actor MemoryVaultKeyStore: VaultKeyStore {
    private var stored: SymmetricKey?
    nonisolated var biometricState: VaultBiometricState { .unknown }

    func key(reason: String) async throws -> SymmetricKey {
        if let stored { return stored }
        let key = SymmetricKey(size: .bits256)
        stored = key
        return key
    }
    func exists() async throws -> Bool { stored != nil }
    func delete() async throws { stored = nil }
    func rebind(reason: String) async throws {
        guard stored != nil else { throw VaultKeyError.invalidKey }
    }
}
#endif
