import Foundation
import Observation
import RideCore

/// Looks for fuel or a rest stop along a route, and for a shorter order of the stops chosen.
@MainActor
@Observable
final class StopSearchCoordinator {
    struct Basis {
        let line: [Coordinate]
        let legEnd: Coordinate
        /// No route service can time the rest of such a ride.
        let followsLine: Bool
        let preferences: RoutePreferences
        let ridden: (line: RouteLine, along: Double)?
        let isCurrent: () -> Bool
    }

    private(set) var state: AppModel.StopSearch = .idle
    @ObservationIgnored var finder: StopFinderClient = MapKitStopFinder()
    /// Injectable for tests; asks Apple how far one place is from another by road.
    @ObservationIgnored var legTravel: (Coordinate, Coordinate, RoutePreferences) async -> LegTravel? = { await LegTravel.ask(from: $0, to: $1, $2) }
    @ObservationIgnored private var current: UUID?

    /// Searches Apple Maps around the previewed route, or the road ahead on a ride, and ranks what it finds by the
    /// minutes each stop adds. One search at a time.
    func find(_ kind: StopKind, along basis: Basis?) {
        current = nil
        finder.cancel()
        guard let basis, let origin = basis.line.first, basis.line.count >= 2 else {
            state = .failed("Stops can be suggested only for an open route with room for another stop.")
            return
        }
        let token = UUID()
        current = token
        state = .searching(kind)
        let line = basis.line
        func show(_ stops: [StopSuggestion]) {
            state = .results(kind, stops.map { stop in
                var stop = stop
                if let ridden = basis.ridden {
                    stop.aheadMetres = ridden.line.along(stop.coordinate, near: ridden.along, within: StopPlanner.maxOffRouteMetres)
                        .map { max($0 - ridden.along, 0) }
                }
                return stop
            })
        }
        finder.places(kind, near: StopPlanner.searchPoints(along: line),
                      radius: StopPlanner.searchRadius(along: line)) { [weak self] found in
            guard let self, current == token else { return }
            guard basis.isCurrent() else { return cancel() }
            guard let found else {
                state = .failed("Couldn't search Apple Maps. Check your connection and try again.")
                return
            }
            let shortlist = StopPlanner.shortlist(found, along: line)
            guard !shortlist.isEmpty else {
                state = .results(kind, [])
                return
            }
            guard !basis.followsLine else {
                show(shortlist.map {
                    StopSuggestion(name: $0.candidate.name, coordinate: $0.candidate.coordinate,
                                   addedSeconds: StopPlanner.estimatedDetourSeconds(offRouteMetres: $0.offRouteMetres),
                                   offRouteMetres: $0.offRouteMetres)
                })
                return
            }
            // The way without a stop by the same measure: the route itself may be a slower one, chosen on purpose.
            let ways = [[origin, basis.legEnd]] + shortlist.flatMap { [[origin, $0.candidate.coordinate], [$0.candidate.coordinate, basis.legEnd]] }
            let timing = StopTiming(outstanding: ways.count)
            for way in ways {
                finder.travelSeconds(from: way[0], to: way[1], preferences: basis.preferences) { [weak self] seconds in
                    guard let self, current == token else { return }
                    guard basis.isCurrent() else { return cancel() }
                    timing.seconds[way] = seconds
                    timing.outstanding -= 1
                    guard timing.outstanding == 0 else { return }
                    let timed = shortlist.compactMap { item in
                        timing.seconds[[origin, item.candidate.coordinate]].flatMap { there in
                            timing.seconds[[item.candidate.coordinate, basis.legEnd]].map { (item.candidate, item.offRouteMetres, there + $0) }
                        }
                    }
                    if let direct = timing.seconds[[origin, basis.legEnd]], !timed.isEmpty {
                        show(StopPlanner.ranked(timed, baseSeconds: direct))
                    } else {
                        state = .failed("Apple Maps couldn't time the detours. Try again in a moment.")
                    }
                }
            }
        }
    }

    func cancel() {
        current = nil
        finder.cancel()
        state = .idle
    }

    /// A shorter order for these stops, with the saving measured on real roads. The rider applies it.
    func shorterOrder(of stops: [RideDestination], from start: Coordinate?, to destination: Coordinate,
                      _ preferences: RoutePreferences) async -> AppModel.StopOrder {
        guard let start else { return .unknown("Your position isn't known yet. Try again in a moment.") }
        let places = stops.map(\.coordinate)
        let best = StopPlanner.bestOrder(of: places, from: start, to: destination).map { stops[$0] }
        guard best != stops else { return .alreadyBest }
        var known: [[Coordinate]: LegTravel] = [:]
        func travel(_ order: [RideDestination]) async -> LegTravel? {
            let way = [start] + order.map(\.coordinate) + [destination]
            var total = LegTravel(seconds: 0, metres: 0)
            for leg in zip(way, way.dropFirst()).map({ [$0, $1] }) {
                // One at a time: Apple limits how fast these may be asked for.
                if known[leg] == nil { known[leg] = await legTravel(leg[0], leg[1], preferences) }
                guard let part = known[leg], !Task.isCancelled else { return nil }
                total.seconds += part.seconds
                total.metres += part.metres
            }
            return total
        }
        guard let now = await travel(stops), let then = await travel(best) else {
            return .unknown("Couldn't compare the two orders. Check the connection and try again.")
        }
        guard now.seconds - then.seconds >= 60 else { return .alreadyBest }
        return .better(best, saved: LegTravel(seconds: now.seconds - then.seconds, metres: now.metres - then.metres))
    }

    @MainActor
    private final class StopTiming {
        var outstanding: Int
        /// By where from and where to.
        var seconds: [[Coordinate]: Double] = [:]

        init(outstanding: Int) {
            self.outstanding = outstanding
        }
    }
}
