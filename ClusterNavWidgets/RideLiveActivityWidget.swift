import ActivityKit
import SwiftUI
import WidgetKit

@main
struct ClusterNavWidgets: WidgetBundle {
    var body: some Widget {
        RideLiveActivityWidget()
        ParkedBikeWidget()
        QuickRideWidget()
    }
}

/// Next turn on the Lock Screen and in the Dynamic Island while riding.
struct RideLiveActivityWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: RideActivityAttributes.self) { context in
            LockScreenRideView(state: context.isStale ? context.state.expired : context.state,
                               destination: context.attributes.destination, isStale: context.isStale)
                .activityBackgroundTint(.black.opacity(0.8))
                .activitySystemActionForegroundColor(.white)
        } dynamicIsland: { context in
            let state = context.isStale ? context.state.expired : context.state
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    RideManeuverSymbol(state: state)
                        .font(.system(size: 36, weight: .bold))
                }
                DynamicIslandExpandedRegion(.trailing) {
                    if let arrival = state.arrival {
                        VStack(alignment: .trailing, spacing: 2) {
                            Text("Arrive").font(.caption2).foregroundStyle(.secondary)
                            Text(arrival, style: .time).font(.headline)
                        }
                    } else if let since = state.since, !state.warning {
                        VStack(alignment: .trailing, spacing: 2) {
                            Text("Time").font(.caption2).foregroundStyle(.secondary)
                            RideClock(since: since).font(.headline).multilineTextAlignment(.trailing)
                        }
                    }
                }
                DynamicIslandExpandedRegion(.center) {
                    Text(state.headline).font(.title2.weight(.bold)).monospacedDigit().lineLimit(1)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    Text(state.detail).font(.subheadline).lineLimit(1).foregroundStyle(.secondary)
                        .privacySensitive()
                }
            } compactLeading: {
                RideManeuverSymbol(state: state)
            } compactTrailing: {
                CompactRideHeadline(state: state)
            } minimal: {
                RideManeuverSymbol(state: state)
            }
        }
    }
}

struct LockScreenRideView: View {
    @Environment(\.isLuminanceReduced) private var isLuminanceReduced

    let state: RideActivityAttributes.ContentState
    let destination: String
    let isStale: Bool

    var body: some View {
        Group {
            if let since = state.since { freeRide(since) } else { route }
        }
        .foregroundStyle(isLuminanceReduced ? Color.secondary : Color.white)
        .padding()
    }

    /// "14.2 km · 0:24:10 · Recording", for a ride without a destination.
    private func freeRide(_ since: Date) -> some View {
        HStack(spacing: 16) {
            RideManeuverSymbol(state: state)
                .font(.system(size: 34, weight: .bold))
                .frame(width: 56)
            VStack(alignment: .leading, spacing: 2) {
                Text(state.headline).font(.title.weight(.bold)).monospacedDigit().lineLimit(1)
                HStack(spacing: 6) {
                    if state.warning {
                        Text(state.detail)
                    } else {
                        RideClock(since: since)
                        Text("·")
                        Label(state.detail, systemImage: state.detail == "Recording" ? "record.circle" : "circle.slash")
                            .labelStyle(.titleAndIcon)
                    }
                }
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .lineLimit(1)
            }
            Spacer(minLength: 0)
        }
    }

