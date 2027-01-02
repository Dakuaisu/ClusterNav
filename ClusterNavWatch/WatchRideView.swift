import SwiftUI

struct WatchRideView: View {
    @Environment(\.scenePhase) private var scenePhase
    let model: WatchCompanionModel

    var body: some View {
        ScrollView {
            VStack(spacing: 8) {
                if let deadline = model.snapshot?.crash?.deadline, deadline > Date() {
                    TimelineView(.periodic(from: .now, by: 1)) { content(at: $0.date) }
                } else if let expiry = model.snapshot?.guidanceExpiresAt, expiry > Date() {
                    TimelineView(.explicit([Date(), expiry])) { content(at: $0.date) }
                } else {
                    content(at: Date())
                }
                if model.snapshot?.crash == nil {
                    Button(model.navigation.isActive || model.navigation.status == .requesting ? "Stop cues" : "Start cues") {
                        if model.navigation.isActive || model.navigation.status == .requesting {
                            model.navigation.stop()
                        } else {
                            model.navigation.start()
                        }
                    }
                    .accessibilityIdentifier("watchStartStop")
                    Text(sessionStatus).font(.footnote).foregroundStyle(.secondary)
                }
                if !model.reachable { Text("Phone not reachable. Cues may be missed.").font(.footnote) }
                if let message = model.actionMessage { Text(message).font(.footnote) }
            }
            .frame(maxWidth: .infinity)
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
                Text("Check the phone when safe for emergency options.").font(.footnote)
            }
            Button("I'm OK") { model.okay(crash.id) }
                .buttonStyle(.borderedProminent)
                .disabled(!model.reachable)
                .accessibilityIdentifier("watchOkay")
        } else if model.snapshot?.crash != nil {
            Text("Phone status is out of date. Check when safe.").font(.headline)
        } else if let snapshot = model.snapshot, snapshot.guidanceIsFresh(at: now),
                  let symbol = snapshot.symbol, let distance = snapshot.distance {
            Image(systemName: symbol)
                .font(.system(size: 48, weight: .bold))
                .accessibilityLabel(snapshot.directionAccessibilityLabel)
                .accessibilityIdentifier("watchDirection")
            Text(distance).font(.title2.bold()).monospacedDigit()
        } else {
            Text("Guidance unavailable").font(.headline)
        }
    }

    private var sessionStatus: String {
        switch model.navigation.status {
        case .stopped: "Starting cues requests watch location and uses it in the background until stopped. The phone ride continues separately."
        case .requesting: "Waiting for location permission."
        case .active: "Watch cues are active."
        case .denied: "Watch location is off. Change it in Settings when parked."
        }
    }

}
