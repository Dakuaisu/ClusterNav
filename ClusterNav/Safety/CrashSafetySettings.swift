import SwiftUI
import UniformTypeIdentifiers

struct CrashSafetySettings: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.openURL) private var openURL
    @State private var showDisclosure = false
    @State private var confirmClear = false
    @State private var details = CrashEmergencyDetails()
    @State private var loaded = false

    var body: some View {
        Group {
            Section {
                Toggle("Crash detection", isOn: Binding(get: { model.crashWatch.enabled }, set: { on in
                    if on { showDisclosure = true } else { model.crashWatch.setEnabled(false) }
                }))
                .accessibilityIdentifier("crashDetectionToggle")
                Button("Rehearse the alert") { _ = model.crashWatch.rehearse() }
                    .disabled(!model.crashWatch.canRehearse || model.isRiding || model.freeRide != nil)
                    .accessibilityIdentifier("crashRehearsalButton")
            } header: {
                Text("Crash detection")
            } footer: {
                Text("Never tried on a ride. Thresholds are estimates. It can miss a crash or raise a false alarm. It sounds an alarm and offers ways to get help; it sends nothing by itself. Focus can silence notifications; motion may stop while the phone is locked. Rehearse while not riding.")
            }

            if model.crashWatch.enabled {
                Section("Permissions and monitoring") {
                    Text(motionStatus).font(.footnote).foregroundStyle(.secondary)
                        .accessibilityIdentifier("crashMotionStatus")
                    if model.crashWatch.notificationsAllowed == false {
                        Text("Notifications are unavailable. A locked-screen alert may not appear. Check notification settings on this phone.")
                            .font(.footnote).foregroundStyle(RideTheme.warning)
                            .accessibilityIdentifier("crashNotificationsUnavailable")
                        Button("Open notification settings") {
                            if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                        }
                    } else if model.crashWatch.notificationsAllowed == nil {
                        Text("Notification permission has not been confirmed. A locked-screen alert may not appear.")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                }
            }

            Section {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Emergency number").font(.caption).foregroundStyle(.secondary).accessibilityHidden(true)
                    TextField("Emergency number", text: $details.emergencyNumber).keyboardType(.phonePad)
                        .accessibilityIdentifier("crashEmergencyNumber")
                }
                TextField("Contact phone number (optional)", text: $details.contactNumber)
                    .keyboardType(.phonePad).accessibilityIdentifier("crashContactNumber")
                TextField("Medical line (optional)", text: $details.medicalLine, axis: .vertical)
                    .lineLimit(2...4).accessibilityIdentifier("crashMedicalLine")
                Toggle("Show medical line on Lock Screen during an alert", isOn: $details.showMedicalOnLockScreen)
                    .accessibilityIdentifier("crashMedicalLockToggle")
                Button("Save emergency details") {
                    if model.saveCrashEmergencyDetails(details) { details = model.crashEmergency.details }
                }
                .accessibilityIdentifier("crashSaveDetailsButton")
                Button("Clear emergency details", role: .destructive) { confirmClear = true }
                    .accessibilityIdentifier("crashClearDetailsButton")
                if let problem = model.crashEmergency.problem { Text(problem).font(.footnote).foregroundStyle(RideTheme.warning) }
            } header: {
                Text("Emergency details")
            } footer: {
                Text("Stored on this phone and excluded from backups when the phone allows it. A call or message is made only when you choose it. The medical line can be visible on the Lock Screen when enabled.")
            }

            Section {
                Toggle("Record motion around candidate impacts", isOn: Binding(get: { model.crashWatch.trace.enabled },
                                                                                set: { model.crashWatch.trace.setEnabled($0) }))
                    .accessibilityIdentifier("crashTraceToggle")
                ShareLink(item: CrashTraceFile { [model] in model.crashWatch.trace.export() ?? "" },
                          preview: SharePreview("Motion trace")) {
                    Label("Share motion trace", systemImage: "square.and.arrow.up")
                }
                .disabled(!model.crashWatch.trace.hasTrace)
                .accessibilityIdentifier("crashTraceShare")
                if !model.crashWatch.trace.hasTrace {
                    Text("No trace available.").font(.footnote).foregroundStyle(.secondary)
                }
            } header: {
                Text("Motion diagnostics")
            } footer: {
                Text("Off until enabled. A short trace around the latest candidate impact, or the most recent samples if there was none, stays in memory until the app closes or you turn this off. It includes the longest sampling gap, motion and relative altitude, not coordinates; share it only if you choose.")
            }
        }
        .task {
            guard !loaded else { return }
            details = model.crashEmergency.details
            loaded = true
        }
        .onChange(of: scenePhase, initial: true) { _, phase in
            if phase == .active { model.crashWatch.refreshNotificationStatus() }
        }
        .alert("Turn on crash detection?", isPresented: $showDisclosure) {
            Button("Turn on") { model.crashWatch.setEnabled(true) }.accessibilityIdentifier("crashEnableConfirm")
            Button("Cancel", role: .cancel) {}.accessibilityIdentifier("crashEnableCancel")
        } message: {
            Text("Never tried on a ride. Thresholds are estimates. It can miss a crash or raise a false alarm. Apple's Crash Detection is designed for passenger cars. It sounds an alarm and offers to ask your group, call or message; nothing is sent or called by itself. Focus can silence notifications, and locked-phone motion delivery is unverified.")
        }
        .alert("Clear emergency details?", isPresented: $confirmClear) {
            Button("Clear", role: .destructive) {
                if model.clearCrashEmergencyDetails() { details = model.crashEmergency.details }
            }
            .accessibilityIdentifier("crashClearConfirm")
            Button("Cancel", role: .cancel) {}.accessibilityIdentifier("crashClearCancel")
        } message: {
            Text("The saved contact and medical line will be removed from this phone.")
        }
    }

    private var motionStatus: String {
        switch model.crashWatch.motionStatus {
        case .denied: "Motion access is denied. Check this app's permission in iPhone Settings."
        case .restricted: "Motion access is restricted on this phone."
        case .unavailable: "Motion data is unavailable; crash detection is not monitoring."
        case .notDetermined: "Motion access will be requested when monitoring starts."
        case .authorized: model.crashWatch.monitoring ? "Monitoring during this ride." : "Ready for a live ride."
        case .unknown: model.crashWatch.monitoring ? "Motion monitoring requested; permission status is unavailable on this iOS version." : "Ready for a live ride; permission status is unavailable on this iOS version."
        }
    }
}

private struct CrashTraceFile: Transferable {
    let make: @MainActor @Sendable () -> String
    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: .plainText) { Data(await $0.make().utf8) }.suggestedFileName("ClusterNav-motion-trace.txt")
    }
}
