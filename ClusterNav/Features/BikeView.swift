import CoreBluetooth
import RideCore
import SwiftUI

struct BikeView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var scanned = false
    @State private var lastStatusChoice: (bike: UUID, profile: GeneralStatusProfile)?

    private var lastStatusProfile: GeneralStatusProfile? {
        guard let lastStatusChoice, lastStatusChoice.bike == model.bike.rememberedBikeID else { return nil }
        return lastStatusChoice.profile
    }

    private var selectedBike: DiscoveredBike? {
        model.bike.discovered.first { $0.id == model.bike.rememberedBikeID }
    }

    private var confirmedReport: BikeCapabilityReport? {
        model.setup.savedReport(for: model.bike.rememberedBikeID)
    }

    static func experimentalNote(for profile: ClusterProfile) -> String {
        profile.id == .openHUD
            ? "Open HUD is this project's own open protocol for a display you build yourself. Its reference firmware has been compiled, and nobody has run it on a board yet. Use Check this bike while parked before you rely on it. The phone's screen and voice work either way."
            : "Its messages follow what others have published, and nobody has confirmed them with this app on a bike. Use Check this bike while parked before you rely on it. The phone's screen and voice work either way."
    }

    static func connectionStatus(_ state: BikeLinkState, authorization: CBManagerAuthorization) -> String {
        switch state {
        case .unavailable(.unauthorized) where authorization == .restricted:
            "Bluetooth access is restricted on this phone. Check the device restrictions."
        case .failed(.connectTimeout):
            "Connection timed out. Turn the ignition on, stay close and try again."
        case .failed(.refused(let reason)):
            "The dashboard refused the connection: \(reason)"
        default:
            LinkStatusRow.text(state)
        }
    }

    var body: some View {
        NavigationStack {
            List {
                Group {
                Section {
                    if model.bike.isSwitching {
                        ProgressView("Switching bikes…")
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 12)
                    } else if model.bike.state.isReady {
                        connectedCard
                    } else if isPairing {
                        PodCodeEntry()
                    } else if model.bike.state == .needsModel {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Which TVS is this?").font(.headline)
                            Text("They use different messages. Nothing is sent until you choose. If yours isn't here, it isn't supported.")
                                .font(.footnote).foregroundStyle(.secondary)
                        }
                        .padding(.vertical, 8)
                        ForEach(TVSModel.allCases, id: \.self) { tvs in
                            Button(tvs.name) { model.bike.chooseTVSModel(tvs) }
                                .accessibilityIdentifier("tvsModel-\(tvs.rawValue)")
                        }
                    } else {
                        VStack(spacing: 12) {
                            Image(systemName: searching ? "antenna.radiowaves.left.and.right" : BikeSymbol.filled)
                                .font(.system(size: 44, weight: .semibold))
                                .foregroundStyle(searching ? RideTheme.cobalt : RideTheme.warning)
                                .symbolEffect(.variableColor.iterative, isActive: searching)
                                .frame(width: 104, height: 104)
                                .background((searching ? RideTheme.cobalt : RideTheme.warning).opacity(0.14), in: Circle())
                            Text(Self.connectionStatus(model.bike.state, authorization: CBManager.authorization))
                                .font(.title3.weight(.semibold))
                                .multilineTextAlignment(.center)
                            primaryAction
                            Text("Phone directions work without a connected bike.")
                                .font(.footnote).foregroundStyle(.secondary)
                            if scanned, model.bike.state == .idle, model.bike.discovered.isEmpty {
                                Text("No bikes found. Turn the ignition on, stay close and scan again.")
                                    .font(.footnote).foregroundStyle(.secondary)
                            }
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 12)
                    }
                } footer: {
                    Text("Close the bike maker's own app and disconnect other phones first; the dashboard talks to one phone at a time.")
                }

                if !model.bike.discovered.isEmpty || model.bike.state == .scanning {
                    Section("Nearby devices - tap your bike") {
                        ForEach(model.bike.discovered) { bike in
                            Button {
                                model.bike.select(bike)
                            } label: {
                                HStack {
                                    Image(systemName: BikeSymbol.outline)
                                    VStack(alignment: .leading) {
                                        Text(bike.name).foregroundStyle(.primary)
                                        if let kind = bike.kind {
                                            Text("Possible \(kind.name) dashboard — confirm after connecting\(kind.isExperimental ? " · experimental" : "")")
                                                .font(.caption).foregroundStyle(.secondary)
                                            if kind.isExperimental {
                                                Text("Experimental; not confirmed with this app on a bike.")
                                                    .font(.caption).foregroundStyle(RideTheme.warning)
                                            }
                                        }
                                        BikeSignalView(title: "Last scan", rssi: bike.rssi)
                                    }
                                    Spacer()
                                    if bike.id == model.bike.rememberedBikeID {
                                        Image(systemName: "checkmark").foregroundStyle(RideTheme.good)
                                    }
                                }
                            }
                            .accessibilityValue(bike.id == model.bike.rememberedBikeID ? "Remembered bike" : "")
                        }
                        if model.bike.state == .scanning {
                            HStack {
                                ProgressView()
                                Text("Looking for bikes…").foregroundStyle(.secondary)
                            }
                        }
                    }
                }

                if model.bike.rememberedBikeID != nil, model.bike.profile.isExperimental {
                    Section {
                        Label("\(model.bike.profile.name) support is experimental", systemImage: "flask")
                            .accessibilityIdentifier("experimentalDashboard")
                        if model.bike.profile.id == .tvsNtorq, let tvs = model.bike.tvsModel {
                            Picker("Model", selection: Binding(get: { tvs }, set: { model.bike.chooseTVSModel($0) })) {
                                ForEach(TVSModel.allCases, id: \.self) { Text($0.name).tag($0) }
                            }
                            .accessibilityIdentifier("tvsModelPicker")
                        }
                        if model.bike.profile.id == .heroXpulse {
                            Text("This dashboard keeps its last arrow if the phone or Bluetooth stops. Don't follow an arrow that isn't counting down.")
                                .foregroundStyle(RideTheme.warning)
                        }
                        if model.bike.profile.id == .openHUD {
                            Text("The display takes the place of the bike here: the app talks to one device at a time. To go back to the bike's own dashboard, tap Disconnect, scan, and pick the bike.")
                                .accessibilityIdentifier("openHUDNote")
                        }
                        if model.bike.profile.reportsButtons {
                            NavigationLink {
                                HandlebarButtonsView()
                            } label: {
                                Label("Handlebar buttons", systemImage: "dpad")
                            }
                            .accessibilityIdentifier("bikeHandlebarButtonsLink")
                        }
                        if model.bike.profile.answersOnPhone {
                            Button("Enter the dashboard's code again") { model.bike.pairAgain() }
                                .accessibilityIdentifier("pairAgainButton")
                        }
                    } footer: {
                        Text(Self.experimentalNote(for: model.bike.profile))
                    }
                }

                if let bike = model.bike.rememberedBikeID, model.bike.profile.id == .bajajOTC,
                   !model.bike.hasColourScreen || model.statusProfile != nil || lastStatusProfile != nil {
                    Section {
                        Toggle("Phone battery and network on the dashboard", isOn: Binding(get: { model.statusProfile != nil },
                                                                               set: { enabled in
                                                                                   if enabled {
                                                                                       model.setStatusProfile(lastStatusProfile ?? .legacy55)
                                                                                   } else {
                                                                                       lastStatusChoice = model.statusProfile.map { (bike, $0) }
                                                                                       model.setStatusProfile(nil)
                                                                                   }
                                                                               }))
                            .accessibilityIdentifier("phoneStatusToggle")
                    } footer: {
                        Text("Turn it off if the dashboard shows it wrongly or keeps disconnecting. iOS doesn't tell apps how strong the signal is, so the bars show the kind of network: four for 4G and 5G, two for 3G, one for 2G and none without internet.")
                    }
                }

                Section {
                    NavigationLink {
                        GarageView().parkedTask("Pull over to open the garage") { model.selectedTab = .ride }
                    } label: {
                        Label("Garage", systemImage: "wrench.and.screwdriver")
                    }
                    .accessibilityIdentifier("garageLink")
                    NavigationLink {
                        VaultView().parkedTask("Pull over to open your documents") { model.selectedTab = .ride }
                    } label: {
                        Label("Documents", systemImage: "doc.text")
                    }
                    .accessibilityIdentifier("documentsLink")
                }

                ParkedBikeSection()

                Section {
                    NavigationLink {
                        BikeSetupView()
                    } label: {
                        Label("Check this bike", systemImage: "checklist.checked")
                    }
                    .accessibilityIdentifier("bikeSetupLink")
                    if !model.bike.state.isReady, let report = confirmedReport {
                        LabeledContent("Last check", value: checkStatus(report))
                            .accessibilityIdentifier("bikeCheckStatus")
                    }
                } footer: {
                    if model.bike.state.isReady, let reason = model.diagnosticsLockReason {
                        Text("Can't test the dashboard now. \(reason)")
                    } else {
                        Text("A parked, step-by-step check with test arrows, to see that the dashboard shows what the app sends.")
                    }
                }

                Section {
                    NavigationLink {
                        DashboardReportView()
                    } label: {
                        Label("My dashboard isn't supported", systemImage: "questionmark.circle")
                    }
                    .accessibilityIdentifier("dashboardReportLink")
                    .disabled(model.diagnosticsLocked)
                }

                if model.bike.rememberedBikeID != nil {
                    Section {
                        Button("Disconnect") { model.bike.disconnect() }
                        ForgetBikeButton(title: "Forget this bike")
                    }
                }
                }
                .listRowBackground(RideTheme.card)
            }
            .rideListStyle()
            .animation(reduceMotion ? nil : .snappy, value: model.bike.state)
            .navigationTitle("Bike")
        }
        .sensoryFeedback(.success, trigger: model.bike.state.isReady) { wasReady, isReady in
            !wasReady && isReady
        }
        .onChange(of: model.bike.state) { _, state in
            if state == .scanning { scanned = true }
        }
    }

    private var isPairing: Bool {
        switch model.bike.state {
        case .needsCode, .checkingCode: true
        default: false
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
            Text(selectedBike?.name ?? model.bike.rememberedBikeName ?? "Your bike")
                .font(.headline)
        } icon: {
            Image(systemName: BikeSymbol.outline)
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
            // On iOS 27 a list's own label style reports just the icon's width, which squeezes the text away.
            .labelStyle(.titleAndIcon)
            Divider()
            LabeledContent("Dashboard", value: model.bike.profile.name)
                .accessibilityIdentifier("dashboardKind")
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
        let sameDashboard = report.dashboard == nil || report.dashboard == model.bike.profile.id.rawValue
        let sameModel = report.model == nil || report.model == model.bike.checkedModel
        return sameDashboard && sameModel && report.isCurrent(statusProfile: model.statusProfile) && report.appVersion == appVersion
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
        case .connecting, .discovering:
            ProgressView()
        case .reconnecting:
            ProgressView()
            Button("Scan for another bike") { model.bike.scan() }
                .buttonStyle(.borderless)
                .accessibilityIdentifier("scanButton")
        case .unavailable(.unauthorized):
            if CBManager.authorization != .restricted {
                Button {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                } label: {
                    Text("Open Settings")
                }
                .buttonStyle(PrimaryButtonStyle())
            }
        case .unavailable(.poweredOff):
            Text("Turn Bluetooth on in Control Centre or Settings, then scan for the bike.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        case .unavailable(.unsupported):
            Text("Bluetooth is not supported on this phone.")
        case .unavailable(.resetting):
            Text("Bluetooth is restarting. Wait, then try scanning again.")
        case .idle, .failed, .needsCode, .checkingCode, .needsModel:
            if model.bike.rememberedBikeID != nil {
                Button {
                    model.bike.connectRemembered()
                } label: {
                    Text("Connect")
                }
                .buttonStyle(PrimaryButtonStyle())
                Button("Scan for another bike") { model.bike.scan() }
                    .buttonStyle(.borderless)
                    .accessibilityIdentifier("scanButton")
            } else {
                Button {
                    model.bike.scan()
                } label: {
                    Text("Scan for bike")
                }
                .buttonStyle(PrimaryButtonStyle())
                .accessibilityIdentifier("scanButton")
            }
        }
    }
}

