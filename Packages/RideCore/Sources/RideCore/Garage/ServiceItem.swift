import Foundation

public struct ServiceItem: Sendable, Equatable, Codable, Identifiable {
    public enum Kind: Sendable, Equatable, Codable {
        case chainLube, engineOil, airFilter, brakePads, tyrePressure, annualService
        case named(String)

        public var title: String {
            switch self {
            case .chainLube: "Chain lube"
            case .engineOil: "Engine oil"
            case .airFilter: "Air filter"
            case .brakePads: "Brake pads"
            case .tyrePressure: "Tyre pressure"
            case .annualService: "Annual service"
            case .named(let name): name
            }
        }
    }

    public enum Status: Sendable, Equatable { case fine, dueSoon, overdue }

    public let id: UUID
    public var kind: Kind
    public var everyKm: Double?
    public var everyDays: Int?
    public var lastDoneKm: Double
    public var lastDoneAt: Date

    public init(id: UUID = UUID(), kind: Kind, everyKm: Double? = nil, everyDays: Int? = nil,
                lastDoneKm: Double, lastDoneAt: Date) {
        self.id = id
        self.kind = kind
        self.everyKm = everyKm
        self.everyDays = everyDays
        self.lastDoneKm = lastDoneKm
        self.lastDoneAt = lastDoneAt
    }

    public static func defaults(lastDoneKm: Double, lastDoneAt: Date) -> [ServiceItem] {
        [ServiceItem(kind: .chainLube, everyKm: 500, lastDoneKm: lastDoneKm, lastDoneAt: lastDoneAt),
         ServiceItem(kind: .engineOil, everyKm: 5_000, everyDays: 180, lastDoneKm: lastDoneKm, lastDoneAt: lastDoneAt),
         ServiceItem(kind: .airFilter, everyKm: 10_000, lastDoneKm: lastDoneKm, lastDoneAt: lastDoneAt),
         ServiceItem(kind: .brakePads, everyKm: 5_000, lastDoneKm: lastDoneKm, lastDoneAt: lastDoneAt),
         ServiceItem(kind: .tyrePressure, everyDays: 14, lastDoneKm: lastDoneKm, lastDoneAt: lastDoneAt),
         ServiceItem(kind: .annualService, everyDays: 365, lastDoneKm: lastDoneKm, lastDoneAt: lastDoneAt)]
    }

    public func status(odometerKm: Double, now: Date) -> Status {
        let remainingKm = everyKm.flatMap { $0 > 0 && $0.isFinite ? lastDoneKm + $0 - odometerKm : nil }
        let remainingSeconds = everyDays.flatMap { days -> TimeInterval? in
            guard days > 0 else { return nil }
            return Calendar.current.date(byAdding: .day, value: days, to: lastDoneAt)?.timeIntervalSince(now)
        }
        if remainingKm.map({ $0 < 0 }) == true || remainingSeconds.map({ $0 < 0 }) == true { return .overdue }
        if let remainingKm, let everyKm, remainingKm <= everyKm / 10 { return .dueSoon }
        if let remainingSeconds, let everyDays, remainingSeconds <= min(7, Double(everyDays) / 2) * 86_400 { return .dueSoon }
        return .fine
    }
}
