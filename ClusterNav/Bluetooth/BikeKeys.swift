import Foundation
import Security

/// The key a bike gave this phone when they were paired. On this phone only.
enum BikeKeys {
    private static func query(_ bike: UUID) -> [CFString: Any] {
        [kSecClass: kSecClassGenericPassword, kSecAttrService: "bike-key", kSecAttrAccount: bike.uuidString]
    }

    static func load(_ bike: UUID) -> [UInt8]? {
        var item: CFTypeRef?
        let query = query(bike).merging([kSecReturnData: true]) { $1 }
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess else { return nil }
        return (item as? Data).map { [UInt8]($0) }
    }

    /// False when it isn't stored: the bike takes only its newest key, so an older one mustn't stay instead.
    @discardableResult
    static func save(_ key: [UInt8], for bike: UUID) -> Bool {
        let value: [CFString: Any] = [kSecValueData: Data(key), kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        let updated = SecItemUpdate(query(bike) as CFDictionary, value as CFDictionary)
        if updated == errSecSuccess { return true }
        if updated != errSecItemNotFound { delete(bike) }
        return SecItemAdd(query(bike).merging(value) { $1 } as CFDictionary, nil) == errSecSuccess
    }

    static func delete(_ bike: UUID) { SecItemDelete(query(bike) as CFDictionary) }
}
