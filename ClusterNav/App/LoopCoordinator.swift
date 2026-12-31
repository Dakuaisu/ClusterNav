import Foundation
import Observation
import RideCore

@MainActor
@Observable
final class LoopCoordinator {
    struct Candidate: Identifiable {
        let id: Int
        let points: [Coordinate]
        let route: PlannedRoute
        let rating: LoopPlanner.Rating
    }

    private(set) var candidates: [Candidate] = []
    private(set) var isSearching = false
    private(set) var completedLegs = 0
    private(set) var message: String?
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private var directions: (any DirectionsClient)?
    @ObservationIgnored private var next: TimerToken?
    @ObservationIgnored private var requestActive = false
    @ObservationIgnored private var runID = UUID()
    @ObservationIgnored private var eligible: () -> Bool = { false }
    @ObservationIgnored private var origin: Coordinate?
    @ObservationIgnored private var targetMetres = 0.0
    @ObservationIgnored private var direction = LoopDirection.north
    @ObservationIgnored private var preferences = RoutePreferences()
    @ObservationIgnored private var rings: [[Coordinate]] = []

    init(timers: RideTimers) { self.timers = timers }

    /// `directions` have to be the phone's own: the result may be kept and shared, which Apple's terms forbid for its routes.
    func start(from origin: Coordinate, distanceMetres: Double, direction: LoopDirection, preferences: RoutePreferences,
               directions: any DirectionsClient, eligible: @escaping () -> Bool) {
        cancel()
        candidates = []
        completedLegs = 0
        message = nil
        self.origin = origin
        targetMetres = distanceMetres
        self.direction = direction
        self.preferences = preferences
        self.directions = directions
        self.eligible = eligible
        rings = LoopPlanner.rings(from: origin, distanceMetres: distanceMetres, direction: direction)
        guard rings.count == 3, eligible() else { return finish("A round trip needs a current position.") }
        isSearching = true
        calculate(ring: 0, points: rings[0], leg: 0, legs: [], original: nil, id: runID)
    }

    func cancel() {
        runID = UUID()
        next?.cancel()
        next = nil
        if requestActive { directions?.cancel() }
        requestActive = false
        isSearching = false
        directions = nil
    }

    func clear() {
        cancel()
        candidates = []
        completedLegs = 0
        message = nil
    }

    func unavailable(_ reason: String) {
        clear()
        message = reason
    }

    private func calculate(ring: Int, points: [Coordinate], leg: Int, legs: [PlannedCandidate],
                           original: Candidate?, id: UUID) {
        guard id == runID, isSearching, eligible(), let directions else {
            if id == runID, isSearching { finish("The round trip was interrupted. Try again.") }
            return
        }
        requestActive = true
        directions.calculate(DirectionsQuery(origin: points[leg], destination: points[leg + 1], avoidTolls: preferences.avoidTolls,
                                             avoidHighways: preferences.avoidHighways, alternatives: false)) { [weak self] result in
            guard let self, id == runID, isSearching else { return }
            requestActive = false
            guard eligible() else { return finish("The round trip was interrupted. Try again.") }
            guard let answer = (try? result.get())?.first, answer.isDrawableOffApple else { return complete(ring: ring, candidate: original, id: id) }
            completedLegs += 1
            let found = legs + [answer]
            if leg + 1 < points.count - 1 {
                return schedule { [weak self] in self?.calculate(ring: ring, points: points, leg: leg + 1, legs: found, original: original, id: id) }
            }
            guard let candidate = candidate(ring, legs: found) else { return complete(ring: ring, candidate: original, id: id) }
            if original == nil, abs(candidate.rating.distanceMetres - targetMetres) / targetMetres > 0.2,
               let origin {
                let revisedDistance = targetMetres * min(max(targetMetres / candidate.rating.distanceMetres, 0.5), 2)
                let revised = LoopPlanner.rings(from: origin, distanceMetres: revisedDistance, direction: direction)
                if revised.indices.contains(ring) {
                    return schedule { [weak self] in self?.calculate(ring: ring, points: revised[ring], leg: 0, legs: [], original: candidate, id: id) }
                }
            }
            let best = original.map { abs($0.rating.distanceMetres - targetMetres) < abs(candidate.rating.distanceMetres - targetMetres) ? $0 : candidate }
                ?? candidate
            complete(ring: ring, candidate: best, id: id)
        }
    }

    private func complete(ring: Int, candidate: Candidate?, id: UUID) {
        if let candidate {
            candidates.append(candidate)
            candidates.sort { $0.rating.value > $1.rating.value }
        }
        if ring + 1 < rings.count {
            schedule { [weak self] in
                guard let self else { return }
                calculate(ring: ring + 1, points: rings[ring + 1], leg: 0, legs: [], original: nil, id: id)
            }
        } else {
            finish(candidates.isEmpty ? "No round trip was found on the maps on this phone. Try another direction or a shorter distance." : nil)
        }
    }

    private func schedule(_ action: @escaping @MainActor () -> Void) {
        next?.cancel()
        next = timers.schedule(after: .milliseconds(50), action)
    }

    private func candidate(_ id: Int, legs: [PlannedCandidate]) -> Candidate? {
        var points: [Coordinate] = [], steps: [PlannedStep] = []
        for leg in legs {
            var part = leg.route.steps.filter { !$0.points.isEmpty }
            guard let first = part.first?.points.first, let last = part.last?.points.last,
                  let drawnFirst = leg.line.first, let drawnLast = leg.line.last, first != last,
                  first.distance(to: drawnFirst) <= 30, last.distance(to: drawnLast) <= 30,
                  points.last.map({ $0.distance(to: first) <= 30 }) ?? true else { return nil }
            if let previous = points.last { part[0].points[0] = previous }
            for step in part {
                for point in step.points where points.last != point { points.append(point) }
            }
            steps.append(contentsOf: part)
        }
        guard points.count >= 2, let first = points.first, let last = points.last, first.distance(to: last) <= 30,
              let final = steps.indices.last, let end = steps[final].points.indices.last else { return nil }
        points[points.count - 1] = first
        steps[final].points[end] = first
        let route = PlannedRoute(steps: steps,
                                 expectedTravelSeconds: legs.reduce(0) { $0 + $1.route.expectedTravelSeconds })
        guard let rating = LoopPlanner.rating(route, targetMetres: targetMetres), rating.distanceMetres >= 100 else { return nil }
        return Candidate(id: id, points: points, route: route, rating: rating)
    }

    private func finish(_ message: String?) {
        cancel()
        self.message = message
    }
}
