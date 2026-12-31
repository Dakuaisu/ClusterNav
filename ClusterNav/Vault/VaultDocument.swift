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

        var explanation: String {
            switch self {
            case .registration: "RC — registration certificate"
            case .puc: "PUC — pollution under control certificate"
            default: title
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

    func expiryDescription(now: Date, calendar: Calendar = .current) -> String {
        guard let expiry else { return "No expiry" }
        let date = expiry.formatted(date: .abbreviated, time: .omitted)
        return calendar.startOfDay(for: expiry) < calendar.startOfDay(for: now) ? "Expired \(date)" : "Expires \(date)"
    }
}

enum VaultError: Error, Equatable {
    case locked, missing, keyLost, corrupt, unsupportedSchema, tooMany, tooLarge, invalidImage, unavailable
}
