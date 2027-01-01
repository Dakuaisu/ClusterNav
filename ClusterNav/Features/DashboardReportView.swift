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
                    case .idle, .scanning, .failed:
                        if case .failed(let reason) = inspector.step { Text(reason).foregroundStyle(RideTheme.warning) }
                        Button(inspector.step == .scanning ? "Looking…" : "Look for dashboards", systemImage: "antenna.radiowaves.left.and.right") {
                            inspector.scan()
                        }
                        .disabled(inspector.step == .scanning)
                        .accessibilityIdentifier("inspectorScan")
                    case .reading:
                        HStack(spacing: 12) {
                            ProgressView()
                            Text("Reading…")
                        }
                    case .done(let report):
                        Text(report).font(.caption2.monospaced()).textSelection(.enabled)
                        Toggle("I have reviewed this report", isOn: $reviewed)
                            .accessibilityIdentifier("dashboardReportReviewed")
                        ShareLink(item: report) { Label("Share the report", systemImage: "square.and.arrow.up") }
                            .disabled(!reviewed)
                            .accessibilityIdentifier("shareDashboardReport")
                    }
                } footer: {
                    Text("Park the bike with the ignition on. This only reads Bluetooth services; it sends nothing to the bike. Parts of serial-like names are masked, but the report can still identify a device. Review it before sharing; public reports can be seen by anyone.")
                }
                if inspector.step == .scanning || inspector.step == .idle, !inspector.devices.isEmpty {
                    Section("Nearby devices - tap your bike") {
                        ForEach(inspector.devices) { device in
                            Button(device.name) { inspector.read(device) }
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
}