/// Asks first: some bikes have to be paired again from their own menu.
struct ForgetBikeButton: View {
    @Environment(AppModel.self) private var model
    @State private var asks = false
    let title: String

    var body: some View {
        Button(title, role: .destructive) { asks = true }
            .accessibilityIdentifier("forgetBikeButton")
            .alert("Forget this bike?", isPresented: $asks) {
                Button("Forget", role: .destructive) { model.forgetBike() }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("To use it again you scan for it and pair it as on the first day. The results of checking it are deleted.")
            }
    }
}

/// The six digits a Tripper Pod shows the first time.
struct PodCodeEntry: View {
    @Environment(AppModel.self) private var model
    @State private var code = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if case .checkingCode = model.bike.state {
                HStack(spacing: 12) {
                    ProgressView()
                    Text("Waiting for the dashboard…")
                }
            } else {
                Text("Type in the code on the dashboard").font(.headline)
                if case .needsCode(wasWrong: true) = model.bike.state {
                    Text("The dashboard didn't accept that code.").foregroundStyle(RideTheme.warning)
                }
                TextField("6 digits", text: $code)
                    .keyboardType(.numberPad)
                    .textContentType(.oneTimeCode)
                    .font(.title2.monospacedDigit())
                    .accessibilityIdentifier("podCode")
                Button {
                    if model.bike.enterCode(code) { code = "" }
                } label: {
                    Text("Pair")
                }
                .buttonStyle(PrimaryButtonStyle())
                .disabled(code.filter(\.isWholeNumber).count != 6)
                .accessibilityIdentifier("podPairButton")
            }
            Button("Cancel pairing") { code = ""; model.bike.disconnect() }
                .buttonStyle(.borderless)
        }
        .padding(.vertical, 8)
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
                                .fill(bar <= count ? RideTheme.cobalt : Color.secondary.opacity(0.25))
                                .frame(width: barWidth, height: barWidth * CGFloat(bar + 1))
                        }
                    }
                    .accessibilityHidden(true)
                    Text("\(title): \(rssi) dBm (not live)").monospacedDigit()
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(title == "Signal" ? "Signal" : "Last scan signal")
                .accessibilityValue("\(count) of 4 bars, \(rssi) dBm, not live")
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
