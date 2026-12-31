import MessageUI
import SwiftUI

struct CrashAlertView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var confirmsCall = false
    @State private var showsMessage = false
    @State private var messageUnavailable = false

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
                                .accessibilityIdentifier("crashCountdown")
                            if let problem = model.crashWatch.notificationProblem {
                                Text(problem).font(.footnote).foregroundStyle(.orange)
                                    .accessibilityIdentifier("crashNotificationProblem")
                            }
                            Text(incident.rehearsal
                                 ? "This is a rehearsal. Nothing will be sent."
                                 : "Tap I'm OK to stop the alarm. If time runs out, you can ask for help here. Nothing is sent by itself.")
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
                }
            }
        }
        .interactiveDismissDisabled()
        .alert("Call emergency services?", isPresented: $confirmsCall) {
            Button("Call \(model.crashEmergency.details.emergencyNumber)") {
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
            CrashMessageComposer(recipient: model.crashEmergency.details.contactNumber)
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
        .foregroundStyle(.orange)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("crashAlertTitle")
    }

    @ViewBuilder
    private func emergency(_ incident: CrashIncident) -> some View {
        if incident.helpRequested {
            Text("Your group was asked for help. Without signal it goes out later.").font(.title3)
        } else if model.group.isActive {
            Button("Ask my group for help") { model.crashWatch.requestHelp(incident.id) }
                .buttonStyle(.borderedProminent).tint(.red).controlSize(.large)
                .accessibilityIdentifier("crashGroupHelpButton")
        }
        Button("Call \(model.crashEmergency.details.emergencyNumber)") { confirmsCall = true }
            .buttonStyle(.bordered).controlSize(.large)
            .accessibilityIdentifier("crashCallButton")
        Button("Message saved contact") {
            if MFMessageComposeViewController.canSendText() { showsMessage = true } else { messageUnavailable = true }
        }
        .buttonStyle(.bordered).controlSize(.large)
        .disabled(model.crashEmergency.details.contactNumber.isEmpty)
        .accessibilityIdentifier("crashMessageButton")
        if !model.crashEmergency.details.medicalLine.isEmpty {
            Text("Medical: \(model.crashEmergency.details.medicalLine)").privacySensitive()
        }
        Text("Group help is not emergency services, and delivery is not guaranteed. Nothing is sent, and no call is made, unless you choose it. I'm OK after a group request sends an all-clear to that group.")
            .font(.footnote).foregroundStyle(.secondary)
    }
}
