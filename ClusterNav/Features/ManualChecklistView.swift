import RideCore
import SwiftUI

struct ManualChecklistView: View {
    @Environment(AppModel.self) private var model
    @State private var confirmingReset = false

    private var sections: [ManualChecklist.Section] {
        ManualChecklist.sections(statusProfile: model.statusProfile ?? .legacy55)
    }

    var body: some View {
        let sections = sections
        List {
            Group {
                Section {
                    Label("Dashboard checks: parked bike, ignition on, engine off.", systemImage: "exclamationmark.triangle.fill")
                        .foregroundStyle(RideTheme.warning)
                    LinkStatusRow(state: model.bike.state)
                    LockBanner()
                    if let last = model.console.entries.first {
                        Text("Last: \(last.text)")
                            .font(.caption.monospaced())
                            .foregroundStyle(last.kind == .error ? .red : .secondary)
                            .accessibilityIdentifier("checklistLast")
                    }
                } footer: {
                    Text("\(model.checklist.tested(in: sections)) of \(sections.flatMap(\.checks).count) tried. For packet checks, use the send buttons and watch the dashboard; otherwise follow each check's instructions.")
                }

                ForEach(sections) { section in
                    Section {
                        ForEach(section.checks) { check in
                            CheckRow(check: check)
                        }
                    } header: {
                        Text(section.title)
                    } footer: {
                        Text(section.footer)
                    }
                }

                Section {
                    ShareLink(item: report(sections)) {
                        Label("Share results", systemImage: "square.and.arrow.up")
                    }
                    .accessibilityIdentifier("checklistShare")
                    Button("Reset all results", role: .destructive) { confirmingReset = true }
                        .accessibilityIdentifier("checklistReset")
                }
            }
            .listRowBackground(RideTheme.card)
        }
        .rideListStyle()
        .navigationTitle("Manual checklist")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: model.bike.state.isReady, initial: true) { model.console.appeared() }
        .onDisappear { model.console.stop() }
        .alert("Clear every result?", isPresented: $confirmingReset) {
            Button("Reset", role: .destructive) { model.checklist.reset() }
                .accessibilityIdentifier("checklistConfirmReset")
            Button("Cancel", role: .cancel) {}
                .accessibilityIdentifier("checklistCancelReset")
        }
    }

    private func report(_ sections: [ManualChecklist.Section]) -> String {
        let info = Bundle.main.infoDictionary ?? [:]
        let version = "\(info["CFBundleShortVersionString"] as? String ?? "?") (\(info["CFBundleVersion"] as? String ?? "?"))"
        return model.checklist.report(sections, appVersion: version, statusProfile: model.statusProfile,
                                      consoleLog: model.console.exportText)
    }
}

private struct CheckRow: View {
    @Environment(AppModel.self) private var model
    let check: ManualChecklist.Check

    var body: some View {
        let result = model.checklist.result(check.id)
        VStack(alignment: .leading, spacing: 8) {
            Text(check.title).font(.headline)
            Text(check.expected).font(.subheadline).foregroundStyle(.secondary)
            if let howTo = check.howTo {
                Label(howTo, systemImage: "hand.point.right").font(.subheadline)
            }
            if !check.steps.isEmpty {
                FlowButtons(checkID: check.id, steps: check.steps) { model.console.run($0) }
            }
            Picker("Result", selection: Binding(get: { result.outcome },
                                                set: { model.checklist.set(check.id, outcome: $0) })) {
                ForEach(ManualChecklist.Outcome.allCases, id: \.self) { Text($0.label).tag($0) }
            }
            .pickerStyle(.segmented)
            .accessibilityIdentifier("outcome.\(check.id)")
            TextField(check.steps.isEmpty ? "What did you observe?" : "What did the dashboard show?",
                      text: Binding(get: { result.note }, set: { model.checklist.set(check.id, note: $0) }),
                      axis: .vertical)
                .font(.subheadline)
                .accessibilityIdentifier("note.\(check.id)")
        }
        .padding(.vertical, 4)
    }
}

private struct FlowButtons: View {
    @Environment(AppModel.self) private var model
    @State private var pending: BluetoothConsole.Preset?
    let checkID: String
    let steps: [BluetoothConsole.Preset]
    let action: (BluetoothConsole.Preset) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            ForEach(steps) { step in
                Button(step.name) { pending = step }
                    .buttonStyle(.bordered)
                    .font(.subheadline)
                    .disabled(model.diagnosticsLocked)
                    .accessibilityIdentifier("checklistSend.\(checkID).\(step.id)")
            }
        }
        .alert("Send this experiment?", isPresented: Binding(get: { pending != nil }, set: { if !$0 { pending = nil } }),
               presenting: pending) { preset in
            Button("Send") { action(preset); pending = nil }
            Button("Cancel", role: .cancel) { pending = nil }
        } message: { preset in
            Text("\(preset.name) sends test bytes to \(preset.target). It may change what the dashboard shows. Use only while parked.")
        }
    }
}
