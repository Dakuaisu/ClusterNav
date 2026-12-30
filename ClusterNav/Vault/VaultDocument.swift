import Foundation

struct VaultDocument: Codable, Equatable, Identifiable, Sendable {
    enum Kind: String, Codable, CaseIterable, Sendable {
        case registration, insurance, puc, licence, other

        var title: String {
            switch self {
            case .registration: "RC"
            case .insurance: "Insurance"
            case .puc: "PUC"
            case .licence: "Licence"
            case .other: "Other"
            }
        }
    }

    enum ContentType: String, Codable, Sendable { case pdf = "application/pdf", image = "image/jpeg" }

    let id: UUID
    var kind: Kind
    var title: String
    var expiry: Date?
    let added: Date
    let contentType: ContentType
    let size: Int
}

enum VaultError: Error, Equatable {
    case locked, missing, keyLost, corrupt, unsupportedSchema, tooMany, tooLarge, invalidImage, unavailable
}
