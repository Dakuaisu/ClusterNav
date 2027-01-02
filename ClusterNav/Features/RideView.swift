import Charts
import RideCore
import SwiftUI

struct RideView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase
    @State private var showSettings = false
    @State private var panelSize: RidePanelSize = .medium
    @State private var showingCockpit = false
    @State private var coveredTop: CGFloat = 0
    @State private var coveredBottom: CGFloat = 0
    @State private var panelHeight: CGFloat = 0
    @State private var controlsHeight: CGFloat = 48
    @State private var steadyControls: CGFloat = 48

    var body: some View {
        NavigationStack {
            GeometryReader { geometry in
                ZStack {
                    if ridingTo == nil || !showingCockpit {
                        RideMap(insets: UIEdgeInsets(top: geometry.safeAreaInsets.top + coveredTop + 8, left: 8,
                                                     bottom: geometry.safeAreaInsets.bottom + coveredBottom + 8, right: 8))
                            .ignoresSafeArea()
                            .transition(.opacity)
                    }
                    if let ridingTo {
                        ActiveRideView(pending: ridingTo, showingCockpit: $showingCockpit,
                                       coveredTop: $coveredTop, coveredBottom: $coveredBottom)
                            .transition(.asymmetric(insertion: reduceMotion ? .opacity : .identity, removal: .opacity))
                    } else if model.stage == .freeRide {
                        FreeRideView(coveredTop: $coveredTop, coveredBottom: $coveredBottom)
                            .transition(.opacity)
                    } else {
                        planning(height: geometry.size.height)
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                }
                .animation(reduceMotion ? nil : RideTheme.motion, value: ridingTo == nil)
                .animation(reduceMotion ? nil : RideTheme.motion, value: model.stage == .freeRide)
                .animation(reduceMotion ? nil : .easeInOut(duration: 0.28), value: showingCockpit)
            }
            .toolbar(.hidden, for: .navigationBar)
            .toolbar(ridingTo != nil && showingCockpit ? .hidden : .automatic, for: .tabBar)
            .navigationTitle("Ride")
            .sheet(isPresented: $showSettings) { RideSettingsView() }
            .modifier(FreeRideQuestion())
            .alert("Location for Just ride", isPresented: Binding(get: { model.asksForFreeRideLocation },
                                                                   set: { model.asksForFreeRideLocation = $0 })) {
                Button("Continue") { model.continueFreeRideLocationRequest() }
                Button("Not now", role: .cancel) {}
            } message: {
                Text("Location shows your position and speed. If you record, the GPS track is saved on this phone.")
            }
            .alert(model.droppedPin.map { $0.label.isEmpty ? "Place on the map" : $0.label } ?? "",
                   isPresented: Binding(get: { model.droppedPin != nil }, set: { if !$0 { model.droppedPin = nil } })) {
                if model.canSuggestStops {
                    Button("Add as a stop") { model.addDroppedPinAsStop() }
                }
                Button("Ride here instead") { model.rideToDroppedPin() }
                Button("Cancel", role: .cancel) {}
            }
            .onChange(of: model.stage) { _, stage in
                withAnimation(reduceMotion ? nil : RideTheme.motion) {
                    switch stage {
                    case .choosing, .requesting, .preview, .atStop, .failed:
                        panelSize = .medium
                        showingCockpit = false
                    case .confirming, .navigating, .freeRide: break
                    }
                }
            }
            .task(id: scenePhase) {
                if scenePhase == .active { await model.refreshLocationServices() }
            }
            .sensoryFeedback(.selection, trigger: model.selectedRouteID) { old, new in
                old != nil && new != nil && old != new
            }
            .sensoryFeedback(.warning, trigger: model.roadAlerts.hapticCount)
        }
    }

    private var ridingTo: AppModel.PendingDestination? {
        if case .navigating(let pending) = model.stage { return pending }
        return nil
    }

    private func planning(height: CGFloat) -> some View {
        VStack(spacing: 10) {
            GlassGroup {
                HStack(spacing: 8) {
                    StatusChips()
                    Spacer(minLength: 0)
                    GlassCircleButton(systemImage: "gearshape.fill") { showSettings = true }
                        .accessibilityLabel("Ride settings")
                        .accessibilityIdentifier("rideSettingsButton")
                }
            }
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { coveredTop = $0 }
            Spacer(minLength: 0)
            MapControls(steadyHeight: $steadyControls)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { controlsHeight = $0 }
            RidePanel(size: $panelSize, availableHeight: height - 60, limit: height - coveredTop - controlsHeight - 38,
                      onSettle: { panelHeight = $0 }) {
                planningList
            } footer: {
                if case .preview = model.stage { PreviewActions() }
            }
            .onChange(of: panelHeight + steadyControls + 10, initial: true) { _, covered in coveredBottom = covered }
        }
        .padding(.horizontal, 10)
        .padding(.bottom, 8)
    }

    private var planningList: some View {
        List {
            Group { planningSections }
                .listRowBackground(RideTheme.card)
        }
        .listStyle(.insetGrouped)
        .listSectionSpacing(14)
        .contentMargins(.horizontal, 14, for: .scrollContent)
        .contentMargins(.top, 4, for: .scrollContent)
        .scrollContentBackground(.hidden)
        .scrollDismissesKeyboard(.interactively)
        .animation(reduceMotion ? nil : .snappy, value: model.stage)
        .animation(reduceMotion ? nil : .snappy, value: model.search.suggestions.count)
        .animation(reduceMotion ? nil : .snappy, value: model.selectedRouteID)
    }

    @ViewBuilder private var planningSections: some View {
        if model.mode == .live, !model.termsAccepted, let provider = model.provider {
            Section("Before your first ride") {
                Text(provider.termsNotice).font(.footnote)
                Button("I understand") { model.acceptTerms() }
                    .accessibilityIdentifier("acceptTermsButton")
            }
        }

        switch model.stage {
        case .choosing, .confirming:
            if model.showsGarageDueOnRide {
                Section {
                    NavigationLink {
                        GarageView()
                    } label: {
                        Label("A service is due or coming up", systemImage: "wrench.and.screwdriver")
                    }
                    .accessibilityIdentifier("garageDueRow")
                }
            }
            if model.recoveryOffer != nil { RecoveryPrompt() }
            DestinationPicker(expandPanel: { panelSize = .expanded }, collapsePanel: { panelSize = .compact })
        case .requesting(let pending):
            Section {
                HStack(spacing: 12) {
                    ProgressView()
                    Text("Finding routes to \(Self.title(pending))…")
                }
                .padding(.vertical, 8)
                Button("Cancel", role: .cancel) { model.cancelRouteOperation() }
                    .accessibilityIdentifier("cancelRequestButton")
            }
        case .preview(let pending):
            RouteChoice(pending: pending)
        case .atStop(let pending):
            AtStop(pending: pending)
        case .failed(let pending, let message):
            let own = model.savedRoutes(to: pending)
            Section {
                Label(message, systemImage: "exclamationmark.triangle.fill")
                    .foregroundStyle(RideTheme.warning)
                    .accessibilityIdentifier("routeError")
                if model.locationAccessProblem() != nil, model.locationSettingsUseful,
                   let settings = URL(string: UIApplication.openSettingsURLString) {
                    Button("Open Settings") { openURL(settings) }
                }
                Button("Try again") { model.retry() }
                Button("Choose another destination") { model.cancelDestination() }
            } header: {
                Text("Couldn't get a route")
            }
            if !own.isEmpty {
                Section {
                    ForEach(own, id: \.self) { ref in
                        Button(model.routes.name(ref), systemImage: "point.bottomleft.forward.to.point.topright.scurvepath.fill") {
                            model.rideRoute(ref)
                        }
                        .accessibilityIdentifier("ownRoute-\(model.routes.name(ref))")
                    }
                } header: {
                    Text("Your own routes there")
                } footer: {
                    Text("These are on this phone and work without a connection.")
                }
            }
        case .navigating, .freeRide:
            EmptyView()
        }

        Section {
            EmptyView()
        } footer: {
            Text(routeUsageText)
        }
    }

    static func title(_ pending: AppModel.PendingDestination) -> String { title(pending.label, at: pending.coordinate) }

    static func title(_ label: String, at place: Coordinate) -> String {
        label.isEmpty ? String(format: "%.5f, %.5f", place.latitude, place.longitude) : label
    }

    private var routeUsageText: String {
        let usage = model.routeGate.usage
        switch model.routeGate.policy {
        case .disabled(let reason):
            return "Live navigation off: \(reason)."
        case .metered(let limits):
            return "Destinations today \(usage.dayCount)/\(limits.perDay), this month \(usage.monthCount)/\(limits.perMonth). Local limit only: it resets on reinstall and does not guarantee zero Google charges."
        case .unmetered:
            return "Apple Maps plans routes for cars. It has no motorcycle profile, so check that the roads suit your bike."
                + (model.onDeviceRouter?.canAnswer == true ? " Without signal, your offline maps are used where they reach." : "")
        }
    }
}

