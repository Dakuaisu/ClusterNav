import RideCore
import SwiftUI

struct BluetoothConsoleView: View {
    @Environment(AppModel.self) private var model
    @State private var presetProfile: GeneralStatusProfile = .legacy55
    @State private var pendingPreset: BluetoothConsole.Preset?
    @State private var confirmingClearLog = false

    private static let legacyPresets = BluetoothConsole.presets(statusProfile: .legacy55)
    private static let v2Presets = BluetoothConsole.presets(statusProfile: .v2_89)

    var body: some View {
        @Bindable var console = model.console
        List {
            Group {
                Section {
                    Label("Parked bike only. Ignition on, engine off.", systemImage: "exclamationmark.triangle.fill")
                        .foregroundStyle(RideTheme.warning)
                    LinkStatusRow(state: model.bike.state)
                    LockBanner()
                }

                Section {
                    Picker("Channel", selection: $console.target) {
                        ForEach(console.targets) { target in
                            Text(target.name).tag(target.id)
                        }
                    }
                    .accessibilityIdentifier("consoleTarget")
                    TextField("Hex bytes, e.g. 11 47 00 …", text: $console.hexText, axis: .vertical)
                        .font(.body.monospaced())
                        .textInputAutocapitalization(.characters)
                        .autocorrectionDisabled()
                        .lineLimit(2...6)
                        .accessibilityIdentifier("consoleHex")
                    if let bytes = console.parsed {
                        Text("\(bytes.count) bytes").font(.caption).foregroundStyle(.secondary)
                    } else if !console.hexText.isEmpty {
                        Text("Not valid hex").font(.caption).foregroundStyle(.red)
                    }
                    if console.isNavigationTarget {
                        Toggle("Fix checksum (byte 47)", isOn: $console.fixChecksum)
                        if let preview = console.framePreview {
                            Text("\(ClusterIcon.name(preview.icon)) · \(preview.stepText) / \(preview.totalText) · ETA \(preview.etaHour):\(String(format: "%02d", preview.etaMinute))\(preview.isPM ? " PM" : " AM") · exit \(preview.roundaboutExit) · type \(preview.frameType) · GPS \((console.parsed?[12] ?? 0) >> 2 & 0x03)")
                                .font(.caption.monospaced())
                                .foregroundStyle(.secondary)
                            if !preview.checksumValid {
                                Label("The checksum is wrong, so this can't be sent. Turn on Fix checksum.", systemImage: "exclamationmark.triangle")
                                    .font(.caption)
                                    .foregroundStyle(.red)
                            }
                        }
                    } else {
                        Toggle("Wait for acknowledgement", isOn: $console.withResponse)
                    }
                    Button {
                        console.send()
                    } label: {
                        Label("Send", systemImage: "paperplane.fill").prominentLabel().frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(console.parsed == nil || model.diagnosticsLocked || !model.bike.state.isReady)
                    .accessibilityIdentifier("consoleSend")
                    Button("Clear dashboard", role: .destructive) { console.clearDashboard() }
                        .disabled(model.diagnosticsLocked)
                } header: {
                    Text("Send")
                } footer: {
                    Text("Navigation frames are requested for 5 s, then a clear is requested; only you can confirm what the dashboard showed. Other channels get one write. The firmware-update service is always blocked.")
                }

                Section {
                    Picker("Status packet type", selection: $presetProfile) {
                        Text("Legacy").tag(GeneralStatusProfile.legacy55)
                        Text("V2").tag(GeneralStatusProfile.v2_89)
                    }
                    .pickerStyle(.segmented)
                    ForEach(presetProfile == .legacy55 ? Self.legacyPresets : Self.v2Presets) { preset in
                        Button(preset.name) {
                            pendingPreset = BluetoothConsole.presets(statusProfile: presetProfile).first { $0.id == preset.id }
                        }
                    }
                } header: {
                    Text("Experiments")
                } footer: {
                    Text("Confirm before an experiment is sent. Call experiments pause the app's own status packets until you send Call ended or leave the console.")
                }
                .disabled(model.diagnosticsLocked)

                Section {
                    Toggle("Watch buttons (control channel)", isOn: Binding(get: { console.polling },
                                                                           set: { console.setPolling($0) }))
                        .accessibilityIdentifier("consolePoll")
                    if !console.controlBytes.isEmpty {
                        ControlBytesGrid(bytes: console.controlBytes, changed: console.changedControlBytes)
                    }
                } footer: {
                    Text("Reads the dashboard's button channel every 0.7 s and highlights bytes that change. Press Mode briefly, then hold it, and watch.")
                }
                .disabled(model.diagnosticsLocked)

                Section {
                    Button("Explore services") { console.explore() }
                    ForEach(model.bike.gattServices) { service in
                        VStack(alignment: .leading, spacing: 4) {
                            Text(service.id).font(.caption.monospaced().weight(.semibold))
                            ForEach(service.characteristics) { characteristic in
                                let isBlocked = BikeConnection.isBlocked(characteristic.id, service: service.id)
                                Text("  \(characteristic.id) \(Self.describe(characteristic.properties))\(isBlocked ? " · BLOCKED" : "")")
                                    .font(.caption2.monospaced())
                                    .foregroundStyle(isBlocked ? .red : .secondary)
                            }
                        }
                    }
                } header: {
                    Text("Services")
                }
                .disabled(model.diagnosticsLocked)

                Section {
                    ShareLink(item: DiagnosticFile { [console] in console.exportText }, preview: SharePreview("Bluetooth log")) {
                        Label("Share log", systemImage: "square.and.arrow.up")
                    }
                    Button("Clear log", role: .destructive) { confirmingClearLog = true }
                    ForEach(console.entries) { entry in
                        VStack(alignment: .leading, spacing: 2) {
                            Text("\(entry.time.formatted(date: .omitted, time: .standard)) · \(BluetoothConsole.short(entry.channel))")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                            Text(entry.text)
                                .font(.caption.monospaced())
                                .foregroundStyle(Self.color(entry.kind))
                        }
                    }
                } header: {
                    Text("Log")
                }
            }
            .listRowBackground(RideTheme.card)
        }
        .rideListStyle()
        .navigationTitle("Bluetooth console")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: model.bike.state.isReady, initial: true) { model.console.appeared() }
        .onDisappear { model.console.stop() }
        .alert("Clear Bluetooth log?", isPresented: $confirmingClearLog) {
            Button("Clear log", role: .destructive) { console.clearLog() }
            Button("Cancel", role: .cancel) {}
        }
        .alert("Write to an unknown channel?", isPresented: $console.confirmingUnknown) {
            Button("Send anyway", role: .destructive) { console.send(confirmed: true) }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This channel's purpose isn't known. Writing unknown data could change dashboard settings.")
        }
        .alert("Send this experiment?", isPresented: Binding(get: { pendingPreset != nil }, set: { if !$0 { pendingPreset = nil } }),
               presenting: pendingPreset) { preset in
            Button("Send") { console.run(preset); pendingPreset = nil }
            Button("Cancel", role: .cancel) { pendingPreset = nil }
        } message: { preset in
            Text("\(preset.name) sends test bytes to \(preset.target). It may change what the dashboard shows. Use only while parked.")
        }
    }

