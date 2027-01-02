import Foundation
import Testing
@testable import RideCore

@Suite("Garage")
struct GarageTests {
    private let start = Date(timeIntervalSince1970: 1_700_000_000)

    /// The suggested intervals are independent of ride-history recording.
    @Test func suggestedServicesUseTheSpecifiedIntervals() {
        let now = Date()
        let weekly = ServiceItem(kind: .tyrePressure, everyDays: 7, lastDoneKm: 0, lastDoneAt: now)
        #expect(weekly.status(odometerKm: 0, now: now) == .fine)
        let items = ServiceItem.defaults(lastDoneKm: 1_000, lastDoneAt: start)
        #expect(items.map(\.kind) == [.chainLube, .engineOil, .airFilter, .brakePads, .tyrePressure, .annualService])
        #expect(items.map(\.everyKm) == [500, 5_000, 10_000, 5_000, nil, nil])
        #expect(items.map(\.everyDays) == [nil, 180, nil, nil, 14, 365])
        #expect(items.allSatisfy { $0.lastDoneKm == 1_000 && $0.lastDoneAt == start })
    }

    /// Either the distance or the date can make a service due.
    @Test func maintenanceStatusRespectsBothIntervalBoundaries() {
        let item = ServiceItem(kind: .engineOil, everyKm: 5_000, everyDays: 180,
                               lastDoneKm: 1_000, lastDoneAt: start)
        #expect(item.status(odometerKm: 5_499, now: start) == .fine)
        #expect(item.status(odometerKm: 5_500, now: start) == .dueSoon)
        #expect(item.status(odometerKm: 6_000, now: start) == .dueSoon)
        #expect(item.status(odometerKm: 6_001, now: start) == .overdue)
        #expect(item.status(odometerKm: 1_000, now: start.addingTimeInterval(172 * 86_400)) == .fine)
        #expect(item.status(odometerKm: 1_000, now: start.addingTimeInterval(173 * 86_400)) == .dueSoon)
        #expect(item.status(odometerKm: 1_000, now: start.addingTimeInterval(181 * 86_400)) == .overdue)
    }

    /// Partial fills count towards the next full tank, not towards the preceding one.
    @Test func tankConsumptionIncludesIntermediateFills() throws {
        var bike = GarageBike(name: "Tourer", odometerKm: 1_000, odometerSetAt: start)
        let first = bike.addFuel(FuelEntry(date: start, odometerKm: 1_000, litres: 8, cost: 80, isFull: true))
        let partial = bike.addFuel(FuelEntry(date: start, odometerKm: 1_150, litres: 4, cost: 16, isFull: false))
        let last = bike.addFuel(FuelEntry(date: start, odometerKm: 1_300, litres: 6, cost: 24, isFull: true))
        #expect(first && partial && last)
        let tank = try #require(bike.tanks.last)
        #expect(tank.kilometres == 300 && tank.litres == 10 && tank.cost == 40)
        #expect(tank.kilometresPerLitre == 30 && abs(tank.costPerKilometre - 40.0 / 300) < 0.000_001)
    }

    /// A mistaken earlier reading must not corrupt the fuel log.
    @Test func fuelCannotMoveTheOdometerBackwards() {
        var bike = GarageBike(name: "Tourer", odometerKm: 1_000, odometerSetAt: start)
        let first = bike.addFuel(FuelEntry(date: start, odometerKm: 1_000, litres: 8, cost: 80, isFull: true))
        let earlier = bike.addFuel(FuelEntry(date: start, odometerKm: 999, litres: 5, cost: 50, isFull: true))
        #expect(first && !earlier)
        #expect(bike.fuelEntries.count == 1 && bike.tanks.isEmpty)
    }

    /// The recent average is weighted by litres and distance, not by the number of fills.
    @Test func averagesUseOnlyTheLastFiveCompleteTanks() throws {
        var bike = GarageBike(name: "Tourer", odometerKm: 0, odometerSetAt: start)
        for i in 0...6 {
            let added = bike.addFuel(FuelEntry(date: start, odometerKm: Double(i * 100),
                                               litres: i == 1 ? 100 : (i == 2 ? 20 : 10), cost: 20, isFull: true))
            #expect(added)
        }
        let average = try #require(bike.recentFuelAverage)
        #expect(abs(average.kilometresPerLitre - 500.0 / 60) < 0.000_001 && average.costPerKilometre == 0.2)
    }

    /// The whole garage record can be persisted and opened again.
    @Test func garageBikeRoundTripsAsCodable() throws {
        var bike = GarageBike(name: "Tourer", linkedBikeID: UUID(), odometerKm: 1_234, odometerSetAt: start,
                              serviceItems: ServiceItem.defaults(lastDoneKm: 1_234, lastDoneAt: start))
        let added = bike.addFuel(FuelEntry(date: start, odometerKm: 1_234, litres: 8, cost: 80, isFull: true))
        #expect(added)
        let decoded = try JSONDecoder().decode(GarageBike.self, from: JSONEncoder().encode(bike))
        #expect(decoded == bike)
    }
}