/// Bike link and mode at a glance.
private struct StatusChips: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Button {
            model.selectedTab = .bike
        } label: {
            Chip(text: model.bike.state.isReady ? "Bike connected" : "No bike",
                 systemImage: model.bike.state.isReady ? "checkmark.circle.fill"
                     : "antenna.radiowaves.left.and.right.slash",
                 tint: model.bike.state.isReady ? RideTheme.good : RideTheme.warning)
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(model.bike.state.isReady ? "Bike connected" : "Bike not connected")
        .accessibilityHint("Opens the Bike tab")
        .accessibilityIdentifier("linkStatus")
        if model.mode == .simulation {
            Chip(text: "Simulation", systemImage: "testtube.2", tint: .purple)
                .accessibilityIdentifier("simulationBadge")
        }
    }
}

struct Chip: View {
    let text: String
    let systemImage: String
    let tint: Color

    var body: some View {
        Label {
            Text(text).foregroundStyle(.primary)
        } icon: {
            Image(systemName: systemImage).foregroundStyle(tint)
        }
        .font(.subheadline.weight(.semibold))
        .lineLimit(1)
        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
        .padding(.horizontal, 14)
        .frame(minHeight: 44)
        .mapGlassSurface(Capsule())
    }
}

/// Candidate routes from the one request already made; choosing sends nothing.
private struct RouteChoice: View {
    @Environment(AppModel.self) private var model
    let pending: AppModel.PendingDestination
    @State private var namingPlan = false
    @State private var editingStops = false
    @State private var planName = ""
    @State private var planMessage: String?

