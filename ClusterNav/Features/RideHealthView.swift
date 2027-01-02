import RideCore
import SwiftUI

/// What works and what doesn't, most important first, with the safe action.
struct RideHealthView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let health: RideHealth
    let openBike: () -> Void

    var body: some View {
        if health.items.isEmpty {
            Label(health.primary.message, systemImage: "checkmark.seal.fill")
                .foregroundStyle(RideTheme.good)
                .accessibilityIdentifier("rideHealth")
        } else {
            let layout = dynamicTypeSize.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(alignment: .firstTextBaseline))
            ForEach(Array(health.items.enumerated()), id: \.offset) { index, item in
                layout {
                    Label(item.message, systemImage: Self.symbol(item))
                        .foregroundStyle(Self.tint(item.severity))
                        .font(index == 0 ? .body.weight(.semibold) : .subheadline)
                    if !dynamicTypeSize.isAccessibilitySize { Spacer(minLength: 8) }
                    if let action = item.action { actionButton(action) }
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier(index == 0 ? "rideHealth" : "rideHealth-\(index)")
            }
        }
    }

    @ViewBuilder
    private func actionButton(_ action: RideHealth.Action) -> some View {
        switch action {
        case .openSettings:
            Button {
                if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
            } label: {
                Text("Settings").modifier(HealthActionLabel())
            }
            .buttonStyle(PressStyle())
        case .retryRoute:
            Button { model.requestReroute(.manual) } label: { Text("Retry").modifier(HealthActionLabel()) }.buttonStyle(PressStyle())
        case .reconnectBike:
            if model.bike.rememberedBikeID != nil {
                switch model.bike.state {
                case .idle, .failed:
                    Button { model.bike.connectRemembered() } label: { Text("Connect").modifier(HealthActionLabel()) }
                        .buttonStyle(PressStyle())
                case .unavailable:
                    Button(action: openBike) { Text("Bike settings").modifier(HealthActionLabel()) }
                        .buttonStyle(PressStyle())
                default:
                    EmptyView()
                }
            }
        case .allowSpeaker:
            Button { model.allowPhoneSpeaker() } label: { Text("Use speaker").modifier(HealthActionLabel()) }.buttonStyle(PressStyle())
        case .confirmLeg, .resumeRide:
            EmptyView()
        }
    }

    static func symbol(_ item: RideHealth.Item) -> String {
        switch item.kind {
        case .position: "location.slash"
        case .route: "arrow.triangle.branch"
        case .confirmation: "hand.raised"
        case .dashboard: "gauge.with.dots.needle.0percent"
        case .voice: "speaker.slash"
        case .phone: "thermometer.sun.fill"
        }
    }

    static func tint(_ severity: RideHealth.Severity) -> Color {
        switch severity {
        case .ok: RideTheme.good
        case .info: .secondary
        case .warning: RideTheme.warning
        case .critical: .red
        }
    }
}

private struct HealthActionLabel: ViewModifier {
    func body(content: Content) -> some View {
        content
            .font(.body.weight(.semibold))
            .foregroundStyle(.tint)
            .padding(.horizontal, 16)
            .frame(minWidth: 60, minHeight: 60)
            .background(Color.primary.opacity(0.08), in: Capsule())
            .contentShape(Capsule())
    }
}

/// Recalculate during a ride, with progress, Cancel and Retry.
struct RouteOperationRow: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    private var actionLayout: AnyLayout {
        dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(spacing: 12))
    }

    var body: some View {
        switch model.routeOperation {
        case .idle where model.mode == .simulation:
            EmptyView()
        case .idle:
            Button {
                model.requestReroute(.manual)
            } label: {
                Label("Recalculate route", systemImage: "arrow.triangle.2.circlepath")
            }
            .accessibilityIdentifier("recalculateButton")
        case .preparing(let reason):
            actionLayout {
                ProgressView()
                Text(reason == .replacement ? "Preparing the new route…" : "Recalculating…")
                if !dynamicTypeSize.isAccessibilitySize { Spacer() }
                Button("Cancel") { model.cancelRouteOperation() }.buttonStyle(.bordered)
                    .accessibilityIdentifier("cancelRerouteButton")
            }
            .controlSize(.large)
        case .failed(let reason, let message):
            VStack(alignment: .leading, spacing: 8) {
                Label("Couldn't find a new route. Current route kept.", systemImage: "exclamationmark.triangle").foregroundStyle(RideTheme.warning)
                    .accessibilityIdentifier("rerouteError")
                Text(message).font(.footnote).foregroundStyle(.secondary)
                actionLayout {
                    if reason != .replacement {
                        Button("Retry") { model.requestReroute(.manual) }.buttonStyle(.bordered)
                            .accessibilityIdentifier("retryRerouteButton")
                    }
                    Button("Dismiss") { model.dismissRouteError() }.buttonStyle(.bordered)
                }
                .controlSize(.large)
            }
        }
    }
}

