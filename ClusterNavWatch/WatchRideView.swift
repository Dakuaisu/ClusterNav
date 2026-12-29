import SwiftUI

struct WatchRideView: View {
    @Environment(\.scenePhase) private var scenePhase
    let model: WatchCompanionModel

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            ScrollView {
                VStack(spacing: 8) {
                    content(at: context.date)
                    Button(model.navigation.isActive || model.navigation.status == .requesting ? "Stop" : "Start") {
                        if model.navigation.isActive || model.navigation.status == .requesting {
                            model.navigation.stop()
                        } else {
                            model.navigation.start()
                        }
                    }
                    .accessibilityIdentifier("watchStartStop")
                    Text(sessionStatus).font(.footnote).foregroundStyle(.secondary)
                    if !model.reachable { Text("Phone not reachable. Check the phone.").font(.footnote) }
                    if let message = model.actionMessage { Text(message).font(.footnote) }
                }
                .frame(maxWidth: .infinity)
            }
        }
        .background(Color.black)
        .foregroundStyle(.white)
        .onAppear { model.navigation.setForeground(scenePhase == .active) }
        .onChange(of: scenePhase) { _, phase in model.navigation.setForeground(phase == .active) }
    }

    @ViewBuilder
    private func content(at now: Date) -> some View {
        if let snapshot = model.snapshot, let crash = snapshot.currentCrash(at: now) {
            Text("Possible crash").font(.headline)
            if let deadline = crash.deadline, deadline > now {
                Text("\(max(0, Int(deadline.timeIntervalSince(now).rounded(.up)))) s")
                    .font(.title2.bold()).monospacedDigit()
            } else {
                Text("Check the phone for emergency options.").font(.footnote)
            }
            Button("I'm OK") { model.okay(crash.id) }
                .buttonStyle(.borderedProminent)
                .disabled(!model.reachable)
                .accessibilityIdentifier("watchOkay")
        } else if model.snapshot?.crash != nil {
            Text("Phone status is out of date. Check the phone.").font(.headline)
        } else if let snapshot = model.snapshot, snapshot.guidanceIsFresh(at: now),
                  let symbol = snapshot.symbol, let distance = snapshot.distance {
            Image(systemName: symbol)
                .font(.system(size: 48, weight: .bold))
                .accessibilityLabel(directionLabel(symbol))
                .accessibilityIdentifier("watchDirection")
            Text(distance).font(.title2.bold()).monospacedDigit()
        } else {
            Text("Waiting for current directions").font(.headline)
        }
    }

    private var sessionStatus: String {
        switch model.navigation.status {
        case .stopped: "Start navigation on the watch."
        case .requesting: "Waiting for location permission."
        case .active: "Watch navigation is active."
        case .denied: "Allow location for ClusterNav in Settings."
        }
    }

    private func directionLabel(_ symbol: String) -> String {
        switch symbol {
        case "arrow.turn.up.left", "arrow.up.left": "Turn left"
        case "arrow.turn.up.right", "arrow.up.right": "Turn right"
        case "arrow.uturn.left": "U-turn left"
        case "arrow.uturn.right": "U-turn right"
        case "arrow.triangle.merge": "Merge"
        case "arrow.triangle.turn.up.right.circle": "Roundabout"
        case "ferry": "Ferry"
        case "flag.checkered": "Arrived"
        case "arrow.up": "Continue straight"
        default: "Follow directions on the phone"
        }
    }
}