    @ViewBuilder private func tags(_ option: RouteOption) -> some View {
        if model.routeOptions.count > 1, option.id == model.routeOptions.min(by: { $0.expectedSeconds < $1.expectedSeconds })?.id {
            Tag(text: "Fastest", tint: RideTheme.good)
        }
        if option.id == model.twistiestRouteID { Tag(text: "Twistiest", tint: .purple) }
        if option.hasHighways { Tag(text: "Highway", tint: .blue) }
        if option.hasTolls { Tag(text: "Tolls", tint: RideTheme.warning) }
        if option.source == .onDevice { Tag(text: "On this phone", tint: .gray) }
    }

    var body: some View {
        Section {
            if let first = pending.stops.first {
                Text("First leg to \(first.label.isEmpty ? "the first stop" : first.label). Later legs are calculated when you continue.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
            ForEach(model.routeOptions) { option in
                Button {
                    model.selectRoute(option.id)
                } label: {
                    HStack(alignment: .center, spacing: 12) {
                        Image(systemName: option.id == model.selectedRouteID ? "checkmark.circle.fill" : "circle")
                            .font(.title2)
                            .foregroundStyle(option.id == model.selectedRouteID ? RideTheme.cobalt : .secondary)
                        VStack(alignment: .leading, spacing: 4) {
                            Text(Format.duration(option.expectedSeconds))
                                .accessibilityLabel("\(Format.duration(option.expectedSeconds)) estimated")
                                .font(.title3.weight(.semibold))
                                .monospacedDigit()
                            Text("\(Format.distance(option.distanceMetres))\(option.name.isEmpty ? "" : " · via \(option.name)")")
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                            ViewThatFits(in: .horizontal) {
                                HStack(spacing: 6) { tags(option) }
                                VStack(alignment: .leading, spacing: 4) { tags(option) }
                            }
                        }
                        Spacer(minLength: 0)
                    }
                    .contentShape(Rectangle())
                    .padding(.vertical, 4)
                }
                .buttonStyle(.plain)
                .disabled(model.startStatus == .checking || model.previewExpired)
                .accessibilityAddTraits(option.id == model.selectedRouteID ? .isSelected : [])
                .accessibilityIdentifier("routeOption-\(option.id)")
            }
            if model.twistySearch == .searching {
                HStack(spacing: 12) {
                    ProgressView()
                    Text("Looking for a twistier route…")
                }
            } else if model.twistySearch == .nothing {
                Text("No clearly twistier route was found.").font(.footnote).foregroundStyle(.secondary)
            } else if model.canLookForTwistierRoute {
                Button("Look for a twistier route", systemImage: "road.lanes.curved.right") { model.lookForTwistierRoute() }
                    .accessibilityIdentifier("twistierButton")
            }
        } header: {
            Text("To \(RideView.title(pending))")
                .font(.title3.weight(.bold))
                .foregroundStyle(Color.primary)
                .textCase(nil)
                .accessibilityAddTraits(.isHeader)
        } footer: {
            if let approach = model.routeApproach {
                Text("No directions to this route from here. It is \(Format.distance(approach.metres)) to the \(approach.compass). You can start now: turns begin when you reach it.")
                    .foregroundStyle(RideTheme.warning)
            } else if model.previewIsFromEarlier {
                Text("No connection, so this is the route calculated earlier on this ride.").foregroundStyle(RideTheme.warning)
            } else if pending.savedRoute != nil {
                Text("Follows your saved route. Turns come from its shape, so there are no road names.")
            } else {
                Text("\(model.selectedRouteLabel ?? "Simulated route.") Times and distances are estimates.")
                    .accessibilityIdentifier("selectedRouteSource")
            }
        }

        if !model.weather.forecasts.isEmpty {
            Section("Weather along the route") {
                Text(WeatherPresentation.disclaimer)
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                WeatherForecastChips(forecasts: model.weather.forecasts, identifier: "weatherPreview")
                WeatherAttribution(identifier: "weatherPreviewAttribution")
            }
        } else if model.weather.isLoading {
            Section { ProgressView("Checking weather…").accessibilityIdentifier("weatherPreviewLoading") }
        } else if model.weather.isUnavailable {
            Section {
                Label("Weather is unavailable right now.", systemImage: "cloud.slash")
                    .accessibilityIdentifier("weatherPreviewUnavailable")
                Button("Try again") { model.refreshWeather() }.accessibilityIdentifier("weatherRetryButton")
            }
        }

        if pending.savedRoute != nil, let skips = model.nearestSkips {
            Section {
                Toggle("Join at the nearest point", isOn: Binding(get: { model.joinsNearest }, set: { model.joinRoute(atNearest: $0) }))
                    .disabled(model.startStatus == .checking)
                    .accessibilityIdentifier("joinNearestToggle")
            } footer: {
                Text("Leaves out the first \(Format.distance(skips)). Off, the way to the beginning of the route is shown.")
            }
        }

        if let ref = pending.savedRoute {
            Section("Climb") {
                if let profile = model.routes.elevation(ref) {
                    ElevationSummary(profile: profile)
                } else {
                    Text("Elevation unavailable in this file").foregroundStyle(.secondary)
                }
            }
        }

        if let ref = pending.savedRoute, case let pins = model.routes.waypoints(ref), !pins.isEmpty {
            Section {
                DisclosureGroup("\(pins.count) \(pins.count == 1 ? "place" : "places") along the way") {
                    ForEach(Array(pins.enumerated()), id: \.offset) { _, pin in
                        LabeledContent {
                            Text(Format.distance(pin.alongMetres)).monospacedDigit()
                        } label: {
                            Label(pin.title, systemImage: pin.symbol)
                        }
                    }
                }
                .accessibilityIdentifier("routeWaypoints")
            }
        }

        if model.mode == .live, pending.savedRoute == nil {
            Section {
                Toggle("Avoid tolls", isOn: Bindable(model).routePreferences.avoidTolls)
                    .accessibilityIdentifier("previewAvoidTolls")
                Toggle("Avoid highways", isOn: Bindable(model).routePreferences.avoidHighways)
                    .accessibilityIdentifier("previewAvoidHighways")
            } footer: {
                Text("Changing these looks for routes again and applies to later rides too.")
            }
        }

        if !pending.stops.isEmpty || model.canEditStops {
            Section {
                ForEach(Array(pending.stops.enumerated()), id: \.element.id) { index, stop in
                    Label(stop.label.isEmpty ? "Unnamed place" : stop.label, systemImage: "\(index + 1).circle.fill")
                }
                if let last = model.laterDestination {
                    Label("Then to \(last.label.isEmpty ? "an unnamed place" : last.label)", systemImage: "flag.checkered")
                        .accessibilityIdentifier("laterDestination")
                }
                if model.canEditStops {
                    Button(pending.stops.isEmpty ? "Add stops" : "Edit stops", systemImage: "mappin.and.ellipse") {
                        editingStops = true
                    }
                    .accessibilityIdentifier("editStopsButton")
                    .sheet(isPresented: $editingStops) {
                        PreviewStopsSheet(stops: pending.stops, destination: pending.coordinate)
                    }
                }
            } header: {
                if !pending.stops.isEmpty { Text("Stops on the way") }
            } footer: {
                if !pending.stops.isEmpty {
                    Text("Times and distances are for the leg to the first stop. Each later leg is calculated when you continue.")
                }
            }
        }

        if model.canSuggestStops {
            Section {
                NavigationLink {
                    StopSuggestionsView()
                } label: {
                    Label("Fuel, food or rest on the way", systemImage: "fuelpump")
                }
                .accessibilityIdentifier("findStopsLink")
            }
        }

        PreRideReady()

        Section {
            NavigationLink {
                RouteRehearsalView()
            } label: {
                Label("Rehearse this route", systemImage: "list.bullet.indent")
            }
            .disabled(model.rehearsalSteps.isEmpty)
            .accessibilityIdentifier("rehearseRouteLink")
            if pending.savedRoute == nil {
                Button {
                    planName = model.laterDestination.map { RideView.title($0.label, at: $0.coordinate) } ?? RideView.title(pending)
                    namingPlan = true
                } label: {
                    Label("Save as a ride plan", systemImage: "bookmark")
                }
                .accessibilityIdentifier("savePlanButton")
                .alert("Name this ride plan", isPresented: $namingPlan) {
                    TextField("Name", text: $planName)
                    Button("Save") {
                        planMessage = model.savePlan(named: planName) ?? "Saved. Find it under Ride plans on the Ride tab."
                    }
                    Button("Cancel", role: .cancel) {}
                }
            }
            if let planMessage {
                Text(planMessage).font(.footnote).foregroundStyle(.secondary)
                    .accessibilityIdentifier("planMessage")
            }
        }
    }
}

private struct ElevationSummary: View {
    let profile: ElevationProfile

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                stat("Up", profile.ascent, "arrow.up.right")
                stat("Down", profile.descent, "arrow.down.right")
                stat("Highest", profile.highest, "mountain.2.fill")
            }
            Chart(Array(profile.samples.enumerated()), id: \.offset) { index, height in
                AreaMark(x: .value("Distance", index), yStart: .value("Lowest", floor), yEnd: .value("Height", height))
                    .foregroundStyle(RideTheme.cobalt.opacity(0.25))
                LineMark(x: .value("Distance", index), y: .value("Height", height))
                    .foregroundStyle(RideTheme.cobalt)
            }
            .chartXAxis(.hidden)
            .chartYAxis(.hidden)
            .chartYScale(domain: floor...max(profile.highest, floor + 50))
            .frame(height: 64)
            .accessibilityHidden(true)
            Text("Elevation profile: \(Format.metres(profile.ascent)) up, \(Format.metres(profile.descent)) down, highest \(Format.metres(profile.highest)), estimated from the file.")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(.vertical, 4)
    }