/// Leg one is done; nothing is guided until the rider continues.
struct AtStop: View {
    @Environment(AppModel.self) private var model
    let pending: AppModel.PendingDestination
    @State private var confirmingEnd = false

    var body: some View {
        let stopName = model.ride?.itinerary.stop?.label ?? ""
        Section {
            Label("You've reached \(stopName.isEmpty ? "your stop" : stopName).", systemImage: "mappin.circle.fill")
                .font(.title3.weight(.semibold))
            if case .failed(_, let message) = model.routeOperation {
                Label(message, systemImage: "exclamationmark.triangle").foregroundStyle(RideTheme.warning)
            }
            Button {
                model.continueJourney()
            } label: {
                Label("Continue to \(RideView.title(pending))", systemImage: "location.north.fill")
            }
            .buttonStyle(PrimaryButtonStyle())
            .accessibilityIdentifier("continueToFinalButton")
        } footer: {
            Text("A new route from where you are now is calculated when you continue.")
        }
        Section {
            Button("End ride", role: .destructive) { confirmingEnd = true }
                .frame(maxWidth: .infinity)
                .accessibilityIdentifier("endAtStopButton")
                .modifier(EndRideQuestion(isPresented: $confirmingEnd))
        }
    }
}

/// An alert, because a confirmation dialog shows no Cancel button since iOS 26.
struct EndRideQuestion: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var isPresented: Bool

    func body(content: Content) -> some View {
        content.alert("End this ride?", isPresented: $isPresented) {
            Button("End ride", role: .destructive) { model.stopNavigation() }
            Button("Cancel", role: .cancel) {}
        } message: {
            if model.group.isActive {
                Text("You also leave your group ride and stop sharing your position.")
            } else if model.freeRide != nil {
                Text("Rides under a minute are not kept.")
            }
        }
    }
}

/// Offered after an interruption. Nothing is requested until Resume.
struct RecoveryPrompt: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if let offer = model.recoveryOffer {
            Section {
                Group {
                    switch offer {
                    case .resume(let intent):
                        Text("Your ride to \(Self.name(intent.context)) was interrupted.")
                        Button { model.resumeRecovery() } label: { Text("Resume").prominentLabel() }
                            .buttonStyle(.borderedProminent)
                            .accessibilityIdentifier("resumeRideButton")
                    case .unfinishedStart(let pending, let previous):
                        Text("A route change to \(Self.name(pending.context)) may not have started before the app stopped.")
                        Button("Use the new destination") { model.resumeRecovery(usePending: true) }
                            .accessibilityIdentifier("resumeRideButton")
                        if let previous {
                            Button("Resume the ride to \(Self.name(previous.context))") { model.resumeRecovery(usePending: false) }
                        }
                    }
                }
                .disabled(model.mode == .simulation)
                Button("Discard", role: .destructive) { model.discardRecovery() }
                    .accessibilityIdentifier("discardRecoveryButton")
            } header: {
                Text("Resume ride?")
            } footer: {
                Text(model.mode == .simulation ? "Turn off Simulation mode to resume it."
                    : "Resuming finds your current position and asks for a fresh route. Directions start only when you tap Start.")
            }
        }
    }

    static func name(_ context: RideContext) -> String {
        context.activeTarget.label.isEmpty ? "your destination" : context.activeTarget.label
    }
}

/// Destinations shared or pasted while you were busy.
struct WaitingDestinations: View {
    @Environment(AppModel.self) private var model
    @State private var confirmingDiscard = false