    private var route: some View {
        let presentation = RideActivityPresentation(state: state)
        return HStack(alignment: .top, spacing: 16) {
            RideManeuverSymbol(state: state)
                .font(.system(size: 44, weight: .bold))
                .frame(width: 56)
            VStack(alignment: .leading, spacing: 2) {
                Text(state.headline).font(.title.weight(.bold)).monospacedDigit().lineLimit(1)
                    .minimumScaleFactor(0.7)
                if !state.detail.isEmpty, state.detail != destination,
                   !(state.warning && state.detail == "Bike not connected") {
                    Text(state.detail).font(.subheadline).lineLimit(1).privacySensitive()
                }
                if state.arrival != nil || !state.remaining.isEmpty {
                    HStack(spacing: 4) {
                        if let arrival = state.arrival {
                            Text("Arrive")
                            Text(arrival, style: .time)
                        }
                        if !state.remaining.isEmpty {
                            Text(state.arrival == nil ? state.remaining : "· \(state.remaining)")
                        }
                    }
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                }
                HStack(spacing: 4) {
                    Text("To")
                    Text(destination.isEmpty ? "Destination unavailable" : destination)
                        .privacySensitive()
                        .truncationMode(.middle)
                    Spacer(minLength: 8)
                    let bike = presentation.bikeStatus(isStale: isStale)
                    Label(bike.short, systemImage: "motorcycle.fill")
                        .labelStyle(.titleAndIcon)
                        .fixedSize()
                        .accessibilityLabel(bike.spoken)
                }
                .font(.caption)
                .foregroundStyle(.secondary)
                .lineLimit(1)
            }
            Spacer(minLength: 0)
        }
    }
}

/// Counts up without updates from the app. Sized to its own digits: a timer otherwise
/// takes all the width it is offered.
private struct RideClock: View {
    let since: Date

    var body: some View {
        Text("00:00:00").hidden().overlay(alignment: .leading) {
            Text(timerInterval: since...since.addingTimeInterval(86_400), countsDown: false).lineLimit(1)
        }
        .monospacedDigit()
        .accessibilityElement(children: .combine)
    }
}

private struct RideManeuverSymbol: View {
    @Environment(\.isLuminanceReduced) private var isLuminanceReduced
    let state: RideActivityAttributes.ContentState

    var body: some View {
        Image(systemName: state.symbol)
            .foregroundStyle(isLuminanceReduced ? Color.secondary : (state.warning ? Color.orange : Color.cyan))
    }
}

private struct CompactRideHeadline: View {
    let state: RideActivityAttributes.ContentState

    var body: some View {
        let headline = RideActivityPresentation(state: state).compactHeadline
        // The narrow Dynamic Island in landscape has room for a distance but not for a word.
        ViewThatFits(in: .horizontal) {
            ForEach([Font.system(.caption, design: .monospaced), .system(.caption2, design: .monospaced),
                     .system(size: 8, design: .monospaced)], id: \.self) { font in
                Text(headline)
                    .font(font.weight(.bold))
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)
            }
            Image(systemName: state.symbol)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(state.headline)
    }
}

private struct RideActivityPresentation {
    let state: RideActivityAttributes.ContentState

    private var compactDistance: String? {
        let parts = state.headline.split(whereSeparator: \.isWhitespace)
        guard parts.count == 2, parts[1] == "m" || parts[1] == "km",
              parts[0].contains(where: \.isNumber),
              parts[0].allSatisfy({ $0.isNumber || $0 == "." || $0 == "," }) else { return nil }
        return "\(parts[0])\(parts[1])"
    }

    var compactHeadline: String {
        if let compactDistance { return compactDistance }
        switch state.headline {
        case "Starting…": return "Start"
        case "Rerouting…": return "Reroute"
        case "Ride to route": return "To route"
        case "No GPS": return "No GPS"
        case "Paused", "Guidance paused": return "Paused"
        case "Follow the route": return "Route"
        case "Arrived": return "Arrived"
        case "No updates": return "Paused"
        default: return "Status"
        }
    }

    func bikeStatus(isStale: Bool) -> (short: String, spoken: String) {
        let unknown = ("Unknown", "Bike status unavailable")
        guard !isStale else { return unknown }
        if state.detail == "Bike not connected" {
            return state.warning ? ("Disconnected", "Bike: last reported disconnected") : unknown
        }
        guard !state.warning, compactDistance != nil || state.headline == "Follow the route" else { return unknown }
        return ("Connected", "Bike: last reported connected")
    }
}