    private var floor: Double { profile.samples.min() ?? 0 }

    private func stat(_ title: String, _ metres: Double, _ symbol: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Label(title, systemImage: symbol).font(.caption).foregroundStyle(.secondary)
            Text(Format.metres(metres)).font(.headline).monospacedDigit()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}

private struct PreviewActions: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            startMessage
            HStack(spacing: 10) {
                Button(role: .cancel) { model.cancelPreview() } label: {
                    Image(systemName: "xmark")
                        .font(.headline)
                        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                        .frame(width: 56, height: 56)
                        .background(Color.primary.opacity(0.1), in: Circle())
                        .contentShape(Circle())
                }
                .buttonStyle(PressStyle())
                .foregroundStyle(.primary)
                .accessibilityLabel("Cancel")
                .accessibilityIdentifier("cancelPreviewButton")

                if model.previewExpired {
                    Button { model.recalculatePreview() } label: {
                        Label("Recalculate", systemImage: "arrow.clockwise")
                    }
                    .buttonStyle(PrimaryButtonStyle())
                    .accessibilityIdentifier("recalculatePreviewButton")
                } else {
                    Button {
                        model.startNavigation()
                    } label: {
                        Label("Start", systemImage: "location.north.fill")
                    }
                    .buttonStyle(PrimaryButtonStyle())
                    .disabled(model.startStatus == .checking || model.selectedRouteID == nil || model.recalculation != nil)
                    .accessibilityIdentifier("startNavigationButton")
                }
            }
        }
        .padding(.horizontal, 14)
        .padding(.top, 10)
        .padding(.bottom, 14)
    }

    @ViewBuilder private var startMessage: some View {
        if model.recalculation != nil {
            HStack(spacing: 8) {
                ProgressView()
                Text("Updating routes…")
            }
            .font(.footnote)
        } else {
            startStatusMessage
        }
    }

    @ViewBuilder private var startStatusMessage: some View {
        switch model.startStatus {
        case .checking:
            HStack(spacing: 8) {
                ProgressView()
                Text("Checking your position…")
            }
            .font(.footnote)
        case .blocked(let reason):
            Label(reason, systemImage: "location.slash")
                .font(.footnote)
                .foregroundStyle(RideTheme.warning)
                .accessibilityIdentifier("startBlocked")
            if model.locationAccessProblem() != nil, model.locationSettingsUseful,
               let settings = URL(string: UIApplication.openSettingsURLString) {
                Button("Open Settings") { openURL(settings) }
            }
            if !model.previewExpired {
                Button("Recalculate") { model.recalculatePreview() }.frame(minHeight: 44)
            }
        case .idle:
            if model.previewExpired {
                Label("This route is more than two minutes old.", systemImage: "clock.badge.exclamationmark")
                    .font(.footnote)
                    .foregroundStyle(RideTheme.warning)
            }
        }
    }

}

