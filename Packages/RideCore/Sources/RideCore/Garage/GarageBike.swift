import Foundation

public struct FuelEntry: Sendable, Equatable, Codable, Identifiable {
    public let id: UUID
    public var date: Date
    public var odometerKm: Double
    public var litres: Double
    public var cost: Double
    public var isFull: Bool

    public init(id: UUID = UUID(), date: Date, odometerKm: Double, litres: Double, cost: Double, isFull: Bool) {
        self.id = id
        self.date = date
        self.odometerKm = odometerKm
        self.litres = litres
        self.cost = cost
        self.isFull = isFull
    }
}

public struct FuelTank: Sendable, Equatable {
    public let kilometres: Double
    public let litres: Double
    public let cost: Double
    public var kilometresPerLitre: Double { kilometres / litres }
    public var costPerKilometre: Double { cost / kilometres }
}

public struct GarageBike: Sendable, Equatable, Codable, Identifiable {
    public let id: UUID
    public var name: String
    public var linkedBikeID: UUID?
    public var odometerKm: Double
    public var odometerSetAt: Date
    public var serviceItems: [ServiceItem]
    public private(set) var fuelEntries: [FuelEntry]

    public init(id: UUID = UUID(), name: String, linkedBikeID: UUID? = nil, odometerKm: Double,
                odometerSetAt: Date, serviceItems: [ServiceItem] = []) {
        self.id = id
        self.name = name
        self.linkedBikeID = linkedBikeID
        self.odometerKm = odometerKm
        self.odometerSetAt = odometerSetAt
        self.serviceItems = serviceItems
        fuelEntries = []
    }

    @discardableResult
    public mutating func addFuel(_ entry: FuelEntry) -> Bool {
        guard entry.odometerKm.isFinite, entry.odometerKm >= 0,
              entry.litres.isFinite, entry.litres > 0, entry.cost.isFinite, entry.cost >= 0,
              entry.odometerKm >= (fuelEntries.last?.odometerKm ?? 0) else { return false }
        fuelEntries.append(entry)
        return true
    }

    /// False when the reading doesn't fit between the entries around it. The odometer follows when it still rests on this
    /// entry, with the distance ridden since.
    public mutating func updateFuel(_ entry: FuelEntry) -> Bool {
        guard let index = fuelEntries.firstIndex(where: { $0.id == entry.id }),
              entry.odometerKm.isFinite, entry.odometerKm >= 0,
              entry.litres.isFinite, entry.litres > 0, entry.cost.isFinite, entry.cost >= 0,
              index == 0 || entry.odometerKm >= fuelEntries[index - 1].odometerKm,
              index == fuelEntries.count - 1 || entry.odometerKm <= fuelEntries[index + 1].odometerKm else { return false }
        let old = fuelEntries[index]
        fuelEntries[index] = entry
        if index == fuelEntries.count - 1, odometerSetAt == old.date {
            odometerKm = max(odometerKm + entry.odometerKm - old.odometerKm, 0)
            odometerSetAt = entry.date
        }
        return true
    }

    public mutating func removeFuel(_ id: UUID) -> Bool {
        guard let index = fuelEntries.firstIndex(where: { $0.id == id }) else { return false }
        fuelEntries.remove(at: index)
        return true
    }

    public var tanks: [FuelTank] {
        var previous: FuelEntry?
        var litres = 0.0, cost = 0.0
        var tanks: [FuelTank] = []
        for entry in fuelEntries {
            if previous != nil {
                litres += entry.litres
                cost += entry.cost
            }
            guard entry.isFull else { continue }
            if let previous, entry.odometerKm > previous.odometerKm, litres > 0 {
                tanks.append(FuelTank(kilometres: entry.odometerKm - previous.odometerKm, litres: litres, cost: cost))
            }
            previous = entry
            litres = 0
            cost = 0
        }
        return tanks
    }

    public var recentFuelAverage: FuelTank? {
        let recent = tanks.suffix(5)
        guard !recent.isEmpty else { return nil }
        return FuelTank(kilometres: recent.reduce(0) { $0 + $1.kilometres },
                        litres: recent.reduce(0) { $0 + $1.litres }, cost: recent.reduce(0) { $0 + $1.cost })
    }
}
