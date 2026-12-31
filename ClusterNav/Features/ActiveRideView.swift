import RideCore
import SwiftUI

/// Everything shown over the map while riding, or the full cockpit instead of it.
/// Dark in every appearance: glare matters more than matching the system.
struct ActiveRideView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var showingDetails = false
    @State private var showingSettings = false
    @State private var confirmingEnd = false
    @State private var reportingBlock = false
    /// The controls slide in as the planning panel leaves, so the map is never left bare.
    @State private var arrived = false
    @State private var hudHeight: CGFloat = 0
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
        .sheet(isPresented: $showingDetails) { details }
        .alert("Road blocked ahead?", isPresented: $reportingBlock) {
            Button("Avoid the next 500 m") { model.reportBlockedRoad(metres: 500) }
            Button("Avoid the next 2 km") { model.reportBlockedRoad(metres: 2_000) }
            if !model.blocked.isEmpty { Button("The road is open again") { model.reopenRoads() } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Finds a way round, and stays off that road until this ride ends.")
        }
        .modifier(EndRideQuestion(isPresented: $confirmingEnd))
    }

    // MARK: Over the map

    private var overMap: some View {
        VStack(spacing: 10) {
            turnBanner
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { coveredTop = $0 }
                .offset(y: arrived || reduceMotion ? 0 : -(coveredTop + 90))
                .layoutPriority(1)
            Spacer(minLength: 0)
            MapControls(steadyHeight: $steadyControls)
            VStack(spacing: 12) {
                ScrollView {
                    hud
                }
                .scrollBounceBehavior(.basedOnSize)
                .fixedSize(horizontal: false, vertical: dynamicTypeSize < .accessibility1)
                actions
            }
            .padding(14)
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
            RoadAlertBanner()
            fasterRouteCard
            trafficCard
            weatherCard
            metrics(font: .title2)
            statusRow
        }
    }

    private var turnBanner: some View {
        HStack(alignment: .center, spacing: 16) {
            Image(systemName: turnSymbol ?? "exclamationmark.triangle.fill")
                .font(.system(size: 46, weight: .bold))
                .foregroundStyle(turnSymbol == nil || model.estimate != nil ? Color.orange : Color.cyan)
                .contentTransition(reduceMotion ? .identity : .symbolEffect(.replace))
                .frame(width: 60, height: 60)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                turnHeading
                    .font(.system(.largeTitle, design: .rounded).weight(.bold))
                    .minimumScaleFactor(0.6)
                    .lineLimit(1)
                turnText(primary: .headline, secondary: .subheadline)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("currentTurn")
        .overlay(alignment: .topTrailing) { simulationLabel }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .glassSurface(Self.cardShape, tint: RideTheme.overMap)
    }

    // MARK: Cockpit

    private var cockpit: some View {
        GeometryReader { geometry in
            let arrow = min(max(min(geometry.size.width * 0.5, geometry.size.height * 0.27), 88), 220)
            ScrollView {
                VStack(spacing: 20) {
                    simulationLabel.frame(maxWidth: .infinity, alignment: .trailing)
                    Spacer(minLength: 0)
                    VStack(spacing: 6) {
                        Image(systemName: turnSymbol ?? "exclamationmark.triangle.fill")
                            .font(.system(size: arrow * 0.86, weight: .heavy))
                            .foregroundStyle(turnSymbol == nil || model.estimate != nil ? Color.orange : Color.cyan)
                            .contentTransition(reduceMotion ? .identity : .symbolEffect(.replace))
                            .frame(height: arrow)
                            .accessibilityHidden(true)
                        turnHeading
                            .font(.system(size: 88, weight: .bold, design: .rounded))
                            .minimumScaleFactor(0.35)
                            .lineLimit(1)
                        turnText(primary: .title.weight(.semibold), secondary: .title3)
                            .multilineTextAlignment(.center)
                    }
                    .frame(maxWidth: .infinity)
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("currentTurn")
                    Spacer(minLength: 0)
                    if let gpsSpeed {
                        Text(gpsSpeed)
                            .font(.system(.title, design: .rounded).weight(.semibold))
                            .monospacedDigit()
                            .accessibilityLabel("GPS speed \(gpsSpeed)")
                    }
                    rideBackButton
                    RoadAlertBanner()
                    fasterRouteCard
                    trafficCard
                    weatherCard
                    GroupStrip()
                    LinkNotice()
                    metrics(font: .title2)
                    statusRow
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 12)
                .frame(minHeight: geometry.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .foregroundStyle(.white)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            actions.padding(.horizontal, 14).padding(.vertical, 10).background(.black)
        }
        .background(Color.black.ignoresSafeArea())
    }

    // MARK: Shared pieces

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
                    Label("Faster route, saves \(offer.minutes) min", systemImage: "arrow.triangle.branch")
                        .font(.headline)
                    if let detail = Self.detail(offer.option) {
                        Text(detail).font(.subheadline).foregroundStyle(.white.opacity(0.75)).lineLimit(2)
                    }
                    if model.switchesToFasterRoutes {
                        Text("Switching soon, unless you cancel").font(.subheadline.weight(.semibold))
                    }
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("fasterRoute")
                HStack(spacing: 10) {
                    fasterRouteButton(model.switchesToFasterRoutes ? "Cancel" : "Keep mine", fill: .white.opacity(0.16)) { model.declineFasterRoute() }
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
                Label("Traffic ahead, +\(minutes) min", systemImage: "car.2.fill").font(.headline).foregroundStyle(.orange)
                    .accessibilityIdentifier("trafficDelay")
                Spacer(minLength: 0)
                Button { model.dismissTrafficDelay() } label: {
                    Image(systemName: "xmark").frame(width: 56, height: 48).contentShape(Rectangle())
                }
                .accessibilityLabel("Dismiss")
            }
        }
    }

    @ViewBuilder private var weatherCard: some View {
        if !model.weather.forecasts.isEmpty {
            VStack(alignment: .leading, spacing: 6) {
                Label("Weather along the route", systemImage: "cloud.sun.fill").font(.headline)
                WeatherForecastChips(forecasts: model.weather.forecasts, identifier: "weatherRide")
                WeatherAttribution(identifier: "weatherRideAttribution")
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

    private func fasterRouteButton(_ title: String, fill: Color, text: Color = .white, perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            Text(title)
                .font(.headline)
                .foregroundStyle(text)
                .frame(maxWidth: .infinity, minHeight: 60)
                .background(fill, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                .contentShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
        }
    }

    @ViewBuilder
    private func turnText(primary: Font, secondary: Font) -> some View {
        if let instruction = turnInstruction {
            Text(instruction).font(primary)
        }
        if model.estimate != nil {
            Text("Estimated, no GPS").font(secondary).foregroundStyle(.orange)
                .accessibilityIdentifier("estimatedLabel")
        }
        if let road = (model.estimate?.step ?? currentStep)?.roadText, !road.isEmpty {
            Text(road).font(secondary).foregroundStyle(.white.opacity(0.75))
        }
        if let bend = model.bend, currentStep != nil {
            Label("\(bend.isHairpin ? "Hairpin" : "Sharp bend") \(bend.isLeft ? "left" : "right"), \(max(10, bend.distanceMetres / 10 * 10)) m",
                  systemImage: bend.isLeft ? "arrow.turn.up.left" : "arrow.turn.up.right")
                .font(secondary.weight(.semibold))
                .foregroundStyle(.black)
                .padding(.horizontal, 12)
                .padding(.vertical, 5)
                .background(.yellow, in: Capsule())
                .padding(.top, 4)
                .accessibilityIdentifier("sharpBend")
        }
        if let following = currentStep == nil ? nil : currentSnapshot?.followingStep {
            HStack(spacing: 8) {
                Text("Then")
                Image(systemName: TurnCard.symbol(for: following.maneuver)).foregroundStyle(.cyan)
                if following.distanceMetres >= 20 { Text("in \(Format.distance(Double(following.distanceMetres)))") }
            }
            .font(secondary.weight(.semibold))
            .padding(.horizontal, 12)
            .padding(.vertical, 5)
            .background(.white.opacity(0.14), in: Capsule())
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
                    Text(model.health.primary.message)
                        .lineLimit(dynamicTypeSize < .xxxLarge ? 2 : 5)
                        .minimumScaleFactor(0.85)
                        .multilineTextAlignment(.leading)
                    Spacer(minLength: 0)
                    if model.health.items.count > 1 {
                        Text("+\(model.health.items.count - 1)").foregroundStyle(.white.opacity(0.85))
                    }
                }
                .font(.subheadline.weight(.semibold))
                .padding(.horizontal, 14)
                .padding(.vertical, 4)
                .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
                .background(Color.white.opacity(0.1), in: RoundedRectangle(cornerRadius: 28, style: .continuous))
                .contentShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
            }
            .accessibilityHint("Opens ride details and recovery actions")
            .accessibilityIdentifier("rideHealth")

            Button { model.selectedTab = .bike } label: {
                statusGlyph(BikeSymbol.filled, tint: model.bike.state.isReady ? .green : .orange)
            }
            .accessibilityLabel(LinkStatusRow.text(model.bike.state))
            .accessibilityHint("Opens the Bike tab")
            .accessibilityIdentifier("linkStatus")

            Button { showingDetails = true } label: {
                statusGlyph(!audioReady ? "speaker.slash.fill" : model.voice.isExternalOutput ? "headphones" : "speaker.wave.2.fill",
                            tint: audioReady ? .green : .orange)
            }
            .accessibilityLabel(audioDescription)
            .accessibilityHint("Opens ride details and recovery actions")
            .accessibilityIdentifier("audioStatus")
        }
        .buttonStyle(PressStyle())
    }

    private func statusGlyph(_ name: String, tint: Color) -> some View {
        Image(systemName: name)
            .font(.headline)
            .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
            .foregroundStyle(tint)
            .frame(width: 56, height: 56)
            .background(tint.opacity(0.16), in: Circle())
            .contentShape(Circle())
    }

    private var audioReady: Bool { model.voiceEnabled && model.voice.holdReason == nil }

    private var audioDescription: String {
        if !model.voiceEnabled { return "Spoken directions off" }
        if let reason = model.voice.holdReason { return "Audio paused: \(reason)" }
        return "Audio: \(model.voice.outputName)"
    }

    private var actions: some View {
        VStack(spacing: 10) {
            HazardButton()
            HStack(spacing: 10) {
                action("ellipsis", label: "Ride details and controls") { showingDetails = true }
                action(showingCockpit ? "map.fill" : "gauge.with.dots.needle.67percent",
                       label: showingCockpit ? "Show map" : "Show cockpit") { showingCockpit.toggle() }
                    .accessibilityIdentifier("cockpitToggle")
                action(canRepeat ? "speaker.wave.2.fill" : "speaker.slash.fill", label: "Repeat instruction") {
                    model.repeatInstruction()
                }
                .disabled(!canRepeat)
                .accessibilityHint(repeatHint)
                .accessibilityIdentifier("repeatInstructionButton")
                action("nosign", label: "Road blocked ahead", fill: model.blocked.isEmpty ? .white.opacity(0.16) : .orange.opacity(0.5)) {
                    reportingBlock = true
                }
                .disabled(!model.canReportBlockedRoad)
                .accessibilityIdentifier("roadBlockedButton")
                action("stop.fill", label: "End ride", fill: RideTheme.red) { confirmingEnd = true }
                    .accessibilityIdentifier("stopButton")
            }
        }
        .foregroundStyle(.white)
        .buttonStyle(PressStyle())
    }

    private func action(_ symbol: String, label: String, fill: Color = .white.opacity(0.16),
                        perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            Image(systemName: symbol)
                .font(.title2.weight(.semibold))
                .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                .contentTransition(reduceMotion ? .identity : .symbolEffect(.replace))
                .frame(maxWidth: .infinity, minHeight: 60)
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
                        RideHealthView(health: model.health)
                        dashboardStatus
                        if let ride = model.ride, ride.phase == .toStop {
                            Text("Then \((ride.itinerary.stops.dropFirst() + [ride.itinerary.final]).map { $0.label.isEmpty ? "unnamed place" : $0.label }.joined(separator: ", "))")
                        }
                    }

                    if !model.inbox.waiting.isEmpty {
                        Section {
                            NavigationLink {
                                QueuedDestinationsView()
                            } label: {
                                Label("\(model.inbox.waiting.count) destination\(model.inbox.waiting.count == 1 ? "" : "s") waiting",
                                      systemImage: "tray.full")
                                    .frame(minHeight: 56)
                            }
                            .accessibilityIdentifier("queuedDestinations")
                        }
                    }

                    if model.canSuggestStops {
                        Section {
                            NavigationLink {
                                StopSuggestionsView()
                            } label: {
                                Label("Fuel, food or rest ahead", systemImage: "fuelpump.fill")
                                    .frame(minHeight: 56)
                            }
                            .accessibilityIdentifier("findStopsAheadLink")
                        }
                    }

                    if model.mode == .live || model.ride?.phase == .toStop {
                        Section {
                            RouteOperationRow()
                                .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
                            if model.ride?.phase == .toStop {
                                Button { model.skipStop() } label: {
                                    Label("Skip the next stop", systemImage: "forward.end")
                                        .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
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
            .environment(\.defaultMinListRowHeight, 56)
            .navigationTitle("Ride details")
            .sheet(isPresented: $showingSettings) { RideSettingsView() }
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { showingDetails = false }
                        .frame(minWidth: 56, minHeight: 56)
                }
            }
        }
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

    /// Never derive a maneuver or estimate from a snapshot that health has paused.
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

    private var approach: RouteApproach? { model.currentApproach }

    private var turnSymbol: String? {
        if let estimate = model.estimate { return TurnCard.symbol(for: estimate.step.maneuver) }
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
                    .contentTransition(.numericText(value: Double(step.distanceMetres)))
                    .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: step.distanceMetres)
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
        if let estimate = model.estimate {
            return estimate.isNear ? "Coming up" : "~\(Format.distance(Double(estimate.step.distanceMetres)))"
        }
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
        guard let step = model.estimate?.step ?? currentStep else { return nil }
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
        return eta.formatted(date: .omitted, time: .shortened)
    }

    private var remainingTime: String {
        guard let seconds = currentSnapshot?.remainingSeconds, seconds >= 0 else { return "--" }
        return Format.duration(Double(seconds))
    }

    private var remainingDistance: String {
        guard let metres = remainingMetres else { return "--" }
        return Format.distance(Double(metres))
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
            Text(title).font(.caption.weight(.medium)).foregroundStyle(.white.opacity(0.85))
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
        .accessibilityValue(value == "--" ? "Unavailable" : value)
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
            .lineLimit(1)
            .minimumScaleFactor(0.6)
    }
}
