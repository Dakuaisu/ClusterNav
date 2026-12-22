import RideCore
import SwiftUI

struct BikeView: View {
    @Environment(AppModel.self) private var model
    @State private var switchingBike = false

    private var selectedBike: DiscoveredBike? {
        model.bike.discovered.first { $0.id == model.bike.rememberedBikeID }
    }

    private var confirmedReport: BikeCapabilityReport? {
        model.setup.savedReport(for: model.bike.rememberedBikeID)
    }

    var body: some View {
        NavigationStack {
            List {
                Group {
                Section {
                    if switchingBike && model.bike.state.isReady {
                        ProgressView("Switching bikes…")
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 12)
                    } else if model.bike.state.isReady {
                        connectedCard
                    } else {
                        VStack(spacing: 12) {
                            Image(systemName: searching ? "antenna.radiowaves.left.and.right" : "motorcycle.fill")
                                .font(.system(size: 44, weight: .semibold))
                                .foregroundStyle(searching ? RideTheme.cobalt : .orange)
                                .symbolEffect(.variableColor.iterative, isActive: searching)
                                .frame(width: 104, height: 104)
                                .background((searching ? RideTheme.cobalt : .orange).opacity(0.14), in: Circle())
                            Text(LinkStatusRow.text(model.bike.state))
                                .font(.title3.weight(.semibold))
                                .multilineTextAlignment(.center)
                            primaryAction
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 12)
                    }
                } footer: {
                    Text("Close the official Bajaj app and disconnect other phones first; the dashboard talks to one phone at a time.")
                }

                if !model.bike.discovered.isEmpty || model.bike.state == .scanning {
                    Section("Nearby devices - tap your bike") {
                        ForEach(model.bike.discovered) { bike in
                            Button {
                                if model.bike.state.isReady && bike.id != model.bike.rememberedBikeID {
                                    switchingBike = true
                                }
                                model.bike.select(bike)
                            } label: {
                                HStack {
                                    Image(systemName: "motorcycle")
                                    VStack(alignment: .leading) {
                                        Text(bike.name).foregroundStyle(.primary)
                                        BikeSignalView(title: "Signal", rssi: bike.rssi)
                                    }
                                    Spacer()
                                    if bike.id == model.bike.rememberedBikeID {
                                        Image(systemName: "checkmark").foregroundStyle(.green)
                                    }
                                }
                            }
                        }
                        if model.bike.state == .scanning {
                            HStack {
                                ProgressView()
                                Text("Looking for bikes…").foregroundStyle(.secondary)
                            }
                        }
                    }
                }

                Section {
                    NavigationLink {
                        BikeSetupView()
                    } label: {
                        Label("Check this bike", systemImage: "checklist.checked")
                    }
                    .accessibilityIdentifier("bikeSetupLink")
                    if model.bike.state.isReady && !switchingBike {
                        NavigationLink {
                            BikeSetupView()
                        } label: {
                            Label("Test arrow", systemImage: "arrow.turn.up.right")
                        }
                        .disabled(model.diagnosticsLocked)
                        .accessibilityHint("Opens the parked bike check before testing an arrow.")
                        .accessibilityIdentifier("bikeTestArrow")
                    } else if !model.bike.state.isReady, let report = confirmedReport {
                        LabeledContent("Last check", value: checkStatus(report))
                            .accessibilityIdentifier("bikeCheckStatus")
                    }
                } footer: {
                    if model.bike.state.isReady, let reason = model.diagnosticsLockReason {
                        Text("Test arrow unavailable. \(reason)")
                    } else {
                        Text("A parked, step-by-step check that the dashboard shows what the app sends.")
                    }
                }

                if model.bike.rememberedBikeID != nil {
                    Section {
                        Button("Disconnect") { model.bike.disconnect() }
                        Button("Forget this bike", role: .destructive) { model.bike.forgetBike() }
                    }
                }
                }
                .listRowBackground(RideTheme.card)
            }
            .rideListStyle()
            .navigationTitle("Bike")
        }
        .sensoryFeedback(.success, trigger: model.bike.state.isReady) { wasReady, isReady in
            !wasReady && isReady
        }
        .onChange(of: model.bike.state.isReady) { _, isReady in
            if !isReady { switchingBike = false }
        }
    }

    private var searching: Bool {
        switch model.bike.state {
        case .scanning, .connecting, .discovering, .reconnecting: true
        default: false
        }
    }

    private var bikeIdentity: some View {
        Label {
            Text(selectedBike?.name ?? "Your bike")
                .font(.headline)
        } icon: {
            Image(systemName: "motorcycle")
                .foregroundStyle(.tint)
                .accessibilityHidden(true)
        }
    }

    private var connectedCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 12) {
                    bikeIdentity.fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    LinkStatusRow(state: model.bike.state).fixedSize(horizontal: true, vertical: false)
                }
                VStack(alignment: .leading, spacing: 8) {
                    bikeIdentity
                    LinkStatusRow(state: model.bike.state)
                }
            }
            Divider()
            BikeSignalView(title: "Last scan", rssi: selectedBike?.rssi)
                .accessibilityIdentifier("bikeSignal")
            LabeledContent("Last check", value: confirmedReport.map(checkStatus) ?? "No confirmed saved check")
                .accessibilityIdentifier("bikeCheckStatus")
        }
        .padding(.vertical, 8)
        .accessibilityIdentifier("connectedBikeCard")
    }

    private func checkStatus(_ report: BikeCapabilityReport) -> String {
        let info = Bundle.main.infoDictionary ?? [:]
        let appVersion = "\(info["CFBundleShortVersionString"] as? String ?? "?") (\(info["CFBundleVersion"] as? String ?? "?"))"
        return report.isCurrent(statusProfile: model.statusProfile) && report.appVersion == appVersion
            ? report.verdict : "Out of date - check again"
    }

    @ViewBuilder
    private var primaryAction: some View {
        switch model.bike.state {
        case .ready:
            EmptyView()
        case .scanning:
            Button("Stop scanning") { model.bike.stopScan() }
                .buttonStyle(.bordered)
        case .connecting, .discovering, .reconnecting:
            ProgressView()
        case .unavailable(.unauthorized):
            Button {
                if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
            } label: {
                Text("Open Settings").font(.headline).frame(maxWidth: .infinity, minHeight: 44)
            }
            .buttonStyle(.borderedProminent)
        case .unavailable(.poweredOff):
            Text("Turn Bluetooth on in Control Centre or Settings, then scan for the bike.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        default:
            if model.bike.rememberedBikeID != nil {
                Button {
                    model.bike.connectRemembered()
                } label: {
                    Text("Connect").font(.headline).frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.borderedProminent)
                Button("Scan for another bike") { model.bike.scan() }
                    .accessibilityIdentifier("scanButton")
            } else {
                Button {
                    model.bike.scan()
                } label: {
                    Text("Scan for bike").font(.headline).frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("scanButton")
            }
        }
    }
}

private struct BikeSignalView: View {
    let title: String
    let rssi: Int?
    @ScaledMetric(relativeTo: .caption) private var barWidth = 3.0

    private var measuredRSSI: Int? {
        guard let rssi, (-127 ... -1).contains(rssi) else { return nil }
        return rssi
    }

    private func bars(for rssi: Int) -> Int {
        if rssi >= -70 { return 4 }
        if rssi >= -80 { return 3 }
        if rssi >= -90 { return 2 }
        return 1
    }

    var body: some View {
        Group {
            if let rssi = measuredRSSI {
                let count = bars(for: rssi)
                HStack(spacing: 6) {
                    HStack(alignment: .bottom, spacing: barWidth / 2) {
                        ForEach(1...4, id: \.self) { bar in
                            Capsule()
                                .fill(bar <= count ? Color.accentColor : Color.secondary.opacity(0.25))
                                .frame(width: barWidth, height: barWidth * CGFloat(bar + 1))
                        }
                    }
                    .accessibilityHidden(true)
                    Text("\(title): \(rssi) dBm").monospacedDigit()
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(title == "Signal" ? "Signal" : "Last scan signal")
                .accessibilityValue("\(count) of 4 bars, \(rssi) dBm")
            } else {
                Text("\(title): unavailable")
                    .accessibilityLabel(title == "Signal" ? "Signal" : "Last scan signal")
                    .accessibilityValue("Unavailable")
            }
        }
        .font(.caption)
        .foregroundStyle(.secondary)
    }
}