    var body: some View {
        if !model.inbox.waiting.isEmpty || model.inbox.problem != nil {
            Section {
                ForEach(model.inbox.waiting) { item in
                    InboxRow(item: item)
                }
                if let problem = model.inbox.problem {
                    Text(problem).font(.footnote).foregroundStyle(RideTheme.warning)
                }
                if model.inbox.isDiscardable {
                    Button("Discard saved destinations", role: .destructive) { confirmingDiscard = true }
                        .accessibilityIdentifier("discardInboxButton")
                        .alert("Discard the saved destinations?", isPresented: $confirmingDiscard) {
                            Button("Discard", role: .destructive) { model.inbox.discardStored() }
                            Button("Cancel", role: .cancel) {}
                        } message: {
                            Text("They can't be read by this version.")
                        }
                }
            } header: {
                Text("Waiting destinations")
            } footer: {
                Text("Kept on this phone for 7 days. Opening one asks before any route is requested.")
            }
        }
    }
}

struct InboxRow: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let item: IncomingDestination

    var body: some View {
        let layout = dynamicTypeSize >= .accessibility1
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: 8))
        return layout {
            VStack(alignment: .leading, spacing: 2) {
                Text(item.label.isEmpty ? (item.isResolved ? "Shared place" : "Shared link") : item.label)
                Text(Self.status(item)).font(.caption).foregroundStyle(.secondary)
            }
            .fixedSize(horizontal: false, vertical: true)
            if dynamicTypeSize < .accessibility1 { Spacer(minLength: 8) }
            HStack {
                Button { model.openInboxItem(item.id) } label: {
                    Text(item.status == .accepted ? "Try again" : "Open").frame(minWidth: 44, minHeight: 44)
                }
                .buttonStyle(.bordered)
                .disabled(model.stage != .choosing)
                RowMenu(name: item.label.isEmpty ? "shared place" : item.label) {
                    Button("Remove", systemImage: "trash", role: .destructive) { model.discardInboxItem(item.id) }
                }
            }
        }
        .swipeActions {
            Button("Remove", role: .destructive) { model.discardInboxItem(item.id) }
        }
        .accessibilityIdentifier("inbox-\(item.label)")
    }

    static func status(_ item: IncomingDestination) -> String {
        switch item.status {
        case .pending: "Received \(item.receivedAt.formatted(date: .abbreviated, time: .shortened))"
        case .reserved: "Open"
        case .accepted: "Confirmed but not started - try again when ready"
        case .failed(let reason): reason
        }
    }
}

/// During a ride: what arrived, and what can safely be done with it.
struct QueuedDestinationsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var confirming: IncomingDestination?

    var body: some View {
        List {
            Group {
                Section {
                    ForEach(model.inbox.waiting) { item in
                        VStack(alignment: .leading, spacing: 8) {
                            Text(item.label.isEmpty ? "Shared place" : item.label).font(.headline)
                            if item.isResolved {
                                ViewThatFits(in: .horizontal) {
                                    HStack { choices(for: item) }
                                    VStack(alignment: .leading, spacing: 8) { choices(for: item) }
                                }
                                .buttonStyle(.bordered)
                                .controlSize(.large)
                            } else {
                                Text("Open it after the ride to read the link.").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                } footer: {
                    Text("Only while parked. The current route stays until the new one is ready; if it fails, nothing changes.")
                }
            }
            .listRowBackground(RideTheme.card)
        }
        .rideListStyle()
        .navigationTitle("Waiting destinations")
        .alert("Replace the current destination?", isPresented: Binding(
            get: { confirming != nil }, set: { if !$0 { confirming = nil } }), presenting: confirming) { item in
            Button("Replace") {
                model.replaceDestination(with: item.id)
                dismiss()
            }
            Button("Cancel", role: .cancel) {}
        }
    }

    @ViewBuilder private func choices(for item: IncomingDestination) -> some View {
        if model.ride?.itinerary.isFull == false {
            Button {
                if let coordinate = item.coordinate {
                    model.addStop(RideDestination(coordinate: coordinate, label: item.label, provenance: .shared), inboxItem: item.id)
                    dismiss()
                }
            } label: {
                Text("Add as next stop").frame(minWidth: 60, minHeight: 60)
            }
        }
        Button { confirming = item } label: { Text("Replace destination").frame(minWidth: 60, minHeight: 60) }
    }
}
