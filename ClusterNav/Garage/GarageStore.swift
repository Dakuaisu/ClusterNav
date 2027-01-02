import Foundation
import Observation
import RideCore

@MainActor
@Observable
final class GarageStore {
    private struct Pending: Codable {
        let bike: UUID
        let kilometres: Double
    }

    private struct Contents: Codable {
        var bikes: [GarageBike] = []
        var selectedBikeID: UUID?
        var pending: Pending?
        var confirmedServices: Set<UUID>?
    }

    static let maxBikes = 8
    static let maxFuelEntries = 500
    static let maxServiceItems = 20
    private static let checkpointInterval: Duration = .seconds(60)
    private static let pendingUnlinksKey = "garagePendingDashboardUnlinks"

    private var contents = Contents()
    private(set) var isBlocked = false
    private(set) var problem: String?
    var isDiscardable: Bool { isBlocked && !file.isUnavailable && !recovering }
    var bikes: [GarageBike] { contents.bikes }
    var selectedBikeID: UUID? { contents.selectedBikeID }
    var selectedBike: GarageBike? { bikes.first { $0.id == selectedBikeID } }

    @ObservationIgnored private let file: RecordFile<Contents>
    @ObservationIgnored private let defaults: UserDefaults
    private var accumulator = RideAccumulator()
    private var recordingBike: UUID?
    @ObservationIgnored private var lastCheckpoint: MonotonicInstant?
    @ObservationIgnored private var recovering = false
    @ObservationIgnored var onChange: (() -> Void)?

    init(directory: URL, now: Date, defaults: UserDefaults = .standard, io: RecordIO = .real) {
        file = RecordFile(directory: directory, name: "garage.json", schemaVersion: 1, maxBytes: 512 * 1_024, io: io)
        self.defaults = defaults
        open()
    }

    func reopen() {
        if isBlocked { open() } else { retryPendingUnlinks() }
    }

    func estimatedOdometer(for id: UUID) -> Double? {
        guard let bike = bikes.first(where: { $0.id == id }) else { return nil }
        return bike.odometerKm + (recordingBike == id ? accumulator.estimatedMetres / 1_000 : 0)
    }

    func dueCount(now: Date) -> Int {
        bikes.reduce(0) { count, bike in
            count + bike.serviceItems.filter {
                isServiceBaselineKnown($0.id) && $0.status(odometerKm: estimatedOdometer(for: bike.id) ?? bike.odometerKm, now: now) != .fine
            }.count
        }
    }

    func isServiceBaselineKnown(_ service: UUID) -> Bool {
        contents.confirmedServices?.contains(service) == true
    }

    private func open() {
        do {
            let loaded = try file.load() ?? Contents()
            guard valid(loaded) else {
                isBlocked = true
                problem = "Stored garage data can't be read. Discard it to start again."
                return
            }
            contents = loaded
            (isBlocked, recovering, problem) = (false, false, nil)
            let unlinks = pendingDashboardUnlinks
            let unlinked = Self.removeLinks(unlinks, from: &contents)
            let hasRecovery = contents.pending != nil
            if let pending = contents.pending, let index = contents.bikes.firstIndex(where: { $0.id == pending.bike }) {
                contents.bikes[index].odometerKm += pending.kilometres
                contents.pending = nil
            }
            if unlinked || hasRecovery {
                if !save(clearing: unlinks) {
                    contents = loaded
                    if hasRecovery { (isBlocked, recovering) = (true, true) }
                }
            } else {
                clearPendingUnlinks(unlinks)
            }
        } catch {
            isBlocked = true
            problem = file.isUnavailable ? "Stored garage data can't be opened right now. \(StoreError.triedAgain)"
                : "Stored garage data can't be read. Discard it to start again."
        }
    }