private struct PreRideReady: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var expanded = false

    var body: some View {
        Section {
            VStack(alignment: .leading, spacing: 8) {
                Button {
                    withAnimation(reduceMotion ? nil : .snappy(duration: 0.25)) { expanded.toggle() }
                } label: {
                    HStack {
                        Label("Pre-Ride Ready", systemImage: "checklist").font(.headline)
                        Spacer()
                        Image(systemName: expanded ? "chevron.up" : "chevron.down")
                            .accessibilityHidden(true)
                    }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityValue(expanded ? "Expanded" : "Collapsed")
                .accessibilityHint("Shows or hides readiness details")
                .accessibilityIdentifier("rideReadinessButton")

                Text("Check while parked. You can start without the bike or audio.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)

                if expanded {
                    ReadyStatusRow(title: "Route", detail: routeDetail,
                                    systemImage: "point.topleft.down.curvedto.point.bottomright.up",
                                    tint: routeReady ? RideTheme.cobalt : RideTheme.warning)
                        .accessibilityIdentifier("readyRouteStatus")
                    ReadyStatusRow(title: "Position", detail: positionDetail, systemImage: "location", tint: .secondary)
                        .accessibilityIdentifier("readyPositionStatus")
                    ReadyStatusRow(title: "Bike", detail: LinkStatusRow.text(model.bike.state), systemImage: BikeSymbol.outline,
                                    tint: model.bike.state.isReady ? RideTheme.good : RideTheme.warning)
                        .accessibilityIdentifier("readyBikeStatus")
                    ReadyStatusRow(title: "Helmet audio", detail: audioDetail, systemImage: "headphones",
                                    tint: model.voiceEnabled && model.voice.holdReason == nil ? RideTheme.cobalt : .secondary)
                        .accessibilityIdentifier("readyAudioStatus")
                } else {
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), alignment: .leading),
                                             count: dynamicTypeSize.isAccessibilitySize ? 1 : 2),
                              alignment: .leading, spacing: 8) {
                        ReadyIndicator(title: "Route", status: routeStatus, detail: routeDetail,
                                       symbol: routeReady ? "checkmark.circle.fill" : "exclamationmark.triangle.fill",
                                       tint: routeReady ? RideTheme.cobalt : RideTheme.warning, identifier: "readyRouteStatus")
                        ReadyIndicator(title: "Position", status: positionStatus, detail: positionDetail,
                                       symbol: "location.circle", tint: .secondary, identifier: "readyPositionStatus")
                        ReadyIndicator(title: "Bike", status: bikeStatus, detail: LinkStatusRow.text(model.bike.state),
                                       symbol: model.bike.state.isReady ? "checkmark.circle.fill" : "exclamationmark.triangle",
                                       tint: model.bike.state.isReady ? RideTheme.good : RideTheme.warning, identifier: "readyBikeStatus")
                        ReadyIndicator(title: "Audio", status: audioStatus, detail: audioDetail,
                                       symbol: model.voiceEnabled && model.voice.holdReason == nil ? "speaker.wave.2" : "speaker.slash",
                                       tint: model.voiceEnabled && model.voice.holdReason == nil ? RideTheme.cobalt : .secondary,
                                       identifier: "readyAudioStatus")
                    }
                }
            }
        }
    }

    private var selectedRoute: RouteOption? {
        model.routeOptions.first { $0.id == model.selectedRouteID }
    }

    private var routeReady: Bool { !model.previewExpired && selectedRoute != nil }

    private var routeStatus: String {
        if model.previewExpired { return "Expired" }
        return selectedRoute == nil ? "None" : "Selected"
    }

    private var positionStatus: String {
        if model.mode == .simulation { return "Simulated" }
        if model.startStatus == .checking { return "Checking" }
        if case .blocked = model.startStatus { return "Check" }
        return model.lastFixTime == nil ? "Waiting" : "Last known"
    }

    private var bikeStatus: String {
        switch model.bike.state {
        case .unavailable(.unauthorized): "Permission off"
        case .unavailable(.poweredOff): "Bluetooth off"
        case .unavailable: "Unavailable"
        case .idle: "Disconnected"
        case .scanning: "Scanning"
        case .connecting: "Connecting"
        case .discovering: "Checking"
        case .ready: "Connected"
        case .reconnecting: "Reconnecting"
        case .failed: "Failed"
        case .needsCode, .checkingCode: "Needs a code"
        case .needsModel: "Which model?"
        }
    }

    private var audioStatus: String {
        if !model.voiceEnabled { return "Off" }
        return model.voice.holdReason == nil ? "On" : "Paused"
    }

    private var routeDetail: String {
        if model.previewExpired { return "Expired. Recalculate before starting." }
        guard let route = selectedRoute else { return "No route selected." }
        let name = route.name.isEmpty ? "Selected route" : route.name
        return "\(name) · \(Format.distance(route.distanceMetres)) · \(Format.duration(route.expectedSeconds)), estimated"
    }

    private var positionDetail: String {
        if model.mode == .simulation { return "Simulated position. Start does not check GPS." }
        if model.startStatus == .checking { return "Checking your current position against the route start…" }
        if case .blocked(let reason) = model.startStatus { return reason }
        guard let measured = model.lastFixTime else {
            return "Waiting for GPS. Start checks that you are at the beginning of the route."
        }
        let time = measured.formatted(date: .abbreviated, time: .standard)
        return "Last found \(time). Start checks that you are at the beginning of the route."
    }

    private var audioDetail: String {
        let state = model.voiceEnabled ? "Spoken directions on" : "Spoken directions off"
        let reason = model.voice.holdReason.map { " \($0)" } ?? ""
        return "\(state) · Output: \(model.voice.outputName).\(reason)"
    }
}

