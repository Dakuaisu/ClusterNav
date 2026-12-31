import RideCore
import SwiftUI

struct RideSettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var showRecoveryDisclosure = false
    @State private var confirmingRecoveryDiscard = false
    @State private var voices: [SpokenVoice] = []

    var body: some View {
        @Bindable var model = model
        @Bindable var group = model.group
        NavigationStack {
            Form {
                Group {
                    Section {
                        Toggle("Spoken directions", isOn: $model.voiceEnabled)
                            .accessibilityIdentifier("voiceToggle")
                        Picker("Style", selection: $model.voiceStyle) {
                            Text("Detailed").tag(VoiceStyle.detailed)
                            Text("Concise").tag(VoiceStyle.concise)
                            Text("Essential").tag(VoiceStyle.essential)
                        }
                        .pickerStyle(.segmented)
                        .disabled(!model.voiceEnabled)
                        .accessibilityIdentifier("voiceStylePicker")
                        NavigationLink {
                            VoicePickerView()
                        } label: {
                            LabeledContent("Voice", value: voices.first { $0.id == model.voiceIdentifier }?.name ?? "Automatic")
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
                        Toggle("Announce arrivals", isOn: $group.announcesArrivals)
                            .disabled(!model.voiceEnabled || !model.speaksGroupNews)
                            .accessibilityIdentifier("groupArrivalsToggle")
                        LabeledContent("Plays through", value: model.voice.outputDescription)
                        if let reason = model.voice.holdReason {
                            Label(reason, systemImage: "speaker.slash").foregroundStyle(.orange)
                            if model.voice.holds.contains(.speakerFallback) {
                                Button("Use the phone speaker") { model.allowPhoneSpeaker() }
                            }
                        }
                    } header: {
                        Text("Voice")
                    } footer: {
                        Text("Uses whatever audio output the phone has chosen (helmet, earphones or speaker). Concise skips the early 1 km warning and road names. Essential gives one cue near each turn. Headset wake plays only after a headset has been quiet for a few seconds. Silent uses a very quiet tone; neither mode has been tried on a helmet headset. Open Voice for headset settings and firmware tips. With group ride news off, messages from friends, calls for help included, only show on the screen. If your headset disconnects, voice pauses until it's back or you allow the speaker.")
                    }

                    Section {
                        Toggle("Avoid tolls", isOn: $model.routePreferences.avoidTolls)
                            .accessibilityIdentifier("avoidTollsToggle")
                        Toggle("Avoid highways", isOn: $model.routePreferences.avoidHighways)
                            .accessibilityIdentifier("avoidHighwaysToggle")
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
                            Toggle("Prefer paved roads", isOn: $model.routePreferences.prefersPaved)
                                .accessibilityIdentifier("preferPavedToggle")
                        }
                        Toggle("Look for faster routes", isOn: $model.looksForFasterRoutes)
                            .accessibilityIdentifier("fasterRoutesToggle")
                        Toggle("Switch unless I cancel", isOn: $model.switchesToFasterRoutes)
                            .disabled(!model.looksForFasterRoutes)
                            .accessibilityIdentifier("fasterSwitchToggle")
                        Toggle("Warn about traffic delays", isOn: $model.warnsOfTraffic)
                            .accessibilityIdentifier("trafficToggle")
                    } header: {
                        Text("Routes")
                    } footer: {
                        Text("Applies to new routes and reroutes. Apple Maps may still use a toll road or highway when there is no other way. Flowing picks a twistier alternative within the time limit; Twisty also looks once more without highways when they are allowed. A paved preference, where available, favours suitable roads but does not rule out unpaved ones. On a ride, Apple Maps is asked about every five minutes whether another way is quicker. With Switch unless I cancel on, a faster route is taken after about 30 seconds, or sooner if its turn-off is near. With it off, your route only changes if you tap Switch. Traffic delays are mentioned once they add up to five minutes."
                             + (model.onDeviceRouter?.canAnswer == true ? " Routes found on this phone avoid them the same way, and know nothing of traffic." : ""))
                            .foregroundStyle(Color.primary)
                            .accessibilityIdentifier("routeSettingsExplanation")
                    }

                    if model.packs.isOffered {
                        Section {
                            NavigationLink {
                                OfflineMapsView()
                            } label: {
                                LabeledContent("Offline maps", value: OfflineMapsView.summary(model.packs.installed))
                            }
                            .accessibilityIdentifier("offlineMapsLink")
                        } footer: {
                            Text("Maps and routes for riding without signal, one region at a time.")
                        }
                    }

                    Section {
                        Toggle("Weather along the route", isOn: $model.weatherAlongRoute)
                            .disabled(!model.weather.isAvailable)
                            .accessibilityIdentifier("weatherToggle")
                    } footer: {
                        Text(model.weather.isAvailable
                             ? "Off until you turn it on. Rounded points along your route are sent to Open-Meteo for a forecast. Weather is not checked in simulation or without a connection."
                             : "This build has no weather service configured.")
                    }

                    CrashSafetySettings()

                    Section {
                        Picker("Driving side", selection: $model.drivingSidePreference) {
                            Text(DrivingSidePreference.automatic.resolved() == .left ? "Auto (Left)" : "Auto (Right)")
                                .tag(DrivingSidePreference.automatic)
                            Text("Left-hand traffic").tag(DrivingSidePreference.left)
                            Text("Right-hand traffic").tag(DrivingSidePreference.right)
                        }
                        .accessibilityIdentifier("drivingSidePicker")
                    } footer: {
                        Text("Which way round roundabouts go, and the side of U-turns. Auto follows the region set in this iPhone's settings, not where you are: pick a side when you ride in a country that drives on the other one.")
                    }

                    Section {
                        Toggle("Warn about sharp bends", isOn: $model.warnsOfBends)
                            .accessibilityIdentifier("bendsToggle")
                    } footer: {
                        Text("Shows a bend ahead when your speed would need a strong lean, and says the sharpest aloud. It only knows the shape of the road on the map, so some bends are missed. No warning doesn't mean the road is clear.")
                    }

                    RoadAlertsSection()

                    Section {
                        Toggle("Zoom the map with speed", isOn: $model.zoomsWithSpeed)
                            .accessibilityIdentifier("zoomToggle")
                    } footer: {
                        Text("Closer in slow streets and before a turn, further away with more road ahead when fast. Turn it off to keep your own zoom.")
                    }

                    Section {
                        NavigationLink {
                            HandlebarButtonsView()
                        } label: {
                            Label("Handlebar buttons", systemImage: "dpad")
                        }
                        .accessibilityIdentifier("handlebarButtonsLink")
                    } footer: {
                        Text("For a Bluetooth remote on the handlebar, or the buttons of a dashboard that passes them on.")
                    }

                    Section {
                        Toggle("Energy saving", isOn: $model.energySaving)
                            .accessibilityIdentifier("energyToggle")
                    } footer: {
                        Text("Fewer Lock Screen updates and no map animations, and friends in a group see you move every 6 seconds instead of 2. GPS accuracy, rerouting and dashboard timing are unchanged. Savings haven't been measured yet. Turns on by itself while the phone is hot.")
                    }

                    Section {
                        Toggle("Simulation mode", isOn: Binding(get: { model.simulationMode },
                                                                set: { model.setSimulationMode($0) }))
                            .disabled(model.stage != .choosing || model.provider == nil || model.group.isActive)
                            .accessibilityIdentifier("settingsSimulationToggle")
                        NavigationLink {
                            DiagnosticsView()
                        } label: {
                            Label("Diagnostics", systemImage: "wrench.and.screwdriver")
                        }
                        .accessibilityIdentifier("diagnosticsLink")
                    } header: {
                        Text("Advanced")
                    } footer: {
                        Text("Simulation replays a synthetic route without Apple or Google route requests. Change it only between rides. Diagnostics is for parked-bike testing.")
                    }

                    Section {
                        Toggle("Offer to resume interrupted rides", isOn: Binding(
                            get: { model.recovery.enabled },
                            set: { on in on ? (showRecoveryDisclosure = true) : model.setRecoveryEnabled(false) }))
                            .accessibilityIdentifier("recoveryToggle")
                        if let problem = model.recovery.problem {
                            Text(problem).font(.footnote).foregroundStyle(.orange)
                        }
                        if model.recovery.isBlocked, !model.recovery.isUnavailable {
                            Button("Discard saved ride", role: .destructive) { confirmingRecoveryDiscard = true }
                                .accessibilityIdentifier("discardRecoveryFileButton")
                        }
                    } header: {
                        Text("Ride recovery")
                    } footer: {
                        Text("You can resume for 24 hours after the last checkpoint. ClusterNav keeps the destination, any stop and your route options on this phone until the next recovery check after expiry. The routes of the current ride are kept too, so it can go on without signal, and are deleted when it ends. Turning this off deletes everything.")
                    }

                    Section {
                        ShareLink(item: DiagnosticFile { [model] in model.diagnosticsExport() }, preview: SharePreview("ClusterNav log")) {
                            Label("Share diagnostic log", systemImage: "stethoscope")
                        }
                        .accessibilityIdentifier("shareLogButton")
                    } header: {
                        Text("Something went wrong?")
                    } footer: {
                        Text("The last 500 events since the app was opened: bike, GPS, group and route states with their times. No locations, road names, people or bike identifiers. Share it before closing the app; it isn't saved.")
                    }

                    Section {
                        Link(destination: WebPages.privacyPolicy) {
                            Label("Privacy policy", systemImage: "hand.raised")
                        }
                        .accessibilityIdentifier("privacyPolicyLink")
                        Link(destination: WebPages.support) {
                            Label("Help and contact", systemImage: "questionmark.circle")
                        }
                        .accessibilityIdentifier("supportLink")
                        NavigationLink {
                            LicenceView(title: "Licence", file: .own)
                        } label: {
                            Label("Licence", systemImage: "doc.text")
                        }
                        .accessibilityIdentifier("licenceLink")
                        NavigationLink {
                            LicenceView(title: "Code from other projects", file: .others)
                        } label: {
                            Label("Code from other projects", systemImage: "shippingbox")
                        }
                        .accessibilityIdentifier("noticesLink")
                        NavigationLink {
                            MapCreditsView()
                        } label: {
                            Label("Map credits", systemImage: "map")
                        }
                        .accessibilityIdentifier("mapCreditsLink")
                    } footer: {
                        Text("ClusterNav may be used, changed and shared for non-commercial purposes only.")
                    }

                    Section("Places") {
                        shortcutRow("Home", place: model.places.home, shortcut: .home)
                        shortcutRow("Work", place: model.places.work, shortcut: .work)
                        Button("Clear recent destinations", role: .destructive) { model.clearRecents() }
                            .disabled(model.places.recents.isEmpty)
                    }
                }
                .listRowBackground(RideTheme.card)
            }
            .rideListStyle()
            .task { voices = await SpokenVoice.load() }
            .navigationTitle("Ride settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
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
        .parkedTask("Pull over to change ride settings") { dismiss() }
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