    private func valid(_ value: Contents) -> Bool {
        let ids = Set(value.bikes.map(\.id))
        guard value.bikes.count <= Self.maxBikes, ids.count == value.bikes.count,
              value.selectedBikeID.map({ ids.contains($0) }) ?? true,
              value.bikes.allSatisfy(validBike) else { return false }
        return value.pending.map { pending in
            pending.kilometres.isFinite && pending.kilometres >= 0 &&
                value.bikes.first(where: { $0.id == pending.bike }).map { ($0.odometerKm + pending.kilometres).isFinite } == true
        } ?? true
    }

    private func validBike(_ bike: GarageBike) -> Bool {
        guard bike.odometerKm.isFinite, bike.odometerKm >= 0, bike.fuelEntries.count <= Self.maxFuelEntries,
              bike.serviceItems.count <= Self.maxServiceItems else { return false }
        var previous = 0.0
        for entry in bike.fuelEntries {
            guard entry.odometerKm.isFinite, entry.odometerKm >= previous, entry.litres.isFinite, entry.litres > 0,
                  entry.cost.isFinite, entry.cost >= 0 else { return false }
            previous = entry.odometerKm
        }
        return bike.serviceItems.allSatisfy { item in
            item.lastDoneKm.isFinite && item.lastDoneKm >= 0 &&
                (item.everyKm.map { $0.isFinite && $0 > 0 } ?? true) && (item.everyDays.map { $0 > 0 } ?? true)
        }
    }

    @discardableResult
    private func save(clearing unlinks: Set<UUID> = []) -> Bool {
        do {
            try file.save(contents)
            clearPendingUnlinks(unlinks)
            problem = file.backupExclusionFailed ? "The garage was saved, but couldn't be excluded from backups." : nil
            onChange?()
            return true
        } catch {
            problem = "Couldn't save the garage. Try again."
            return false
        }
    }

    private func change(_ update: (inout Contents) -> Bool) -> Bool {
        guard !isBlocked else { return false }
        let before = contents
        let unlinks = pendingDashboardUnlinks
        Self.removeLinks(unlinks, from: &contents)
        guard update(&contents), valid(contents) else { contents = before; return false }
        if save(clearing: unlinks) { return true }
        contents = before
        return false
    }

    private var pendingDashboardUnlinks: Set<UUID> {
        Set((defaults.stringArray(forKey: Self.pendingUnlinksKey) ?? []).compactMap(UUID.init(uuidString:)))
    }

    private func storePendingUnlinks(_ ids: Set<UUID>) {
        if ids.isEmpty { defaults.removeObject(forKey: Self.pendingUnlinksKey) }
        else { defaults.set(ids.map(\.uuidString).sorted(), forKey: Self.pendingUnlinksKey) }
    }

    private func clearPendingUnlinks(_ ids: Set<UUID>) {
        guard !ids.isEmpty else { return }
        storePendingUnlinks(pendingDashboardUnlinks.subtracting(ids))
    }

    @discardableResult
    private static func removeLinks(_ ids: Set<UUID>, from contents: inout Contents) -> Bool {
        var changed = false
        for index in contents.bikes.indices {
            if let id = contents.bikes[index].linkedBikeID, ids.contains(id) {
                contents.bikes[index].linkedBikeID = nil
                changed = true
            }
        }
        return changed
    }

    private func retryPendingUnlinks() {
        var unlinks = pendingDashboardUnlinks
        guard !unlinks.isEmpty else { return }
        guard bikes.contains(where: { $0.linkedBikeID.map { unlinks.contains($0) } ?? false }) else {
            clearPendingUnlinks(unlinks)
            return
        }
        guard flush() else { return }
        unlinks = pendingDashboardUnlinks
        guard !unlinks.isEmpty else { return }
        if bikes.contains(where: { $0.linkedBikeID.map { unlinks.contains($0) } ?? false }) {
            _ = change { _ in true }
        } else {
            clearPendingUnlinks(unlinks)
        }
    }