private struct ReadyIndicator: View {
    let title: String
    let status: String
    let detail: String
    let symbol: String
    let tint: Color
    let identifier: String

    var body: some View {
        Label {
            Text("\(title): \(status)")
        } icon: {
            Image(systemName: symbol).foregroundStyle(tint)
        }
        .font(.caption)
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(title): \(detail)")
        .accessibilityValue(status)
        .accessibilityIdentifier(identifier)
    }
}

private struct ReadyStatusRow: View {
    let title: String
    let detail: String
    let systemImage: String
    let tint: Color

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: systemImage)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(tint)
                .frame(minWidth: 32, minHeight: 32)
                .background(tint.opacity(0.15), in: RoundedRectangle(cornerRadius: 8))
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(.subheadline.weight(.semibold))
                Text(detail).font(.footnote).foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
    }
}

private struct Tag: View {
    let text: String
    let tint: Color

    var body: some View {
        Text(text)
            .font(.caption.weight(.semibold))
            .lineLimit(1)
            .padding(.horizontal, 8)
            .padding(.vertical, 2)
            .background(tint.opacity(0.15), in: Capsule())
            .foregroundStyle(tint)
    }
}

/// Large next-turn display: arrow, distance, road, arrival time. No arrow is
/// drawn unless ride health says guidance is current.
struct TurnCard: View {
    let snapshot: NavigationSnapshot?
    var eligible = true

