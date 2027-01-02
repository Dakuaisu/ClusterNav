import MessageUI
import SwiftUI
import UIKit

struct CrashAlertView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var confirmsCall = false
    @State private var showsMessage = false
    @State private var messageUnavailable = false
    @State private var openedCallOrMessage = false
    @AccessibilityFocusState private var titleFocused: Bool

    var body: some View {
        Group {
            if let incident = model.crashWatch.incident {
                ScrollView {
                    VStack(alignment: .leading, spacing: 20) {
                        title(incident)
                        switch incident.phase {
                        case .countdown:
                            Text("\(incident.remainingSeconds)")
                                .font(.system(.largeTitle, design: .rounded).weight(.bold)).monospacedDigit()
                                .accessibilityLabel("\(incident.remainingSeconds) seconds remaining")
                                .accessibilitySortPriority(2)
                                .accessibilityIdentifier("crashCountdown")
                            if let problem = model.crashWatch.notificationProblem {
                                Text(problem).font(.footnote).foregroundStyle(RideTheme.warning)
                                    .accessibilityIdentifier("crashNotificationProblem")
                            }
                            Text(incident.rehearsal
                                 ? "This is a rehearsal. Nothing will be sent."
                                 : "Tap I'm OK to stop the alarm. No call or text will be made automatically. If time runs out, you can ask for help here.")
                                .font(dynamicTypeSize >= .accessibility1 ? .body : .title3)
                        case .rehearsalFinished:
                            Text("Rehearsal finished. Nothing was sent.").font(.title3)
                        case .emergency:
                            emergency(incident)
                        }
                        Text("Never tried on a ride. Thresholds are estimates.")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: 600, alignment: .leading)
                    .padding(24)
                }
                .safeAreaInset(edge: .bottom) {
                    Button {
                        model.crashWatch.okay(incident.id)
                    } label: {
                        Text(incident.phase == .rehearsalFinished ? "Done" : "I'm OK")
                            .font(.title.bold()).frame(maxWidth: .infinity, minHeight: 76)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(RideTheme.cobalt)
                    .padding()
                    .background(.regularMaterial)
                    .accessibilityIdentifier("crashOkayButton")
                    .accessibilitySortPriority(1)
                }
                .onAppear { titleFocused = true }
                .onChange(of: incident.remainingSeconds) { previous, seconds in
                    if CrashWatch.crossedMilestone(from: previous, to: seconds), UIAccessibility.isVoiceOverRunning {
                        UIAccessibility.post(notification: .announcement, argument: "\(seconds) seconds remaining")
                    }
                }
            }
        }
        .interactiveDismissDisabled()
        .alert("Clear the help request?", isPresented: Binding(
            get: { model.crashWatch.confirmingAllClear != nil },
            set: { if !$0 { model.crashWatch.confirmingAllClear = nil } }
        ), presenting: model.crashWatch.confirmingAllClear) { id in
            Button("I'm OK, tell my group") { model.crashWatch.okay(id, confirmed: true) }
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("This asks your group to clear the request. The all-clear may not be delivered.")
        }
        .alert("Call emergency services?", isPresented: $confirmsCall) {
            Button("Call \(model.crashEmergency.details.emergencyNumber)") {
                openedCallOrMessage = true
                if let url = URL(string: "tel:\(model.crashEmergency.details.emergencyNumber)") { openURL(url) }
            }
            .accessibilityIdentifier("crashConfirmCallButton")
            Button("Cancel", role: .cancel) {}.accessibilityIdentifier("crashCancelCallButton")
        } message: {
            Text("The call is made only if you choose Call.")
        }
        .alert("Messages unavailable", isPresented: $messageUnavailable) {
            Button("OK", role: .cancel) {}.accessibilityIdentifier("crashMessageUnavailableOkay")
        } message: {
            Text("This phone is not currently set up to compose a text message.")
        }
        .sheet(isPresented: $showsMessage) {
            CrashMessageComposer(recipient: model.crashEmergency.details.contactNumber,
                                 draft: CrashMessageComposer.draft(fix: model.provider?.lastFix, now: model.clock.now)) { result in
                if result != .cancelled { openedCallOrMessage = true }
            }
        }
    }

    @ViewBuilder
    private func title(_ incident: CrashIncident) -> some View {
        let text = incident.rehearsal ? "Rehearsal" : "Possible crash"
        Group {
            if dynamicTypeSize >= .accessibility1 {
                VStack(alignment: .leading, spacing: 8) {
                    Image(systemName: "exclamationmark.triangle.fill").font(.title)
                    Text(text).font(.title.bold())
                }
            } else {
                Label(text, systemImage: "exclamationmark.triangle.fill").font(.largeTitle.bold())
            }
        }
        .foregroundStyle(RideTheme.warning)
        .accessibilityElement(children: .combine)
        .accessibilityFocused($titleFocused)
        .accessibilitySortPriority(3)
        .accessibilityIdentifier("crashAlertTitle")
    }

    @ViewBuilder
    private func emergency(_ incident: CrashIncident) -> some View {
        Text(openedCallOrMessage ? "The app cannot confirm the outcome of a call or message." : "No call or text has been made.")
            .font(.headline)
        if incident.helpRequested {
            if !model.group.isActive {
                Text("The group is no longer active. Delivery of the help request is not guaranteed.").font(.title3)
            } else if model.group.noteIsWaiting {
                Text("Help request waiting for signal. Delivery is not guaranteed; this is not emergency services.").font(.title3)
            } else {
                Text("Help request sent. A friend may not have seen it; delivery is not guaranteed.").font(.title3)
            }
        } else if model.group.isActive {
            Button("Ask my group for help") { model.crashWatch.requestHelp(incident.id) }
                .buttonStyle(.borderedProminent).tint(.red).controlSize(.large)
                .accessibilityIdentifier("crashGroupHelpButton")
        }
        Button("Call \(model.crashEmergency.details.emergencyNumber)") { confirmsCall = true }
            .buttonStyle(.bordered).controlSize(.large)
            .accessibilityIdentifier("crashCallButton")
        Button("Message saved contact") {
            if MFMessageComposeViewController.canSendText() { showsMessage = true }
            else { messageUnavailable = true }
        }
        .buttonStyle(.bordered).controlSize(.large)
        .disabled(model.crashEmergency.details.contactNumber.isEmpty)
        .accessibilityIdentifier("crashMessageButton")
        Text("The draft includes your location if available. Check it before sending.").font(.footnote)
        if !model.crashEmergency.details.medicalLine.isEmpty {
            Text("Medical: \(model.crashEmergency.details.medicalLine)").privacySensitive()
        }
        Text("Group help is not emergency services, and delivery is not guaranteed. Nothing is sent, and no call is made, unless you choose it. I'm OK after a group request asks that group to clear it; the all-clear may not be delivered.")
            .font(.footnote).foregroundStyle(.secondary)
    }
}