    @discardableResult
    func addBike(_ bike: GarageBike, baselineConfirmed: Bool = true) -> Bool {
        change { value in
            guard value.bikes.count < Self.maxBikes, !value.bikes.contains(where: { $0.id == bike.id }),
                  bike.odometerKm.isFinite, bike.odometerKm >= 0, bike.fuelEntries.count <= Self.maxFuelEntries,
                  bike.serviceItems.count <= Self.maxServiceItems else { return false }
            value.bikes.append(bike)
            if baselineConfirmed {
                value.confirmedServices = (value.confirmedServices ?? []).union(bike.serviceItems.map(\.id))
            }
            if value.selectedBikeID == nil { value.selectedBikeID = bike.id }
            return true
        }
    }

    @discardableResult
    func renameBike(_ id: UUID, to name: String) -> Bool {
        change { value in
            guard !name.isEmpty, let index = value.bikes.firstIndex(where: { $0.id == id }) else { return false }
            value.bikes[index].name = name
            return true
        }
    }

    @discardableResult
    func removeBike(_ id: UUID) -> Bool {
        guard flush() else { return false }
        return change { value in
            guard let index = value.bikes.firstIndex(where: { $0.id == id }) else { return false }
            value.confirmedServices?.subtract(value.bikes[index].serviceItems.map(\.id))
            value.bikes.remove(at: index)
            if value.selectedBikeID == id { value.selectedBikeID = value.bikes.first?.id }
            return true
        }
    }

    @discardableResult
    func selectBike(_ id: UUID) -> Bool {
        guard flush() else { return false }
        return change { value in
            guard value.bikes.contains(where: { $0.id == id }) else { return false }
            value.selectedBikeID = id
            return true
        }
    }

    @discardableResult
    func setOdometer(_ kilometres: Double, on id: UUID, now: Date) -> Bool {
        guard kilometres.isFinite, kilometres >= 0, flush() else { return false }
        return change { value in
            guard let index = value.bikes.firstIndex(where: { $0.id == id }) else { return false }
            value.bikes[index].odometerKm = kilometres
            value.bikes[index].odometerSetAt = now
            return true
        }
    }

    @discardableResult
    func addFuel(_ entry: FuelEntry, to id: UUID, now: Date = Date()) -> Bool {
        guard entry.date <= now, flush() else { return false }
        return change { value in
            guard let index = value.bikes.firstIndex(where: { $0.id == id }),
                  value.bikes[index].fuelEntries.count < Self.maxFuelEntries,
                  value.bikes[index].addFuel(entry) else { return false }
            if entry.date >= value.bikes[index].odometerSetAt, entry.odometerKm >= value.bikes[index].odometerKm {
                value.bikes[index].odometerKm = entry.odometerKm
                value.bikes[index].odometerSetAt = entry.date
            }
            return true
        }
    }

    @discardableResult
    func updateFuel(_ entry: FuelEntry, on id: UUID, now: Date = Date()) -> Bool {
        guard entry.date <= now, flush() else { return false }
        return change { value in
            guard let index = value.bikes.firstIndex(where: { $0.id == id }) else { return false }
            return value.bikes[index].updateFuel(entry)
        }
    }

    @discardableResult
    func removeFuel(_ entry: UUID, from id: UUID) -> Bool {
        change { value in
            guard let index = value.bikes.firstIndex(where: { $0.id == id }) else { return false }
            return value.bikes[index].removeFuel(entry)
        }
    }

    @discardableResult
    func removeService(_ service: UUID, from id: UUID) -> Bool {
        change { value in
            guard let bike = value.bikes.firstIndex(where: { $0.id == id }),
                  let item = value.bikes[bike].serviceItems.firstIndex(where: { $0.id == service }) else { return false }
            value.bikes[bike].serviceItems.remove(at: item)
            value.confirmedServices?.remove(service)
            return true
        }
    }

    @discardableResult
    func addService(_ item: ServiceItem, to id: UUID, baselineConfirmed: Bool = true) -> Bool {
        change { value in
            guard let index = value.bikes.firstIndex(where: { $0.id == id }),
                  value.bikes[index].serviceItems.count < Self.maxServiceItems else { return false }
            value.bikes[index].serviceItems.append(item)
            if baselineConfirmed { value.confirmedServices = (value.confirmedServices ?? []).union([item.id]) }
            return true
        }
    }

