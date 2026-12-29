package com.clusternav.core.session

object ItineraryPolicy {
    sealed class Arrival {
        data class ReachedStop(val context: RideContext) : Arrival()
        data object Completed : Arrival()
        data object Ignored : Arrival()
    }

    enum class Refusal { TOO_MANY_STOPS, WRONG_PHASE }

    sealed class Outcome {
        data class Success(val context: RideContext) : Outcome()
        data class Failure(val refusal: Refusal) : Outcome()
    }

    fun arrival(context: RideContext): Arrival = when (context.phase) {
        LegPhase.TO_STOP -> Arrival.ReachedStop(context.arrivingAtStop())
        LegPhase.TO_FINAL -> Arrival.Completed
        LegPhase.AT_STOP -> Arrival.Ignored
    }

    fun continueJourney(context: RideContext): Outcome {
        if (context.phase != LegPhase.AT_STOP) return Outcome.Failure(Refusal.WRONG_PHASE)
        return Outcome.Success(context.leavingStopBehind())
    }

    fun skipStop(context: RideContext): Outcome {
        if (context.phase != LegPhase.TO_STOP) return Outcome.Failure(Refusal.WRONG_PHASE)
        return Outcome.Success(context.leavingStopBehind())
    }

    fun addStop(stop: RideDestination, to: RideContext): Outcome {
        if (to.phase == LegPhase.AT_STOP) return Outcome.Failure(Refusal.WRONG_PHASE)
        if (to.itinerary.isFull) return Outcome.Failure(Refusal.TOO_MANY_STOPS)
        return Outcome.Success(to.goingFirstTo(stop))
    }
}
