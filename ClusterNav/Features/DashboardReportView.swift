import SwiftUI

/// For a bike the app doesn't know: reads what its Bluetooth offers and makes a report to share.
struct DashboardReportView: View {
    @State private var inspector = DashboardInspector()
    @State private var reviewed = false

    var body: some View {
        List {
            Group {
                Section {
                    switch inspector.step {
                    case .idle:
                        scanButton("Look for dashboards")
                    case .failed(let reason):
                        Text(reason).foregroundStyle(RideTheme.warning)
                        scanButton("Scan again")
                    case .scanning:
                        ProgressView("Looking for dashboards…")
                        Button("Stop scanning", role: .cancel) { inspector.stop() }
                    case .reading:
                        HStack(spacing: 12) {
                            ProgressView()
                            Text("Reading…")
                        }
                        Button("Cancel reading", role: .cancel) { inspector.stop() }
                    case .done(let report):
                        Text(report).font(.caption2.monospaced()).textSelection(.enabled)
                        Toggle("I have reviewed this report", isOn: $reviewed)
                            .accessibilityIdentifier("dashboardReportReviewed")
                        ShareLink(item: report) { Label("Share the report", systemImage: "square.and.arrow.up") }
                            .disabled(!reviewed)
                            .accessibilityIdentifier("shareDashboardReport")
                        scanButton("Scan again")
                    }
                } footer: {
                    Text("Park the bike with the ignition on. This only reads Bluetooth services; it sends nothing to the bike. Parts of serial-like names are masked, but the report can still identify a device. Review it before sharing; public reports can be seen by anyone.")
                }
                if inspector.step == .scanning || inspector.step == .idle, !inspector.devices.isEmpty {
                    Section("Nearby devices - tap your bike") {
                        ForEach(inspector.devices) { device in
                            Button { inspector.read(device) } label: {
                                LabeledContent(device.name, value: "\(device.rssi) dBm")
                            }
                        }
                    }
                }
            }
            .listRowBackground(RideTheme.card)
        }
        .rideListStyle()
        .navigationTitle("Unsupported dashboard")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: inspector.step) { _, step in
            if case .done = step {} else { reviewed = false }
        }
        .onDisappear { inspector.stop() }
    }

    private func scanButton(_ title: String) -> some View {
        Button(title, systemImage: "antenna.radiowaves.left.and.right") { inspector.scan() }
            .accessibilityIdentifier("inspectorScan")
    }
}
