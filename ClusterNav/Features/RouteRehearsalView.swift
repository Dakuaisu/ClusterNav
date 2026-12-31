import RideCore
import SwiftUI

/// Parked walk-through of the previewed route: every maneuver in order, each with the
/// cue the rider will hear, played on the audio output selected now.
struct RouteRehearsalView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var current = 0
    @State private var positionExpired = false

    var body: some View {
        let steps = model.rehearsalSteps
        List {
            Group {
                Section {
                    Text("Route preview - not live guidance")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
                if steps.isEmpty {
                    Text("This route is no longer open. Go back and choose a route again.")
                        .foregroundStyle(.secondary)
                } else if !model.rehearsalCanShowTurns || positionExpired {
                    Text("Waiting for an accurate GPS position to show turns")
                        .foregroundStyle(.secondary)
                        .accessibilityIdentifier("rehearsalWaitingForGPS")
                } else {
                    let step = steps[min(current, steps.count - 1)]
                    Section {
                        TurnCard(snapshot: nil, rehearsal: step)
                        Text(RouteRehearsal.cue(for: step, style: model.voiceStyle, language: model.voice.language) ?? "The app does not announce this turn.")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                            .accessibilityIdentifier("rehearsalCue")
                        HStack(spacing: 10) {
                            stepButton("chevron.left", label: "Previous") { move(-1, in: steps) }
                                .disabled(current == 0)
                                .accessibilityIdentifier("rehearsalPrevious")
                            Button {
                                model.hearRehearsalCue(step)
                            } label: {
                                Label("Hear it", systemImage: "speaker.wave.2.fill")
                            }
                            .buttonStyle(PrimaryButtonStyle())
                            .accessibilityIdentifier("rehearsalHear")
                            stepButton("chevron.right", label: "Next") { move(1, in: steps) }
                                .disabled(current >= steps.count - 1)
                                .accessibilityIdentifier("rehearsalNext")
                        }
                        .padding(.vertical, 6)
                        .listRowSeparator(.hidden)
                    } header: {
                        Text("Step \(min(current, steps.count - 1) + 1) of \(steps.count)")
                    } footer: {
                        Text(audioNote)
                    }

                    Section("Whole route") {
                        ForEach(Array(steps.enumerated()), id: \.offset) { index, step in
                            Button {
                                withAnimation(reduceMotion ? nil : .snappy) { current = index }
                                model.voice.stopSample()
                            } label: {
                                HStack(spacing: 12) {
                                    Image(systemName: TurnCard.symbol(for: step.maneuver))
                                        .font(.title3)
                                        .frame(width: 32)
                                        .foregroundStyle(index == current ? RideTheme.cobalt : Color.secondary)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(Self.title(step)).foregroundStyle(Color.primary)
                                        Text("After \(Format.distance(Double(step.distanceMetres)))")
                                            .font(.caption)
                                            .foregroundStyle(Color.secondary)
                                    }
                                }
                            }
                            .accessibilityAddTraits(index == current ? .isSelected : [])
                            .accessibilityIdentifier("rehearsalStep-\(index)")
                        }
                    }
                }
            }
            .listRowBackground(RideTheme.card)
        }
        .rideListStyle()
        .navigationTitle("Rehearse the route")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: model.lastFixTime) {
            positionExpired = false
            guard model.mode == .live, let fix = model.provider?.lastFix else { return }
            let expiry = min(fix.expiresAt, fix.measuredAt + RideHealthEvaluator.maxMeasurementAge)
            let remaining = expiry.duration(since: model.clock.now)
            if remaining > .zero { try? await Task.sleep(for: remaining) }
            guard !Task.isCancelled else { return }
            positionExpired = true
            model.voice.stopSample()
        }
        .onDisappear { model.voice.stopSample() }
    }

    private func stepButton(_ symbol: String, label: String, perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            Image(systemName: symbol)
                .font(.headline)
                .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                .frame(width: 56, height: 56)
                .background(Color.primary.opacity(0.1), in: Circle())
                .contentShape(Circle())
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(label)
    }

    private func move(_ by: Int, in steps: [GuidanceStep]) {
        // The route may have become shorter since.
        let shown = min(current, steps.count - 1)
        withAnimation(reduceMotion ? nil : .snappy) { current = min(max(shown + by, 0), steps.count - 1) }
        model.voice.stopSample()
    }

    private var audioNote: String {
        let output = "Plays through \(model.voice.outputName)."
        if let reason = model.voice.holdReason { return "\(output) \(reason)" }
        return model.voiceEnabled ? "\(output) Only while parked."
            : "\(output) Spoken directions are off, so these cues will not play during the ride."
    }

    static func title(_ step: GuidanceStep) -> String {
        let phrase = VoicePromptPlanner.phrase(step, roads: false)
        let name = phrase.prefix(1).uppercased() + phrase.dropFirst()
        return step.roadText.map { "\(name) - \($0)" } ?? name
    }
}
