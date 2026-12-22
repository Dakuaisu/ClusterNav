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
            LockScreenRideView(state: context.isStale ? .stale : context.state,
                               destination: context.attributes.destination, isStale: context.isStale)
                .activityBackgroundTint(.black.opacity(0.8))
                .activitySystemActionForegroundColor(.white)
        } dynamicIsland: { context in
            let state = context.isStale ? RideActivityAttributes.ContentState.stale : context.state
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
        let presentation = RideActivityPresentation(state: state)
        HStack(alignment: .top, spacing: 16) {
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
        .foregroundStyle(isLuminanceReduced ? Color.secondary : Color.white)
        .padding()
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
