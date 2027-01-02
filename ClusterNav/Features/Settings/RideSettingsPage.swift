import RideCore
import SwiftUI

enum RideSettingsCategory: String, CaseIterable, Identifiable {
    case audio, routes, autoRide, maps, safety, display, power, privacy, places, advanced, help

    var id: String { rawValue }

    var title: String {
        switch self {
        case .audio: "Audio and voice"
        case .routes: "Routes"
        case .autoRide: "Auto-start Just ride"
        case .maps: "Maps and road alerts"
        case .safety: "Safety and emergency"
        case .display: "Display and controls"
        case .power: "Power"
        case .privacy: "Privacy and ride recovery"
        case .places: "Places"
        case .advanced: "Advanced and diagnostics"
        case .help: "Help, privacy and licences"
        }
    }
}

struct RideSettingsPage: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.scenePhase) private var scenePhase
    let category: RideSettingsCategory
    let done: () -> Void
    @State private var voices: [SpokenVoice]?
    @State private var showRecoveryDisclosure = false
    @State private var confirmingRecoveryDiscard = false
    @State private var confirmingClearRecents = false

    var body: some View {
        Form {
            Group {
                switch category {
                case .audio: audio
                case .routes: routes
                case .autoRide: AutoRideSettings()
                case .maps: maps
                case .safety: CrashSafetySettings()
                case .display: display
                case .power: power
                case .privacy: recovery
                case .places: places
                case .advanced: advanced
                case .help: help
                }
            }
            .listRowBackground(RideTheme.card)
        }
        .rideListStyle()
        .navigationTitle(category.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) { Button("Done", action: done) }
        }
        .task(id: scenePhase) {
            // A voice may have been downloaded in iOS Settings meanwhile.
            if category == .audio, scenePhase == .active { voices = await SpokenVoice.load() }
        }
        .alert("Discard the saved ride?", isPresented: $confirmingRecoveryDiscard) {
            Button("Discard", role: .destructive) { model.discardRecovery() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("It can't be read by this version.")
        }
        .alert("Keep interrupted rides?", isPresented: $showRecoveryDisclosure) {
            Button("Turn on") { model.setRecoveryEnabled(true) }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("ClusterNav stores your current destination, stops and the routes of this ride on this phone, excluded from backups. Recovery expires after 24 hours; ClusterNav deletes the expired record when it next checks. Resuming always asks first and gets a fresh route when there is signal.")
        }
    }

    private var audio: some View {
        @Bindable var model = model
        @Bindable var group = model.group
        return Section {
            Toggle("Spoken directions", isOn: $model.voiceEnabled)
                .accessibilityIdentifier("voiceToggle")
            if dynamicTypeSize.isAccessibilitySize {
                Picker("Style", selection: $model.voiceStyle) {
                    Text("Detailed").tag(VoiceStyle.detailed)
                    Text("Concise").tag(VoiceStyle.concise)
                    Text("Essential").tag(VoiceStyle.essential)
                }
                .pickerStyle(.menu)
                .disabled(!model.voiceEnabled)
                .accessibilityIdentifier("voiceStylePicker")
            } else {
                Picker("Style", selection: $model.voiceStyle) {
                    Text("Detailed").tag(VoiceStyle.detailed)
                    Text("Concise").tag(VoiceStyle.concise)
                    Text("Essential").tag(VoiceStyle.essential)
                }
                .pickerStyle(.segmented)
                .disabled(!model.voiceEnabled)
                .accessibilityIdentifier("voiceStylePicker")
            }
            NavigationLink {
                VoicePickerView()
            } label: {
                LabeledContent("Voice", value: VoicePickerView.selectionSummary(model.voiceIdentifier, voices: voices))
            }
            .disabled(!model.voiceEnabled)
            .accessibilityIdentifier("voicePickerLink")
            Picker("Headset wake", selection: $model.headsetWake) {
                Text("Off").tag(HeadsetWake.off)
                Text("Silent").tag(HeadsetWake.silent)
                Text("Chime").tag(HeadsetWake.chime)
            }
            .disabled(!model.voiceEnabled)
            .accessibilityIdentifier("headsetWakePicker")
            Picker("Lead time", selection: $model.wakeLead) {
                Text("0.2 s").tag(Duration.milliseconds(200))
                Text("0.3 s").tag(Duration.milliseconds(300))
                Text("0.6 s").tag(Duration.milliseconds(600))
            }
            .disabled(!model.voiceEnabled || model.headsetWake == .off)
            .accessibilityIdentifier("headsetWakeLeadPicker")
            Toggle("Speak group ride news", isOn: $model.speaksGroupNews)
                .disabled(!model.voiceEnabled)
                .accessibilityIdentifier("groupVoiceToggle")
            Toggle("Show group arrivals", isOn: $group.announcesArrivals)
                .accessibilityIdentifier("groupArrivalsToggle")
            if !model.voiceEnabled {
                Text("Turn on spoken directions to change voice settings.").font(.footnote).foregroundStyle(.secondary)
            }
            if model.voiceEnabled && model.headsetWake == .off {
                Text("Choose a headset wake mode to change its lead time.").font(.footnote).foregroundStyle(.secondary)
            }
            LabeledContent("Plays through", value: model.voice.outputDescription)
            if let reason = model.voice.holdReason {
                Label(reason, systemImage: "speaker.slash").foregroundStyle(RideTheme.warning)
                if model.voice.holds.contains(.speakerFallback) {
                    Button("Use the phone speaker") { model.allowPhoneSpeaker() }
                }
            }
        } header: {
            Text("Voice")
        } footer: {
            VStack(alignment: .leading, spacing: 8) {
                Text("Uses the phone's selected audio output. If your headset disconnects, speech pauses.")
                DisclosureGroup("Voice details") {
                    Text("Concise skips the early 1 km warning and road names. Essential gives one cue near each turn. Headset wake plays only after a headset has been quiet for a few seconds. Silent uses a very quiet tone; neither mode has been tried on a helmet headset. Open Voice for headset settings and firmware tips. With group ride news off, messages from friends, calls for help included, only show on the screen. Voice resumes when the headset returns or you allow the speaker.")
                }
            }
        }
    }

    private var routes: some View {
        @Bindable var model = model
        return Group {
            Section {
                Toggle("Avoid tolls", isOn: $model.routePreferences.avoidTolls).accessibilityIdentifier("avoidTollsToggle")
                Toggle("Avoid highways", isOn: $model.routePreferences.avoidHighways).accessibilityIdentifier("avoidHighwaysToggle")
                if dynamicTypeSize >= .accessibility1 {
                    Picker("Route style", selection: $model.routePreferences.curviness) {
                        ForEach(RouteCurviness.allCases) { style in Text(style.title).tag(style) }
                    }
                    .pickerStyle(.menu)
                    .accessibilityIdentifier("curvinessPicker")
                } else {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Route style")
                        Picker("Route style", selection: $model.routePreferences.curviness) {
                            ForEach(RouteCurviness.allCases) { style in Text(style.title).tag(style) }
                        }
                        .pickerStyle(.segmented)
                        .accessibilityIdentifier("curvinessPicker")
                    }
                }
                if model.canPreferPaved {
                    Toggle("Prefer paved roads", isOn: $model.routePreferences.prefersPaved).accessibilityIdentifier("preferPavedToggle")
                }
                Toggle("Look for faster routes", isOn: $model.looksForFasterRoutes).accessibilityIdentifier("fasterRoutesToggle")
                Toggle("Switch unless I cancel", isOn: $model.switchesToFasterRoutes)
                    .disabled(!model.looksForFasterRoutes).accessibilityIdentifier("fasterSwitchToggle")
                if !model.looksForFasterRoutes {
                    Text("Turn on faster-route checks to change automatic switching.").font(.footnote).foregroundStyle(.secondary)
                }
                Toggle("Warn about traffic delays", isOn: $model.warnsOfTraffic).accessibilityIdentifier("trafficToggle")
            } header: {
                Text("Routes")
            } footer: {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Applies to new routes and reroutes. Avoidances are preferences, not guarantees.")
                    DisclosureGroup("How routes work") {
                        Text("Apple Maps may still use a toll road or highway when there is no other way. Flowing picks a twistier alternative within the time limit; Twisty also looks once more without highways when they are allowed. A paved preference, where available, favours suitable roads but does not rule out unpaved ones. On a ride, Apple Maps is asked about every five minutes whether another way is quicker. With Switch unless I cancel on, a faster route is taken after about 30 seconds, or sooner if its turn-off is near. With it off, your route only changes if you tap Switch. Traffic delays are mentioned once they add up to five minutes."
                             + (model.onDeviceRouter?.canAnswer == true ? " Routes found on this phone avoid them the same way, and know nothing of traffic." : ""))
                            .accessibilityIdentifier("routeSettingsExplanation")
                    }
                }
            }
            Section {
                Picker("Driving side", selection: $model.drivingSidePreference) {
                    Text(DrivingSidePreference.automatic.resolved() == .left ? "Auto (Left)" : "Auto (Right)")
                        .tag(DrivingSidePreference.automatic)
                    Text("Left-hand traffic").tag(DrivingSidePreference.left)
                    Text("Right-hand traffic").tag(DrivingSidePreference.right)
                }
                .accessibilityIdentifier("drivingSidePicker")
            } footer: {
                Text("For roundabouts and U-turns. Auto follows the iPhone's region, not where you are; choose the local side when needed.")
            }
        }
    }

    private var maps: some View {
        @Bindable var model = model
        return Group {
            if model.packs.isOffered {
                Section {
                    NavigationLink {
                        OfflineMapsView()
                    } label: {
                        LabeledContent("Offline maps", value: OfflineMapsView.summary(model.packs.installed))
                    }
                    .accessibilityIdentifier("offlineMapsLink")
                } footer: {
                    Text("Download regions for maps and on-device routes without signal. Road alert data is separate.")
                }
            }
            Section {
                Toggle("Weather along the route", isOn: $model.weatherAlongRoute)
                    .disabled(!model.weather.isAvailable).accessibilityIdentifier("weatherToggle")
                if model.weather.isAvailable {
                    WeatherAttribution(identifier: "weatherSettingsAttribution")
                }
            } footer: {
                Text(model.weather.isAvailable
                     ? "Off until enabled. Rounded route points and your internet address go to Open-Meteo. Weather is not checked in simulation or without a connection. Arrival times are estimates; forecasts cover only two days and can miss conditions. No warning does not mean the road is clear."
                     : "This build has no weather service configured.")
            }
            Section {
                Toggle("Warn about sharp bends", isOn: $model.warnsOfBends).accessibilityIdentifier("bendsToggle")
            } footer: {
                Text("Shows a bend when your speed would need a strong lean and speaks the sharpest. Map-based warnings can miss bends; no warning doesn't mean the road is clear.")
            }
            RoadAlertsSection()
        }
    }

    private var display: some View {
        @Bindable var model = model
        return Group {
            Section {
                Toggle("Zoom the map with speed", isOn: $model.zoomsWithSpeed).accessibilityIdentifier("zoomToggle")
            } footer: {
                Text("Zooms closer at low speed and before turns. Turn it off to keep your own zoom.")
            }
            Section {
                NavigationLink { HandlebarButtonsView() } label: {
                    Label("Handlebar buttons", systemImage: "dpad")
                }
                .accessibilityIdentifier("handlebarButtonsLink")
            } footer: {
                Text("For a Bluetooth remote on the handlebar, or the buttons of a dashboard that passes them on.")
            }
        }
    }

    private var power: some View {
        @Bindable var model = model
        return Section {
            Toggle("Energy saving", isOn: $model.energySaving).accessibilityIdentifier("energyToggle")
            if model.isHot {
                Text("Updates are temporarily reduced because the phone is hot.")
                    .font(.footnote).foregroundStyle(RideTheme.warning)
            }
        } footer: {
            Text("Fewer Lock Screen updates and no map animations. Group position updates slow from 2 to 6 seconds. GPS accuracy, rerouting and dashboard timing are unchanged. Savings haven't been measured; the phone also reduces these updates when hot.")
        }
    }

    private var recovery: some View {
        Section {
            Toggle("Offer to resume interrupted rides", isOn: Binding(
                get: { model.recovery.enabled },
                set: { on in on ? (showRecoveryDisclosure = true) : model.setRecoveryEnabled(false) }))
                .accessibilityIdentifier("recoveryToggle")
            if let problem = model.recovery.problem { Text(problem).font(.footnote).foregroundStyle(RideTheme.warning) }
            if model.recovery.isBlocked, !model.recovery.isUnavailable {
                Button("Discard saved ride", role: .destructive) { confirmingRecoveryDiscard = true }
                    .accessibilityIdentifier("discardRecoveryFileButton")
            }
        } header: {
            Text("Ride recovery")
        } footer: {
            Text("Offer to resume for 24 hours. Destination, stops, route options and current ride routes stay on this phone; expiry is removed at the next check. Turning this off deletes recovery data.")
        }
    }

    private var places: some View {
        Section("Places") {
            shortcutRow("Home", place: model.places.home, shortcut: .home)
            shortcutRow("Work", place: model.places.work, shortcut: .work)
            Button("Clear recent destinations", role: .destructive) { confirmingClearRecents = true }
                .disabled(model.places.recents.isEmpty)
                .alert("Clear recent destinations?", isPresented: $confirmingClearRecents) {
                    Button("Clear", role: .destructive) { model.clearRecents() }
                    Button("Cancel", role: .cancel) {}
                }
        }
    }

    private var advanced: some View {
        Group {
            Section {
                Toggle("Simulation mode", isOn: Binding(get: { model.simulationMode }, set: { model.setSimulationMode($0) }))
                    .disabled(model.stage != .choosing || model.provider == nil || model.group.isActive)
                    .accessibilityIdentifier("settingsSimulationToggle")
                if model.stage != .choosing || model.provider == nil || model.group.isActive {
                    Text("Simulation can be changed between rides, when a provider is available and no group is active.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                NavigationLink { DiagnosticsView() } label: {
                    Label("Diagnostics", systemImage: "wrench.and.screwdriver")
                }
                .accessibilityIdentifier("diagnosticsLink")
            } header: {
                Text("Advanced")
            } footer: {
                Text("Simulation replays a synthetic route without Apple or Google route requests. Change it only between rides. Diagnostics is for parked-bike testing.")
            }
            Section {
                NavigationLink {
                    DiagnosticLogView(done: done)
                } label: {
                    Label("Preview and share diagnostic log", systemImage: "stethoscope")
                }
                .accessibilityIdentifier("shareLogButton")
            } header: {
                Text("Something went wrong?")
            } footer: {
                Text("The last 500 events since the app was opened: bike, GPS, group and route states and times, with app, OS and provider versions. No locations, road names, people or bike identifiers. The log isn't kept after closing the app; shared copies remain where you send them.")
            }
        }
    }

    private var help: some View {
        Section {
            Link(destination: WebPages.privacyPolicy) { Label("Privacy policy", systemImage: "hand.raised") }
                .accessibilityIdentifier("privacyPolicyLink")
            Link(destination: WebPages.support) { Label("Help and contact", systemImage: "questionmark.circle") }
                .accessibilityIdentifier("supportLink")
            NavigationLink { LicenceView(title: "Licence", file: .own) } label: { Label("Licence", systemImage: "doc.text") }
                .accessibilityIdentifier("licenceLink")
            NavigationLink { LicenceView(title: "Code from other projects", file: .others) } label: {
                Label("Code from other projects", systemImage: "shippingbox")
            }
            .accessibilityIdentifier("noticesLink")
            NavigationLink { MapCreditsView() } label: { Label("Map credits", systemImage: "map") }
                .accessibilityIdentifier("mapCreditsLink")
        } footer: {
            Text("ClusterNav may be used, changed and shared for non-commercial purposes only. Third-party components have their own licences. Policy and help links need a connection; bundled notices are available offline.")
        }
    }

    @ViewBuilder
    private func shortcutRow(_ title: String, place: Favourite?, shortcut: AppModel.Shortcut) -> some View {
        if let place {
            HStack {
                LabeledContent(title, value: place.label)
                RowMenu(name: title) {
                    Button("Clear \(title)", systemImage: "trash", role: .destructive) { model.clearShortcut(shortcut) }
                }
            }
            .swipeActions {
                Button("Clear", role: .destructive) { model.clearShortcut(shortcut) }
            }
        } else {
            LabeledContent(title, value: "Not set")
        }
    }
}
