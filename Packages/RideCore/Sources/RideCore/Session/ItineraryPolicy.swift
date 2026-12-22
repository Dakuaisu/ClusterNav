import Foundation

/// Pure transitions of a journey with stops. Each returns the proposed next context;
/// the owner applies it only when the matching route change has been committed.
/// A stop is never skipped silently and its arrival never counts as the end.
public enum ItineraryPolicy {
    public enum Arrival: Sendable, Equatable {
        /// A leg ended at a stop; the journey waits for an explicit Continue.
        case reachedStop(RideContext)
        /// The final destination: the journey is complete.
        case completed
        /// Not a leg end (e.g. a repeated arrival while already at the stop).
        case ignored
    }

    public enum Refusal: Error, Sendable, Equatable {
        case tooManyStops
        case wrongPhase
    }

    public static func arrival(_ context: RideContext) -> Arrival {
        switch context.phase {
        case .toStop:
            var next = context
            next.arriveAtStop()
            return .reachedStop(next)
        case .toFinal:
            return .completed
        case .atStop:
            return .ignored
        }
    }

    /// From the stop on to the next one, or to the final destination after the last.
    public static func continueJourney(_ context: RideContext) -> Result<RideContext, Refusal> {
        guard context.phase == .atStop else { return .failure(.wrongPhase) }
        var next = context
        next.leaveStopBehind()
        return .success(next)
    }

    /// Before reaching the stop: go straight to whatever comes after it instead.
    public static func skipStop(_ context: RideContext) -> Result<RideContext, Refusal> {
        guard context.phase == .toStop else { return .failure(.wrongPhase) }
        var next = context
        next.leaveStopBehind()
        return .success(next)
    }

    /// Adds a stop while riding. It becomes the next one, ahead of any others.
    public static func addStop(_ stop: RideDestination, to context: RideContext) -> Result<RideContext, Refusal> {
        guard context.phase != .atStop else { return .failure(.wrongPhase) }
        guard !context.itinerary.isFull else { return .failure(.tooManyStops) }
        var next = context
        next.goFirst(to: stop)
        return .success(next)
    }
}
