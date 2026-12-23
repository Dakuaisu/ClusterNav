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

    static func save(_ key: [UInt8], for bike: UUID) {
        delete(bike)
        let item = query(bike).merging([kSecValueData: Data(key), kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]) { $1 }
        SecItemAdd(item as CFDictionary, nil)
    }

    static func delete(_ bike: UUID) { SecItemDelete(query(bike) as CFDictionary) }
}