    @discardableResult
    func completeService(_ service: UUID, on id: UUID, now: Date, odometer: Double? = nil) -> Bool {
        guard odometer.map({ $0.isFinite && $0 >= 0 }) ?? true, flush() else { return false }
        return change { value in
            guard let bike = value.bikes.firstIndex(where: { $0.id == id }),
                  let item = value.bikes[bike].serviceItems.firstIndex(where: { $0.id == service }) else { return false }
            value.bikes[bike].serviceItems[item].lastDoneKm = odometer ?? value.bikes[bike].odometerKm
            value.bikes[bike].serviceItems[item].lastDoneAt = now
            value.confirmedServices = (value.confirmedServices ?? []).union([service])
            return true
        }
    }

    @discardableResult
    func setOilInterval(_ kilometres: Double, service: UUID, on id: UUID) -> Bool {
        guard kilometres.isFinite, (3_000...5_000).contains(kilometres) else { return false }
        return change { value in
            guard let bike = value.bikes.firstIndex(where: { $0.id == id }),
                  let item = value.bikes[bike].serviceItems.firstIndex(where: { $0.id == service }),
                  value.bikes[bike].serviceItems[item].kind == .engineOil else { return false }
            value.bikes[bike].serviceItems[item].everyKm = kilometres
            return true
        }
    }

    @discardableResult
    func unlinkDashboard(_ id: UUID) -> Bool {
        guard !isBlocked else { return false }
        guard bikes.contains(where: { $0.linkedBikeID == id }) else { return true }
        guard flush() else { return false }
        guard bikes.contains(where: { $0.linkedBikeID == id }) else { return true }
        return change { value in
            for index in value.bikes.indices where value.bikes[index].linkedBikeID == id {
                value.bikes[index].linkedBikeID = nil
            }
            return true
        }
    }

    func forgetDashboard(_ id: UUID) {
        guard !unlinkDashboard(id) else { return }
        var unlinks = pendingDashboardUnlinks
        if unlinks.insert(id).inserted { storePendingUnlinks(unlinks) }
    }

    func add(_ fix: LocationFix, now: Date, connectedBikeID: UUID? = nil) {
        guard !isBlocked else { return }
        let id = connectedBikeID.flatMap { dashboard in bikes.first { $0.linkedBikeID == dashboard }?.id } ?? selectedBikeID
        if recordingBike != id, !flush() { return }
        guard let id else { return }
        if recordingBike == nil {
            recordingBike = id
            lastCheckpoint = fix.observedAt
        }
        accumulator.add(fix)
        if let lastCheckpoint, fix.observedAt.duration(since: lastCheckpoint) >= Self.checkpointInterval {
            let pending = Pending(bike: id, kilometres: accumulator.estimatedMetres / 1_000)
            if change({ $0.pending = pending; return true }) { self.lastCheckpoint = fix.observedAt }
        }
    }

    @discardableResult
    func flush() -> Bool {
        guard !isBlocked else { return false }
        guard let id = recordingBike else { return true }
        let kilometres = accumulator.estimatedMetres / 1_000
        if kilometres > 0 || contents.pending != nil {
            let saved = change { value in
                guard let index = value.bikes.firstIndex(where: { $0.id == id }) else { return false }
                value.bikes[index].odometerKm += kilometres
                value.pending = nil
                return true
            }
            guard saved else { return false }
        }
        accumulator = RideAccumulator()
        recordingBike = nil
        lastCheckpoint = nil
        return true
    }

    func discardStored() {
        do {
            try file.delete()
            contents = Contents()
            accumulator = RideAccumulator()
            recordingBike = nil
            lastCheckpoint = nil
            (isBlocked, recovering, problem) = (false, false, nil)
            clearPendingUnlinks(pendingDashboardUnlinks)
            onChange?()
        } catch {
            problem = "Couldn't remove the stored garage."
        }
    }
}
