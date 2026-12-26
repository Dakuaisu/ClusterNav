import SwiftUI

/// For a bike the app doesn't know: reads what its Bluetooth offers and makes a report to share.
struct DashboardReportView: View {
    @State private var inspector = DashboardInspector()

    var body: some View {
        List {
            Group {
                Section {
                    switch inspector.step {
                    case .idle, .scanning, .failed:
                        if case .failed(let reason) = inspector.step { Text(reason).foregroundStyle(.orange) }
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
                        ShareLink(item: report) { Label("Share the report", systemImage: "square.and.arrow.up") }
                            .accessibilityIdentifier("shareDashboardReport")
                        Text(report).font(.caption2.monospaced()).textSelection(.enabled)
                    }
                } footer: {
                    Text("Park the bike with the ignition on. This only reads the list of Bluetooth services; it sends nothing to the bike. The report has the bike's Bluetooth name without its serial number, and nothing about where you are.")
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
        .onDisappear { inspector.stop() }
    }
}
