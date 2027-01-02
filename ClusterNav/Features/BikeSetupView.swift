import RideCore
import SwiftUI

/// Ordered, parked compatibility check. Each visual step needs the rider's answer;
/// a Bluetooth acknowledgement is reported separately and never counts as "seen".
struct BikeSetupView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var confirmingRestart = false

    private var setup: BikeSetupModel { model.setup }

    var body: some View {
        List {
            Group {
                Section {
                    Text("Step \(setup.step.rawValue + 1) of \(BikeSetupModel.Step.allCases.count): \(setup.step.title)")
                        .font(.headline)
                        .contentTransition(.opacity)
                        .listRowSeparator(.hidden)
                        .accessibilityIdentifier("setupStep")
                    ProgressView(value: Double(setup.step.rawValue + 1), total: Double(BikeSetupModel.Step.allCases.count))
                        .accessibilityLabel("Check progress")
                        .accessibilityValue("Step \(setup.step.rawValue + 1) of \(BikeSetupModel.Step.allCases.count)")
                        .accessibilityIdentifier("setupProgress")
                    content
                    if setup.step == .report, let message = setup.message {
                        Label(message, systemImage: "exclamationmark.triangle").foregroundStyle(RideTheme.warning)
                            .accessibilityIdentifier("setupMessage")
                    }
                }
                if let saved = setup.savedReport(for: model.bike.rememberedBikeID) { lastCheck(saved) }
                Button("Start over", role: .destructive) { confirmingRestart = true }
                    .accessibilityIdentifier("setupRestart")
            }
            .listRowBackground(RideTheme.card)
        }
        .rideListStyle()
        .bottomActions(isShown: setup.step != .report) {
            VStack(alignment: .leading, spacing: 8) {
                if let message = setup.message {
                    Label(message, systemImage: "exclamationmark.triangle").foregroundStyle(RideTheme.warning)
                        .accessibilityIdentifier("setupMessage")
                }
                Button("Next") { setup.next() }
                    .buttonStyle(PrimaryButtonStyle())
                    .accessibilityIdentifier("setupNext")
            }
        }
        .animation(reduceMotion ? nil : .snappy, value: setup.step)
        .navigationTitle("Check this bike")
        .navigationBarTitleDisplayMode(.inline)
        .alert("Start over?", isPresented: $confirmingRestart) {
            Button("Start over", role: .destructive) { setup.restart() }
                .accessibilityIdentifier("setupRestartConfirm")
            Button("Cancel", role: .cancel) { }
                .accessibilityIdentifier("setupRestartCancel")
        } message: {
            Text("Your current check progress will be lost.")
        }
        .onAppear { setup.appeared() }
        .onDisappear { setup.disappeared() }
    }

    private func lastCheck(_ saved: BikeCapabilityReport) -> some View {
        Section {
            Text("Parked checks can't show two things. On a ride with a route running, keep the phone locked for at least 2 minutes and ride through at least five turns. Answer here afterwards, parked.")
            VStack(alignment: .leading, spacing: 6) {
                Text("Phone locked: did the arrows carry on?")
                ObservationPicker(title: "Phone locked: did the arrows carry on?", value: saved.lockedPhone) {
                    setup.observeRoad(for: model.bike.rememberedBikeID, lockedPhone: $0)
                }
                .accessibilityIdentifier("lockedPhonePicker")
            }
            VStack(alignment: .leading, spacing: 6) {
                Text("Riding: did every arrow match its turn and count down?")
                ObservationPicker(title: "Riding: did every arrow match its turn and count down?", value: saved.moving) {
                    setup.observeRoad(for: model.bike.rememberedBikeID, moving: $0)
                }
                .accessibilityIdentifier("movingPicker")
            }
            ShareLink(item: saved.shareText) { Label("Share the report", systemImage: "square.and.arrow.up") }
                .accessibilityIdentifier("shareBikeCheck")
            Text(saved.shareText).font(.caption2.monospaced()).textSelection(.enabled)
            Link(destination: BikeSetupModel.reportForm) { Label("Report how it went", systemImage: "exclamationmark.bubble") }
                .accessibilityIdentifier("dashboardFormLink")
        } header: {
            Text("Last finished check")
        } footer: {
            Text("The report has the kind of dashboard, your answers, and the app, iOS and iPhone versions. It has no Bluetooth name, serial number or place. Read it before you share it: GitHub issues are public. If the dashboard and the road disagree, follow the road.")
        }
    }

    @ViewBuilder
    private var content: some View {
        switch setup.step {
        case .parked:
            Label("Park the bike. Ignition on, engine off. Don't do this while riding.", systemImage: "parkingsign.circle")
        case .connect:
            LinkStatusRow(state: model.bike.state)
            Text("Connect on the Bike tab if needed, then tap Next.").foregroundStyle(.secondary)
        case .link:
            LabeledContent("Navigation channel", value: setup.report.gatt.label)
            LabeledContent("Writes", value: setup.report.writeMode)
            LabeledContent("Largest write", value: "\(setup.report.maximumWrite) bytes")
            Text("These come from the bike's Bluetooth service, not from the dashboard display.")
                .font(.footnote).foregroundStyle(.secondary)
        case .clear:
            Button("Clear the dashboard") { setup.sendClear() }
                .accessibilityIdentifier("setupClear")
            LabeledContent("Bluetooth result", value: setup.clearRequest != nil && setup.report.clearTransport == .notRun
                           ? "Waiting for the bike" : setup.report.clearTransport.label)
            Button("Check again") { setup.refreshClear() }
            Text("This only says whether the bike's Bluetooth accepted the clear, not what the dashboard shows.")
                .font(.footnote).foregroundStyle(.secondary)
        case .samples:
            ForEach(BikeSetupModel.samples) { sample in
                VStack(alignment: .leading, spacing: 6) {
                    Button("Send: \(sample.label)") { setup.send(sample) }
                        .buttonStyle(.borderless)
                    ObservationPicker(title: "Did the dashboard show it?",
                                      value: setup.report.samples[sample.id] ?? .notRun) { setup.observe(sample, $0) }
                }
            }
        case .stopFrame:
            Button("1. Show a right-turn arrow") { setup.showArrow() }
                .accessibilityIdentifier("setupShowArrow")
            if setup.arrowShown {
                ObservationPicker(title: "Did the arrow appear?", value: setup.report.arrowAppeared) { setup.observeArrow($0) }
            }
            if setup.report.arrowAppeared == .pass {
                Button("2. Turn navigation off") { setup.turnNavigationOff() }
                if setup.stopFrameRequested {
                    ObservationPicker(title: "Did the arrow disappear?", value: setup.report.stopFrameVisual) {
                        setup.observeStopFrame($0)
                    }
                }
            } else if setup.report.arrowAppeared != .notRun {
                Text("Without seeing the arrow, whether it disappears can't be checked: recorded as inconclusive.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        case .status:
            Text(model.bike.profile.id != .bajajOTC
                 ? "This step is for Bajaj dashboards. Tap Next to skip it."
                 : model.statusProfile == nil
                 ? "The app isn't sending phone status to this dashboard. Tap Next to skip this step."
                 : "With status packets on, check the phone battery and signal bars on the dashboard.")
            if model.bike.profile.id == .bajajOTC, model.statusProfile != nil {
                ObservationPicker(title: "Battery and signal shown?", value: setup.report.statusVisual) { setup.observeStatus($0) }
            }
        case .reconnect:
            LinkStatusRow(state: model.bike.state)
            Text("Switch the ignition off for 10 seconds, then on. Watch whether the app reconnects by itself.")
            ObservationPicker(title: "Reconnected by itself?", value: setup.report.reconnect) { setup.observeReconnect($0) }
        case .report:
            LabeledContent("Result", value: setup.report.verdict)
                .accessibilityIdentifier("setupVerdict")
            LabeledContent("Bluetooth service", value: setup.report.gatt.label)
            LabeledContent("Clear (Bluetooth)", value: setup.report.clearTransport.label)
            ForEach(BikeSetupModel.samples) { sample in
                LabeledContent(sample.label, value: (setup.report.samples[sample.id] ?? .notRun).label)
            }
            LabeledContent("Test arrow (seen)", value: setup.report.arrowAppeared.label)
            LabeledContent("Navigation off (seen)", value: setup.report.stopFrameVisual.label)
            LabeledContent("Phone status (seen)", value: setup.report.statusVisual.label)
            LabeledContent("Reconnect", value: setup.report.reconnect.label)
            Text("Checked parked, with this app version and calibration. It doesn't prove behaviour while riding.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }
}

private struct ObservationPicker: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let title: String
    let value: SetupObservation
    let set: @MainActor @Sendable (SetupObservation) -> Void

    var body: some View {
        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 8) {
                Text(title).font(.subheadline)
                ForEach([SetupObservation.pass, .fail, .inconclusive], id: \.self) { option in
                    Button {
                        set(option)
                    } label: {
                        Label(option == .pass ? "Yes" : option == .fail ? "No" : "Not sure",
                              systemImage: value == option ? "checkmark.circle.fill" : "circle")
                            .frame(maxWidth: .infinity, minHeight: RideTheme.parkedTarget, alignment: .leading)
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(value == option ? .isSelected : [])
                }
            }
        } else {
            Picker(title, selection: Binding(get: { value }, set: { set($0) })) {
                Text("Yes").tag(SetupObservation.pass)
                Text("No").tag(SetupObservation.fail)
                Text("Not sure").tag(SetupObservation.inconclusive)
            }
            .pickerStyle(.segmented)
        }
    }
}