    static func describe(_ p: CharacteristicProperties) -> String {
        [p.contains(.read) ? "read" : nil, p.contains(.write) ? "write" : nil,
         p.contains(.writeWithoutResponse) ? "write-no-ack" : nil, p.contains(.notify) ? "notify" : nil]
            .compactMap { $0 }.joined(separator: "/")
    }

    static func color(_ kind: BluetoothConsole.Entry.Kind) -> Color {
        switch kind {
        case .sent: .blue
        case .received: RideTheme.good
        case .info: .secondary
        case .error: .red
        }
    }
}

private struct ControlBytesGrid: View {
    let bytes: [UInt8]
    let changed: Set<Int>

    var body: some View {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 4), count: 6), spacing: 4) {
            ForEach(Array(bytes.enumerated()), id: \.offset) { index, byte in
                VStack(spacing: 0) {
                    Text("\(index)").font(.caption2).foregroundStyle(.secondary)
                    Text(HexBytes.format([byte])).font(.body.monospaced().weight(changed.contains(index) ? .bold : .regular))
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 4)
                .background(changed.contains(index) ? Color.yellow.opacity(0.4) : Color.secondary.opacity(0.1),
                            in: RoundedRectangle(cornerRadius: 6))
            }
        }
    }
}

/// Explains why bench tools are locked and offers to close the route or end the ride.
struct LockBanner: View {
    @Environment(AppModel.self) private var model
    @State private var confirmingEnd = false

    var body: some View {
        if let reason = model.diagnosticsLockReason {
            VStack(alignment: .leading, spacing: 8) {
                Label("Locked: \(reason)", systemImage: "lock.fill").foregroundStyle(.red)
                Button(isRide ? "End ride" : "Close route", role: .destructive) {
                    if isRide { confirmingEnd = true } else { model.endRideForDiagnostics() }
                }
                .buttonStyle(.borderless)
                .accessibilityIdentifier("unlockDiagnosticsButton")
            }
            .modifier(EndRideQuestion(isPresented: $confirmingEnd))
        }
    }

    private var isRide: Bool {
        switch model.stage {
        case .navigating, .atStop, .freeRide: true
        default: false
        }
    }
}
