import ActivityKit
import RideCore
import SwiftUI

/// Everything shown over the map while riding, or the full cockpit instead of it.
/// Dark in every appearance: glare matters more than matching the system.
struct ActiveRideView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var showingDetails = false
    @State private var opensGroupAfterDetails = false
    @State private var showingSettings = false
    @State private var confirmingEnd = false
    @State private var reportingBlock = false
    /// The controls slide in as the planning panel leaves, so the map is never left bare.
    @State private var arrived = false
    @State private var hudHeight: CGFloat = 0
    @State private var hudContentHeight: CGFloat = 130
    @State private var steadyControls: CGFloat = 48

    let pending: AppModel.PendingDestination
    @Binding var showingCockpit: Bool
    @Binding var coveredTop: CGFloat
    @Binding var coveredBottom: CGFloat

    private static let cardShape = RoundedRectangle(cornerRadius: 30, style: .continuous)

    var body: some View {
        ZStack {
            if showingCockpit {
                cockpit.transition(.opacity.combined(with: .scale(scale: reduceMotion ? 1 : 1.04)))
            } else {
                overMap.transition(.opacity)
            }
        }
        .environment(\.colorScheme, .dark)
        .onAppear { withAnimation(reduceMotion ? nil : RideTheme.motion) { arrived = true } }
        #if os(iOS)
        .statusBarHidden(showingCockpit)
        #endif
        .sheet(isPresented: $showingDetails, onDismiss: {
            if opensGroupAfterDetails {
                opensGroupAfterDetails = false
                model.showingGroup = true
            }
        }) { details }
        .alert("Road blocked ahead?", isPresented: $reportingBlock) {
            Button("Avoid the next 500 m") { model.reportBlockedRoad(metres: 500) }
            Button("Avoid the next 2 km") { model.reportBlockedRoad(metres: 2_000) }
            if !model.blocked.isEmpty { Button("The road is open again") { model.reopenRoads() } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Tries to avoid that road until this ride ends. If no route is found, the current route is kept.")
        }
        .modifier(EndRideQuestion(isPresented: $confirmingEnd))
    }

    // MARK: Over the map

    private var overMap: some View {
        VStack(spacing: dynamicTypeSize >= .accessibility1 ? 4 : 10) {
            turnBanner
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { coveredTop = $0 }
                .offset(y: arrived || reduceMotion ? 0 : -(coveredTop + 90))
                .layoutPriority(1)
            priorityWarning
            Spacer(minLength: 0)
            MapControls(steadyHeight: $steadyControls)
            VStack(spacing: 12) {
                if dynamicTypeSize < .accessibility1 {
                    ScrollView {
                        hud.onGeometryChange(for: CGFloat.self) { $0.size.height } action: { hudContentHeight = $0 }
                    }
                    .scrollBounceBehavior(.basedOnSize)
                    .frame(height: min(hudContentHeight, 220))
                }
                actions
                    .layoutPriority(2)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, dynamicTypeSize >= .accessibility1 ? 8 : 14)
            .glassSurface(Self.cardShape, tint: RideTheme.overMap)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { hudHeight = $0 }
            .onChange(of: hudHeight + steadyControls + 10, initial: true) { _, covered in coveredBottom = covered }
            .offset(y: arrived || reduceMotion ? 0 : coveredBottom + 90)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 10)
        .padding(.bottom, 8)
    }

    private var hud: some View {
        VStack(spacing: 12) {
            rideBackButton
            if priority.routine {
                fasterRouteCard
                trafficCard
                weatherCard()
            }
            metrics(font: .title3)
            statusRow
        }
    }

    private var turnBanner: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .center, spacing: 16) {
                Image(systemName: turnSymbol ?? "exclamationmark.triangle.fill")
                    .font(.system(size: 46, weight: .bold))
                    .foregroundStyle(turnSymbol == nil ? RideTheme.warning : Color.cyan)
                    .contentTransition(reduceMotion ? .identity : .symbolEffect(.replace))
                    .frame(width: 60, height: 60)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    turnHeading
                        .font(.system(dynamicTypeSize >= .accessibility1 ? .title2 : .largeTitle, design: .rounded).weight(.bold))
                        .fixedSize(horizontal: false, vertical: true)
                    turnText(primary: .headline, secondary: .subheadline)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            followingTurn
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(cueDescription)
        .accessibilityIdentifier("currentTurn")
        .overlay(alignment: .topTrailing) { simulationLabel }
        .padding(.horizontal, 16)
        .padding(.vertical, dynamicTypeSize >= .accessibility1 ? 8 : 14)
        .glassSurface(Self.cardShape, tint: RideTheme.overMap)
    }

    // MARK: Cockpit

    private var cockpit: some View {
        GeometryReader { geometry in
            let arrow = dynamicTypeSize >= .accessibility1 ? 54 : min(max(geometry.size.height * 0.24, 80), 200)
            VStack(spacing: 8) {
                simulationLabel.frame(maxWidth: .infinity, alignment: .trailing)
                VStack(spacing: 4) {
                    Image(systemName: turnSymbol ?? "exclamationmark.triangle.fill")
                        .font(.system(size: arrow * 0.86, weight: .heavy))
                        .foregroundStyle(turnSymbol == nil ? RideTheme.warning : Color.cyan)
                        .contentTransition(reduceMotion ? .identity : .symbolEffect(.replace))
                        .frame(height: arrow)
                        .accessibilityHidden(true)
                    turnHeading
                        .font(dynamicTypeSize >= .accessibility1
                              ? .system(.title2, design: .rounded).weight(.bold)
                              : .system(size: geometry.size.height < 620 ? 64 : 84, weight: .bold, design: .rounded))
                        .fixedSize(horizontal: false, vertical: true)
                    turnText(primary: .headline, secondary: .subheadline)
                        .multilineTextAlignment(.center)
                    followingTurn
                }
                .frame(maxWidth: .infinity)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(cueDescription)
                .accessibilityIdentifier("currentTurn")
                priorityWarning
                if dynamicTypeSize >= .accessibility1 {
                    if priority.groupHelp { GroupNews() }
                    ViewThatFits(in: .vertical) {
                        VStack(spacing: 12) {
                            metrics(font: .title3)
                            statusRow
                        }
                        statusRow
                        Color.clear.frame(height: 0)
                    }
                    .padding(.top, 8)
                    Spacer(minLength: 0)
                } else {
                    ScrollView {
                        VStack(spacing: 12) {
                            if let gpsSpeed {
                                Text(gpsSpeed)
                                    .font(.system(.title, design: .rounded).weight(.semibold))
                                    .monospacedDigit()
                                    .accessibilityLabel("GPS speed \(gpsSpeed)")
                            }
                            rideBackButton
                            if priority.routine {
                                fasterRouteCard
                                trafficCard
                                weatherCard()
                            }
                            if priority.groupHelp || priority.routine { GroupNews() }
                            GroupFriends()
                            LinkNotice()
                            metrics(font: .title3)
                            statusRow
                        }
                    }
                    .scrollBounceBehavior(.basedOnSize)
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
        }
        .foregroundStyle(.white)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            actions.padding(.horizontal, 14).padding(.top, 10).padding(.bottom, 18).background(.black)
        }
        .background(Color.black.ignoresSafeArea())
    }

    // MARK: Shared pieces

    private var priority: RideAlertPriority.Selection { RideAlertPriority.forRide(model) }

    @ViewBuilder private var priorityWarning: some View {
        if priority.warning {
            if let bend = model.bend, currentStep != nil {
                let kind = bend.isHairpin ? "Hairpin" : "Sharp bend"
                let direction = bend.isLeft ? "left" : "right"
                let distance = max(10, bend.distanceMetres / 10 * 10)
                Label {
                    Text(dynamicTypeSize >= .accessibility1 ? "\(kind) \(distance) m" : "\(kind) \(direction), \(distance) m")
                } icon: {
                    Image(systemName: bend.isLeft ? "arrow.turn.up.left" : "arrow.turn.up.right")
                        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                }
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.black)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(8)
                    .background(.yellow, in: RoundedRectangle(cornerRadius: 16))
                    .accessibilityLabel("\(kind) \(direction), \(distance) metres")
                    .accessibilityIdentifier("sharpBend")
            }
        } else if priority.routeFailure, model.health.directionEligible {
            Label("Couldn't find a new route. Current route kept.", systemImage: "exclamationmark.triangle.fill")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(RideTheme.warning)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(.black.opacity(0.85), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        }
        if model.crashWatch.incident == nil { RoadAlertBanner() }
    }

    @ViewBuilder private var rideBackButton: some View {
        if model.routeBack != nil {
            Button { model.rideBack() } label: { Label("Ride back the same way", systemImage: "arrow.uturn.backward") }
                .buttonStyle(PrimaryButtonStyle())
                .accessibilityIdentifier("rideBackButton")
        }
    }

    @ViewBuilder private var fasterRouteCard: some View {
        if let offer = model.fasterRoute {
            VStack(alignment: .leading, spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Label("Faster route, saves ~\(offer.minutes) min", systemImage: "arrow.triangle.branch")
                        .font(.headline)
                    if let detail = Self.detail(offer.option) {
                        Text(detail).font(.subheadline).foregroundStyle(Color.primary.opacity(0.75))
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if model.switchesToFasterRoutes {
                        Text("Switching soon, unless you cancel").font(.subheadline.weight(.semibold))
                    }
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("fasterRoute")
                HStack(spacing: 10) {
                    fasterRouteButton(model.switchesToFasterRoutes ? "Cancel" : "Keep mine", fill: Color.primary.opacity(0.16)) { model.declineFasterRoute() }
                        .accessibilityIdentifier("keepRouteButton")
                    fasterRouteButton(model.switchesToFasterRoutes ? "Switch now" : "Switch", fill: RideTheme.cobalt, text: RideTheme.onCobalt) { model.takeFasterRoute() }
                        .disabled(!model.health.directionEligible)
                        .accessibilityIdentifier("switchRouteButton")
                }
                .buttonStyle(PressStyle())
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    @ViewBuilder private var trafficCard: some View {
        if let minutes = model.trafficDelay {
            HStack(spacing: 8) {
                Label("Traffic ahead, +\(minutes) min", systemImage: "car.2.fill").font(.headline).foregroundStyle(RideTheme.warning)
                    .accessibilityIdentifier("trafficDelay")
                Spacer(minLength: 0)
                Button { model.dismissTrafficDelay() } label: {
                    Image(systemName: "xmark").frame(width: 60, height: 60).contentShape(Rectangle())
                }
                .accessibilityLabel("Dismiss")
            }
        }
    }

    @ViewBuilder private func weatherCard(linksToSource: Bool = false) -> some View {
        if !model.weather.forecasts.isEmpty {
            VStack(alignment: .leading, spacing: 6) {
                Label("Weather along the route", systemImage: "cloud.sun.fill").font(.headline)
                WeatherForecastChips(forecasts: model.weather.forecasts, identifier: "weatherRide")
                WeatherAttribution(identifier: "weatherRideAttribution", linksToSource: linksToSource)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityIdentifier("weatherRideCard")
        } else if model.weather.isUnavailable {
            Label("Weather is unavailable right now.", systemImage: "cloud.slash")
                .font(.subheadline)
                .accessibilityIdentifier("weatherRideUnavailable")
        }
    }

    private static func detail(_ option: RouteOption) -> String? {
        let parts = [option.name.isEmpty ? nil : "Via \(option.name)", option.hasTolls ? "has tolls" : nil].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: ", ")
    }

    private func fasterRouteButton(_ title: String, fill: Color, text: Color = .primary, perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            Text(title)
                .font(.headline)
                .foregroundStyle(text)
                .frame(minWidth: 60, maxWidth: .infinity, minHeight: 60)
                .background(fill, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                .contentShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
        }
    }

    @ViewBuilder
    private func turnText(primary: Font, secondary: Font) -> some View {
        if !model.health.directionEligible {
            Text(pausedReason).font(secondary).fixedSize(horizontal: false, vertical: true)
        } else if let instruction = turnInstruction {
            Text(instruction).font(primary).fixedSize(horizontal: false, vertical: true)
        }
        if dynamicTypeSize < .accessibility1, let road = currentStep?.roadText, !road.isEmpty {
            Text(road).font(secondary).foregroundStyle(.white.opacity(0.75))
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    @ViewBuilder private var followingTurn: some View {
        if let following = currentStep == nil ? nil : currentSnapshot?.followingStep {
            HStack(alignment: .top, spacing: 8) {
                Image(systemName: TurnCard.symbol(for: following.maneuver))
                    .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                    .foregroundStyle(.cyan)
                if following.distanceMetres >= 20 {
                    Text("Then \(Format.distance(Double(following.distanceMetres)))\(dynamicTypeSize >= .accessibility1 ? "" : " after this turn")")
                        .fixedSize(horizontal: false, vertical: true)
                } else {
                    Text("Then after this turn")
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .font(.subheadline.weight(.semibold))
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 12)
            .padding(.vertical, 5)
            .background(.white.opacity(0.14), in: RoundedRectangle(cornerRadius: 16))
            .padding(.top, 4)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Then \(VoicePromptPlanner.phrase(following, roads: false))")
            .accessibilityIdentifier("followingTurn")
        }
    }

    @ViewBuilder
    private var simulationLabel: some View {
        if model.mode == .simulation {
            Label("Simulation", systemImage: "testtube.2")
                .font(.caption.weight(.bold))
                .foregroundStyle(.white.opacity(0.75))
                .dynamicTypeSize(...DynamicTypeSize.xLarge)
                .accessibilityIdentifier("simulationBadge")
        }
    }

    private func metrics(font: Font) -> some View {
        let layout = dynamicTypeSize >= .xxxLarge
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: 8))
        return layout {
            RideHUDMetric(title: "Arrive", value: arrivalTime, font: font)
            RideHUDMetric(title: "Time left", value: remainingTime, font: font)
            RideHUDMetric(title: "Distance", value: remainingDistance, font: font, numericValue: remainingMetres)
        }
    }

    /// One line for the most important problem; the bike and audio are glyphs beside it.
    private var statusRow: some View {
        HStack(spacing: 8) {
            Button { showingDetails = true } label: {
                HStack(spacing: 8) {
                    Image(systemName: model.health.items.isEmpty ? "checkmark.seal.fill"
                          : RideHealthView.symbol(model.health.primary))
                        .foregroundStyle(RideHealthView.tint(model.health.primary.severity))
                    // The turn banner already gives the reason.
                    Text(model.health.directionEligible ? model.health.primary.message : "Guidance paused")
                        .accessibilityLabel(model.health.primary.message)
                        .fixedSize(horizontal: false, vertical: true)
                        .multilineTextAlignment(.leading)
                    Spacer(minLength: 0)
                    if model.health.items.count > 1 {
                        Text("+\(model.health.items.count - 1)").foregroundStyle(.white.opacity(0.85))
                    }
                }
                .font(.subheadline.weight(.semibold))
                .padding(.horizontal, 14)
                .padding(.vertical, 4)
                .frame(maxWidth: .infinity, minHeight: 60, alignment: .leading)
                .background(Color.white.opacity(0.1), in: RoundedRectangle(cornerRadius: 28, style: .continuous))
                .contentShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
            }
            .accessibilityHint("Opens ride details and recovery actions")
            .accessibilityIdentifier("rideHealth")

            Button { model.selectedTab = .bike } label: {
                statusGlyph(BikeSymbol.filled, tint: model.bike.state.isReady ? RideTheme.good : RideTheme.warning)
            }
            .accessibilityLabel(LinkStatusRow.text(model.bike.state))
            .accessibilityHint("Opens the Bike tab")
            .accessibilityIdentifier("linkStatus")

            Button {
                if audioIsHeld { showingDetails = true } else { model.voiceEnabled.toggle() }
            } label: {
                statusGlyph(!audioReady ? "speaker.slash.fill" : model.voice.isExternalOutput ? "headphones" : "speaker.wave.2.fill",
                            tint: audioReady ? RideTheme.good : RideTheme.warning)
            }
            .accessibilityLabel(audioDescription)
            .accessibilityHint(audioIsHeld ? "Opens ride details and recovery actions"
                               : model.voiceEnabled ? "Turns spoken directions off" : "Turns spoken directions on")
            .accessibilityIdentifier("audioStatus")
        }
        .buttonStyle(PressStyle())
    }

    private func statusGlyph(_ name: String, tint: Color) -> some View {
        Image(systemName: name)
            .font(.headline)
            .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
            .foregroundStyle(tint)
            .frame(width: 60, height: 60)
            .background(tint.opacity(0.16), in: Circle())
            .contentShape(Circle())
    }

    /// Something else silences it, which a tap can't change.
    private var audioIsHeld: Bool { model.voiceEnabled && model.voice.holdReason != nil }
    private var audioReady: Bool { model.voiceEnabled && model.voice.holdReason == nil }

    private var audioDescription: String {
        if !model.voiceEnabled { return "Spoken directions off" }
        if let reason = model.voice.holdReason { return "Audio paused: \(reason)" }
        return "Audio: \(model.voice.outputName)"
    }

    private var actions: some View {
        VStack(spacing: 10) {
            HStack(spacing: 10) {
                action(canRepeat ? "speaker.wave.2.fill" : "speaker.slash.fill", label: "Repeat instruction", short: "Repeat") {
                    model.repeatInstruction()
                }
                .disabled(!canRepeat)
                .accessibilityHint(repeatHint)
                .accessibilityIdentifier("repeatInstructionButton")
                action(showingCockpit ? "map.fill" : "gauge.with.dots.needle.67percent",
                       label: showingCockpit ? "Show map" : "Show cockpit", short: showingCockpit ? "Map" : "Cockpit") { showingCockpit.toggle() }
                    .accessibilityIdentifier("cockpitToggle")
                action("ellipsis", label: "Ride details and controls", short: "Details") { showingDetails = true }
            }
            HStack(spacing: 10) {
                HazardButton()
                action("nosign", label: "Road blocked ahead", short: "Blocked", fill: model.blocked.isEmpty ? .white.opacity(0.16) : RideTheme.warning.opacity(0.5)) {
                    reportingBlock = true
                }
                .disabled(!model.canReportBlockedRoad)
                .accessibilityIdentifier("roadBlockedButton")
                action("stop.fill", label: "End ride", short: "End ride", fill: RideTheme.red) { confirmingEnd = true }
                    .accessibilityIdentifier("stopButton")
            }
        }
        .foregroundStyle(.white)
        .buttonStyle(PressStyle())
    }

    private func action(_ symbol: String, label: String, short: String, fill: Color = .white.opacity(0.16),
                         perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            VStack(spacing: 2) {
                Image(systemName: symbol)
                    .font(.title2.weight(.semibold))
                    .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                    .contentTransition(reduceMotion ? .identity : .symbolEffect(.replace))
                if dynamicTypeSize < .accessibility1 { Text(short).font(.caption2.weight(.semibold)) }
            }
                .frame(minWidth: 60, maxWidth: .infinity, minHeight: 60)
                .background(fill, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                .contentShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
        }
        .accessibilityLabel(label)
    }

    private var details: some View {
        NavigationStack {
            List {
                Group {
                    Section("Ride status") {
                        Text("To \(destinationTitle)")
                        RideHealthView(health: model.health) {
                            showingDetails = false
                            model.selectedTab = .bike
                        }
                        if !model.hasArrived { dashboardStatus }
                        if !ActivityAuthorizationInfo().areActivitiesEnabled {
                            Text("Live Activities are off for ClusterNav, so the Lock Screen shows no directions.")
                                .font(.footnote).foregroundStyle(.secondary)
                        }
                        if let ride = model.ride, ride.phase == .toStop {
                            Text("Then \((ride.itinerary.stops.dropFirst() + [ride.itinerary.final]).map { $0.label.isEmpty ? "unnamed place" : $0.label }.joined(separator: ", "))")
                        }
                    }

                    if dynamicTypeSize >= .accessibility1 {
                        Section {
                            rideBackButton
                            Button(model.voiceEnabled ? "Mute spoken directions" : "Unmute spoken directions",
                                   systemImage: model.voiceEnabled ? "speaker.wave.2.fill" : "speaker.slash.fill") {
                                model.voiceEnabled.toggle()
                            }
                            .accessibilityIdentifier("detailsMuteButton")
                            Button("Open Bike tab", systemImage: BikeSymbol.filled) {
                                showingDetails = false
                                model.selectedTab = .bike
                            }
                        }
                        if let road = currentStep?.roadText, !road.isEmpty {
                            Section("Current road") { Text(road) }
                        }
                        Section("Trip estimates") { metrics(font: .title3) }
                        if model.group.isActive {
                            Section("Group ride") {
                                GroupFriends(openGroup: openGroupFromDetails)
                                Button("Open group ride", systemImage: "person.2", action: openGroupFromDetails)
                            }
                        }
                        if priority.routine {
                            Section("Road ahead") {
                                fasterRouteCard
                                trafficCard
                                weatherCard(linksToSource: !model.mayBeMoving)
                            }
                        }
                    }

                    if !model.inbox.waiting.isEmpty {
                        Section {
                            NavigationLink {
                                QueuedDestinationsView()
                            } label: {
                                Label("\(model.inbox.waiting.count) destination\(model.inbox.waiting.count == 1 ? "" : "s") waiting",
                                      systemImage: "tray.full")
                                    .frame(minHeight: 60)
                            }
                            .accessibilityIdentifier("queuedDestinations")
                        }
                    }

                    if model.canSuggestStops {
                        Section {
                            NavigationLink {
                                StopSuggestionsView(onSelection: { showingDetails = false })
                            } label: {
                                Label("Fuel, food or rest ahead", systemImage: "fuelpump.fill")
                                    .frame(minHeight: 60)
                            }
                            .accessibilityIdentifier("findStopsAheadLink")
                        }
                    }

                    if !model.hasArrived, model.mode == .live || model.ride?.phase == .toStop {
                        Section {
                            RouteOperationRow()
                                .frame(maxWidth: .infinity, minHeight: 60, alignment: .leading)
                            if model.ride?.phase == .toStop {
                                Button { model.skipStop() } label: {
                                    Label("Skip the next stop", systemImage: "forward.end")
                                        .frame(maxWidth: .infinity, minHeight: 60, alignment: .leading)
                                        .contentShape(Rectangle())
                                }
                                .accessibilityIdentifier("skipStopButton")
                            }
                        } header: {
                            Text("Controls")
                        } footer: {
                            Text("Use these only while parked, or ask a pillion to.")
                        }
                    }

                    Section {
                        Button("Ride settings", systemImage: "gearshape") { showingSettings = true }
                    }
                }
                .listRowBackground(RideTheme.card)
            }
            .rideListStyle()
            .environment(\.defaultMinListRowHeight, 60)
            .navigationTitle("Ride details")
            .sheet(isPresented: $showingSettings) { RideSettingsView() }
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { showingDetails = false }
                        .frame(minWidth: 60, minHeight: 60)
                }
            }
        }
    }

    private func openGroupFromDetails() {
        opensGroupAfterDetails = true
        showingDetails = false
    }

    @ViewBuilder
    private var dashboardStatus: some View {
        if currentStep != nil {
            DashboardIntentView(intent: model.intent, delivery: model.dashboardDelivery)
        } else if case .clear = model.intent {
            DashboardIntentView(intent: model.intent, delivery: model.dashboardDelivery)
        } else {
            Label("Dashboard guidance paused", systemImage: "gauge.with.dots.needle.0percent")
        }
    }

    private var destinationTitle: String {
        pending.label.isEmpty
            ? String(format: "%.5f, %.5f", pending.coordinate.latitude, pending.coordinate.longitude)
            : pending.label
    }

    private var canRepeat: Bool {
        model.voiceEnabled && model.health.directionEligible
    }

    private var repeatHint: String {
        if !model.voiceEnabled { return "Turn on spoken directions in Ride settings." }
        if !model.health.directionEligible { return "Available when guidance is current." }
        return "Repeats the current spoken direction."
    }

    /// Never derive a maneuver from a snapshot that health has paused.
    private var currentSnapshot: NavigationSnapshot? {
        guard model.health.directionEligible, let snapshot = model.guidance,
              snapshot.state == .active || snapshot.state == .arrived else { return nil }
        return snapshot
    }

    private var currentStep: GuidanceStep? {
        guard let snapshot = currentSnapshot, snapshot.state == .active,
              let step = snapshot.step, step.maneuver != .unsupported, step.distanceMetres >= 0 else { return nil }
        return step
    }

    private var approach: RouteApproach? { model.health.directionEligible ? model.currentApproach : nil }

    private var pausedReason: String {
        model.health.items.first(where: { $0.kind == .position })?.message ?? model.health.primary.message
    }

    private var cueDescription: String {
        guard model.health.directionEligible else { return "Guidance paused. \(pausedReason)" }
        if let approach { return "\(Format.distance(approach.metres)) \(approach.compass) to your route." }
        guard let step = currentStep else { return turnTitle }
        return Self.spokenCue(step, following: currentSnapshot?.followingStep)
    }

    static func spokenCue(_ step: GuidanceStep, following: GuidanceStep?) -> String {
        let phrase = VoicePromptPlanner.phrase(step, roads: false)
        var cue = "\(phrase.prefix(1).uppercased() + phrase.dropFirst()) in \(spokenDistance(step.distanceMetres))."
        if let road = step.roadText, !road.isEmpty { cue += " \(road)." }
        if let following {
            let distance = following.distanceMetres >= 20 ? " \(spokenDistance(following.distanceMetres))" : ""
            cue += " Then \(VoicePromptPlanner.phrase(following, roads: false))\(distance) after this turn."
        }
        return cue
    }

    private static func spokenDistance(_ metres: Int) -> String {
        Format.distance(Double(metres))
            .replacingOccurrences(of: " km", with: " kilometres")
            .replacingOccurrences(of: " m", with: " metres")
    }

    private var turnSymbol: String? {
        if approach != nil { return "point.bottomleft.forward.to.point.topright.scurvepath.fill" }
        guard let snapshot = currentSnapshot else { return nil }
        if snapshot.state == .arrived { return TurnCard.symbol(for: .arrival) }
        return currentStep.map { TurnCard.symbol(for: $0.maneuver) }
    }

    private var turnHeading: some View {
        Group {
            if let step = currentStep {
                Text(Format.distance(Double(step.distanceMetres)))
                    .monospacedDigit()
            } else {
                Text(turnTitle)
            }
        }
        .transaction { transaction in
            if reduceMotion || currentStep == nil {
                transaction.animation = nil
                transaction.disablesAnimations = true
            }
        }
    }

    private var turnTitle: String {
        if let approach { return Format.distance(approach.metres) }
        guard let snapshot = currentSnapshot else {
            return model.health.directionEligible ? "Waiting for guidance" : "Guidance paused"
        }
        if snapshot.state == .arrived { return "Arrived" }
        guard let step = currentStep else { return "Waiting for a maneuver" }
        return Format.distance(Double(step.distanceMetres))
    }

    private var turnInstruction: String? {
        if let approach { return "\(approach.compass.prefix(1).uppercased() + approach.compass.dropFirst()) to your route" }
        guard let step = currentStep else { return nil }
        let phrase = VoicePromptPlanner.phrase(step, roads: false)
        return phrase.prefix(1).uppercased() + phrase.dropFirst()
    }

    private var arrivalTime: String {
        guard let snapshot = currentSnapshot else { return "--" }
        let fallback = snapshot.remainingSeconds.flatMap { seconds in
            seconds >= 0 ? Date().addingTimeInterval(TimeInterval(seconds)) : nil
        }
        guard let eta = snapshot.destinationETA ?? fallback,
              eta.timeIntervalSinceReferenceDate.isFinite else { return "--" }
        return "~" + eta.formatted(date: .omitted, time: .shortened)
    }

    private var remainingTime: String {
        guard let seconds = currentSnapshot?.remainingSeconds, seconds >= 0 else { return "--" }
        return "~" + Format.duration(Double(seconds))
    }

    private var remainingDistance: String {
        guard let metres = remainingMetres else { return "--" }
        return "~" + Format.distance(Double(metres))
    }

    private var remainingMetres: Int? {
        guard let metres = currentSnapshot?.remainingMetres, metres >= 0 else { return nil }
        return metres
    }

    /// Nil rather than a guess when there is no current measurement.
    private var gpsSpeed: String? {
        guard model.mode == .live, model.health.directionEligible,
              let fix = model.provider?.lastFix, fix.sample.timestamp == model.lastFixTime,
              let speed = fix.sample.speed, speed.isFinite, speed >= 0,
              (speed * 3.6).isFinite else { return nil }
        let age = Date().timeIntervalSince(fix.sample.timestamp)
        guard age >= -LocationAdmission.futureTolerance,
              age < RideHealthEvaluator.maxMeasurementAge.seconds else { return nil }
        return String(format: "%.0f km/h", speed * 3.6)
    }
}

private struct RideHUDMetric: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let title: String
    let value: String
    let font: Font
    var numericValue: Int? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).font(.caption.weight(.medium)).foregroundStyle(Color.primary.opacity(0.85))
            if let numericValue {
                valueText
                    .contentTransition(.numericText(value: Double(numericValue)))
                    .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: numericValue)
            } else {
                valueText
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(title)
        .accessibilityValue(value == "--" ? "Unavailable" : "Estimated \(value.replacingOccurrences(of: "~", with: ""))")
        .transaction { transaction in
            if reduceMotion || numericValue == nil {
                transaction.animation = nil
                transaction.disablesAnimations = true
            }
        }
    }

    private var valueText: some View {
        Text(value)
            .font(font.weight(.bold))
            .fontDesign(.rounded)
            .monospacedDigit()
            .fixedSize(horizontal: false, vertical: true)
    }
}
