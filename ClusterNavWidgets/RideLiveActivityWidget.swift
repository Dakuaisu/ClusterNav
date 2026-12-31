import ActivityKit
import AppIntents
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
                               destination: context.state.destination ?? context.attributes.destination, isStale: context.isStale)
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
                            Text("Est. arrival").font(.caption2).foregroundStyle(.secondary)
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
                    HStack(spacing: 12) {
                        Text(state.detail).font(.subheadline).lineLimit(1).foregroundStyle(.secondary)
                            .privacySensitive()
                        if let actions = state.actions {
                            Spacer(minLength: 0)
                            RideActionButtons(actions: actions)
                        }
                    }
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

    /// "14.2 km · Recording · 24:10", for a ride without a destination.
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
                        Label(state.detail, systemImage: state.detail == "Recording" ? "record.circle" : "circle.slash")
                            .labelStyle(.titleAndIcon)
                        Text("·")
                        // Last, because it keeps room for the hours before there are any.
                        RideClock(since: since)
                    }
                }
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .lineLimit(1)
                if let medical = state.medicalLine, !medical.isEmpty {
                    Text("Medical: \(medical)").font(.caption).lineLimit(2).privacySensitive()
                }
            }
            Spacer(minLength: 0)
        }
    }

    /// Beside the buttons there is no room for the destination, which the rider knows.
    private var isNarrow: Bool { state.actions != nil }

    private var route: some View {
        let presentation = RideActivityPresentation(state: state)
        return HStack(alignment: .top, spacing: 16) {
            RideManeuverSymbol(state: state)
                .font(.system(size: 44, weight: .bold))
                .frame(width: 56)
            VStack(alignment: .leading, spacing: 2) {
                Text(state.headline).font(.title.weight(.bold)).monospacedDigit().lineLimit(1)
                    .minimumScaleFactor(0.7)
                if !state.detail.isEmpty, state.detail != destination {
                    Text(state.detail).font(.subheadline).lineLimit(1).privacySensitive()
                }
                if let medical = state.medicalLine, !medical.isEmpty {
                    Text("Medical: \(medical)").font(.caption).lineLimit(2).privacySensitive()
                }
                if state.arrival != nil || !state.remaining.isEmpty {
                    let lines = isNarrow ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2)) : AnyLayout(HStackLayout(spacing: 4))
                    lines {
                        if let arrival = state.arrival {
                            HStack(spacing: 4) {
                                Text("Est. arrival")
                                Text(arrival, style: .time)
                            }
                        }
                        if !state.remaining.isEmpty {
                            Text(state.arrival == nil || isNarrow ? state.remaining : "· \(state.remaining)")
                        }
                    }
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                }
                HStack(spacing: 4) {
                    if !isNarrow {
                        Text("To")
                        Text(destination.isEmpty ? "Destination unavailable" : destination)
                            .privacySensitive()
                            .truncationMode(.middle)
                        Spacer(minLength: 8)
                    }
                    let bike = presentation.bikeStatus(isStale: isStale)
                    Label(bike.short, systemImage: BikeSymbol.filled)
                        .labelStyle(.titleAndIcon)
                        .fixedSize()
                        .accessibilityLabel(bike.spoken)
                }
                .font(.caption)
                .foregroundStyle(.secondary)
                .lineLimit(1)
            }
            Spacer(minLength: 0)
            // Beside the text: below it they would not fit in the height iOS allows.
            if let actions = state.actions {
                VStack(spacing: 8) { RideActionButtons(actions: actions) }
            }
        }
    }
}

/// The app's own symbols for these. Its size is for gloves.
private struct RideActionButtons: View {
    let actions: RideActivityAttributes.Actions

    var body: some View {
        if actions.blocksRoad {
            Button(intent: BlockRoadButtonIntent()) { face("nosign") }
                .buttonStyle(.plain)
                .accessibilityLabel("Road blocked ahead")
        }
        if let stop = actions.skipsStop {
            Button(intent: SkipStopButtonIntent(stop: stop.uuidString)) { face("forward.end") }
                .buttonStyle(.plain)
                .accessibilityLabel("Skip the next stop")
        }
    }

    private func face(_ symbol: String) -> some View {
        Image(systemName: symbol)
            .font(.title2.weight(.semibold))
            .frame(width: 60, height: 48)
            .background(.white.opacity(0.18), in: RoundedRectangle(cornerRadius: 14))
            .contentShape(Rectangle())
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
        case "Paused", "Guidance paused", "Guidance unavailable": return "Paused"
        case "Follow the route": return "Route"
        case "Arrived": return "Arrived"
        case "No updates": return "Paused"
        default: return "Status"
        }
    }

    func bikeStatus(isStale: Bool) -> (short: String, spoken: String) {
        guard !isStale, let connected = state.bikeConnected else { return ("Unknown", "Bike status unavailable") }
        return connected ? ("Connected", "Bike: last reported connected") : ("Disconnected", "Bike: last reported disconnected")
    }
}