    /// A step of a route that is not being ridden, shown the way a turn is.
    init(snapshot: NavigationSnapshot?, eligible: Bool = true, rehearsal: GuidanceStep? = nil) {
        self.snapshot = rehearsal.map {
            NavigationSnapshot(session: SessionID(), generation: RouteGeneration(0),
                               observedAt: MonotonicInstant(offset: .zero), state: .active, step: $0)
        } ?? snapshot
        self.eligible = eligible
    }

    var body: some View {
        HStack(spacing: 16) {
            Image(systemName: eligible || snapshot?.state == .arrived
                  ? Self.symbol(for: snapshot?.state == .arrived ? .arrival : snapshot?.step?.maneuver)
                  : "exclamationmark.triangle")
                .font(.system(size: 56, weight: .bold))
                .contentTransition(.symbolEffect(.replace))
                .frame(width: 72)
                .foregroundStyle(.tint)
            VStack(alignment: .leading, spacing: 4) {
                Text(headline)
                    .font(.system(.largeTitle, design: .rounded).weight(.bold))
                    .monospacedDigit()
                    .contentTransition(.numericText())
                    .minimumScaleFactor(0.6)
                    .lineLimit(1)
                if eligible, snapshot?.state == .active, let road = snapshot?.step?.roadText {
                    Text(road).font(.headline).lineLimit(2)
                }
                if let tripSummary {
                    Text(tripSummary)
                        .font(.subheadline)
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 8)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("currentTurn")
    }

    private var tripSummary: String? {
        guard eligible, let snapshot, snapshot.state == .active else { return nil }
        let eta = snapshot.destinationETA ?? snapshot.remainingSeconds.map {
            Date().addingTimeInterval(TimeInterval($0))
        }
        var parts: [String] = []
        if let eta { parts.append("Arrive \(eta.formatted(date: .omitted, time: .shortened))") }
        if let metres = snapshot.remainingMetres { parts.append(Format.distance(Double(metres))) }
        if let seconds = snapshot.remainingSeconds { parts.append(Format.duration(Double(seconds))) }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private var headline: String {
        guard let snapshot else { return "Starting…" }
        if !eligible, snapshot.state == .active { return "Paused" }
        switch snapshot.state {
        case .arrived: return "Arrived"
        case .active:
            guard let step = snapshot.step else { return "Follow the route" }
            return Format.distance(Double(step.distanceMetres))
        case .rerouting: return "Rerouting…"
        case .noLocation: return "Waiting for GPS"
        default: return "Follow the route"
        }
    }

    static func symbol(for maneuver: Maneuver?) -> String {
        switch maneuver {
        case .turnLeft, .sharpLeft: "arrow.turn.up.left"
        case .turnRight, .sharpRight: "arrow.turn.up.right"
        case .slightLeft, .keepLeft, .forkLeft, .rampLeft: "arrow.up.left"
        case .slightRight, .keepRight, .forkRight, .rampRight: "arrow.up.right"
        case .uTurnLeft: "arrow.uturn.left"
        case .uTurnRight: "arrow.uturn.right"
        case .merge: "arrow.triangle.merge"
        case .roundaboutClockwise, .roundaboutCounterClockwise: "arrow.triangle.turn.up.right.circle"
        case .ferry, .ferryTrain: "ferry"
        case .arrival: "flag.checkered"
        case .straight: "arrow.up"
        case .unsupported, nil: "location.north.line"
        }
    }
}

/// What the app asked the dashboard to show and what the Bluetooth link reported,
/// in one line. Only the rider can confirm what the dashboard actually displays.
struct DashboardIntentView: View {
    let intent: DashboardIntent
    var delivery: DashboardDelivery = .linkDown

    var body: some View {
        Label(Self.text(intent, delivery), systemImage: {
            if intent.isGuidance { return "gauge.with.dots.needle.67percent" }
            return "gauge.with.dots.needle.0percent"
        }())
    }

    static func text(_ intent: DashboardIntent, _ delivery: DashboardDelivery) -> String {
        let status = switch delivery {
        case .linkDown: "bike not connected"
        case .clearPending: "waiting for the bike"
        case .clearTransportAcknowledged: "bike acknowledged"
        case .clearHandedOffWithoutResponse: "sent, not acknowledged"
        case .guidanceSubmitted: "sent"
        case .deliveryUncertain: "delivery uncertain"
        }
        switch intent {
        case .guidance(let fields, _):
            return "Dashboard: \(ClusterIcon.name(fields.icon)) (\(status))"
        case .display(let display):
            return "Dashboard: \(display.name) (\(status))"
        case .clear(let reason):
            return "Dashboard clear requested - \(describe(reason)) (\(status))"
        }
    }

    static func describe(_ reason: ClearReason) -> String {
        switch reason {
        case .noSession: "not navigating"
        case .notGuiding(.rerouting): "finding a new route"
        case .notGuiding(.noLocation): "waiting for GPS"
        case .notGuiding(.failed): "navigation problem"
        case .notGuiding: "waiting for the first position"
        case .noStep: "no current step"
        case .unsupportedManeuver: "turn it can't show"
        case .missingProgress: "distance/ETA unavailable"
        case .stale: "guidance is stale"
        case .invalidValues: "values out of range"
        }
    }
}

struct LinkStatusRow: View {
    let state: BikeLinkState

    var body: some View {
        Label(Self.text(state), systemImage: state.isReady ? "checkmark.circle.fill" : "exclamationmark.triangle")
            .foregroundStyle(state.isReady ? RideTheme.good : RideTheme.warning)
    }

    static func text(_ state: BikeLinkState) -> String {
        switch state {
        case .unavailable(.unauthorized): "Bluetooth permission denied - enable it in Settings"
        case .unavailable(.poweredOff): "Bluetooth is off"
        case .unavailable: "Bluetooth unavailable"
        case .idle: "Bike not connected"
        case .scanning: "Scanning…"
        case .connecting: "Connecting…"
        case .discovering: "Checking cluster…"
        case .needsCode: "Type in the code on the dashboard"
        case .checkingCode: "Waiting for the dashboard…"
        case .needsModel: "Which TVS is this?"
        case .ready: "Bike connected"
        case .reconnecting: "Bike out of reach - reconnects by itself"
        case .failed(.refused(let reason)): reason
        case .failed(.serviceNotFound): "This isn't a dashboard the app knows"
        case .failed(.connectTimeout): "Bike not found - turn the ignition on and stay close to it"
        case .failed(.gaveUp): "The bike didn't answer - tap Connect to try again"
        case .failed(let failure): "Connection failed: \(failure)"
        }
    }
}

/// "--" for what can't be true, from a damaged file for instance: turning that into a whole number would end the app.
enum Format {
    private static let most = 1e9

    static func distance(_ metres: Double) -> String {
        guard abs(metres) < most else { return "--" }
        if metres < 995 { return "\(Int((max(metres, 0) / 10).rounded()) * 10) m" }
        return String(format: "%.1f km", metres / 1_000)
    }

    /// A height or an accuracy, to the metre.
    static func metres(_ metres: Double) -> String { abs(metres) < most ? "\(Int(metres.rounded())) m" : "--" }

    static func duration(_ seconds: Double) -> String {
        guard abs(seconds) < most else { return "--" }
        let minutes = max(1, Int((seconds / 60).rounded()))
        return minutes < 60 ? "\(minutes) min" : "\(minutes / 60) h \(minutes % 60) min"
    }

    /// In thousands, as the list of packs counts them. "1.0 GB" rather than "1000 MB".
    static func bytes(_ bytes: Int64) -> String {
        switch bytes {
        case ..<0: "--"
        case 0: "0 MB"
        case ..<999_500: "\(max(1, Int((Double(bytes) / 1e3).rounded()))) kB"
        case ..<999_500_000: "\(Int((Double(bytes) / 1e6).rounded())) MB"
        default: String(format: "%.1f GB", Double(bytes) / 1e9)
        }
    }

    /// "4:05" or "1:04:05".
    static func clock(_ seconds: Double) -> String {
        guard abs(seconds) < most else { return "--" }
        let total = max(0, Int(seconds))
        return total < 3_600 ? String(format: "%d:%02d", total / 60, total % 60)
            : String(format: "%d:%02d:%02d", total / 3_600, total / 60 % 60, total % 60)
    }
}
