import RideCore
import SwiftUI

/// Riding without a destination: speed, time, distance, the map and the group.
struct FreeRideView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var confirmingEnd = false
    @State private var sheet: Sheet?
    @State private var cardHeight: CGFloat = 0
    @State private var steadyControls: CGFloat = 48
    @Binding var coveredTop: CGFloat
    @Binding var coveredBottom: CGFloat
    #if DEBUG
    var onControlsEvaluation: (() -> Void)?
    var opensDetailsOnAppearance = false
    #endif

    private static let shape = RoundedRectangle(cornerRadius: 30, style: .continuous)
    private enum Sheet: String, Identifiable {
        case settings, details
        var id: Self { self }
    }

    var body: some View {
        VStack(spacing: 10) {
            TimelineView(.periodic(from: .now, by: 1)) { context in
                speed(at: context.date)
                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { coveredTop = $0 }
            }
            Spacer(minLength: 0)
            mapControls()
            TimelineView(.periodic(from: .now, by: 1)) { context in
                card(at: context.date)
                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { cardHeight = $0 }
                    .onChange(of: cardHeight + steadyControls + 10, initial: true) { _, covered in coveredBottom = covered }
            }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 10)
        .padding(.bottom, 8)
        .environment(\.colorScheme, .dark)
        #if DEBUG
        .onAppear { if opensDetailsOnAppearance { sheet = .details } }
        #endif
        .sheet(item: $sheet) { page in
            switch page {
            case .settings:
                RideSettingsView()
            case .details:
                NavigationStack {
                    TimelineView(.periodic(from: .now, by: 1)) { context in
                        ScrollView { metrics(at: context.date, overMap: false).padding() }
                            .navigationTitle("Ride details")
                            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { sheet = nil } } }
                    }
                }
            }
        }
        .modifier(EndRideQuestion(isPresented: $confirmingEnd))
    }

    private func mapControls() -> some View {
        #if DEBUG
        onControlsEvaluation?()
        #endif
        return MapControls(steadyHeight: $steadyControls)
    }

    /// Nil rather than an old value.
    private func sample(at date: Date) -> LocationSample? {
        guard let startedAt = model.freeRide?.startedAt, let sample = model.provider?.lastFix?.sample,
              model.lastFixTime == sample.timestamp, sample.timestamp >= startedAt,
              (0...RideHealthEvaluator.maxGuidanceAccuracy).contains(sample.horizontalAccuracy) else { return nil }
        let age = date.timeIntervalSince(sample.timestamp)
        guard age >= -LocationAdmission.futureTolerance, age < RideHealthEvaluator.maxMeasurementAge.seconds else { return nil }
        return sample
    }

    private func speed(at date: Date) -> some View {
        let sample = sample(at: date)
        let speed = sample?.speed.map { String(format: "%.0f", $0 * 3.6) }
        let isLarge = dynamicTypeSize >= .xxxLarge
        let layout = isLarge ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 8))
        return layout {
            VStack(alignment: .leading, spacing: 2) {
                Text("GPS speed").font(.caption.weight(.semibold))
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Text(speed ?? "--")
                        .font(dynamicTypeSize >= .accessibility1
                              ? .system(.largeTitle, design: .rounded).weight(.bold)
                              : .system(size: 64, weight: .bold, design: .rounded))
                        .monospacedDigit()
                        .contentTransition(reduceMotion ? .identity : .numericText())
                        .accessibilityLabel(speed.map { "GPS speed \($0) km/h" } ?? "GPS speed unavailable")
                    Text("km/h").font(.title3.weight(.semibold)).foregroundStyle(.white.opacity(0.85))
                        .accessibilityHidden(true)
                }
                .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            VStack(alignment: isLarge ? .leading : .trailing, spacing: 6) {
                if sample == nil {
                    Label("No GPS", systemImage: "location.slash").foregroundStyle(RideTheme.warning)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Label(recordingStatus, systemImage: model.isRecording ? "record.circle" : "circle.slash")
                    .foregroundStyle(recordingStatus == "Recording" ? .red : .white.opacity(0.85))
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("freeRideRecording")
                if model.isHot { Label("Phone is hot", systemImage: "thermometer.sun.fill").foregroundStyle(RideTheme.warning) }
            }
            .font(.subheadline.weight(.semibold))
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 10)
        .glassSurface(Self.shape, tint: RideTheme.overMap)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("freeRideSpeed")
    }

    private var recordingStatus: String {
        if model.recordsRides && !model.isRecording { return "Recording unavailable" }
        if model.tracks.enabled && (model.tracks.isUnavailable || model.tracks.problem?.contains("couldn't be saved") == true) {
            return "Recording unavailable — GPS track"
        }
        if model.tracks.enabled && model.tracks.problem != nil { return "Recording may be incomplete" }
        return model.isRecording ? "Recording" : "Not recording"
    }

    private func card(at date: Date) -> some View {
        VStack(spacing: 14) {
            if sample(at: date) != nil { RoadAlertBanner() }
            if dynamicTypeSize < .accessibility1 { metrics(at: date) }
            HStack(spacing: 10) {
                HazardButton()
                if dynamicTypeSize >= .accessibility1 {
                    button("ellipsis", "Ride details", .white.opacity(0.16)) { sheet = .details }
                        .accessibilityIdentifier("freeRideDetailsButton")
                }
                button("gearshape.fill", "Ride settings", .white.opacity(0.16)) { sheet = .settings }
                button("stop.fill", "End ride", RideTheme.red) { confirmingEnd = true }
                    .accessibilityIdentifier("endFreeRideButton")
            }
        }
        .padding(14)
        .glassSurface(Self.shape, tint: RideTheme.overMap)
    }

    private func metrics(at date: Date, overMap: Bool = true) -> some View {
        let layout = dynamicTypeSize >= .xxxLarge
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: 8))
        let titleStyle = overMap ? AnyShapeStyle(.white.opacity(0.85)) : AnyShapeStyle(.secondary)
        return layout {
            metric("Time", model.freeRide.map { Format.clock(date.timeIntervalSince($0.startedAt)) } ?? "--", titleStyle: titleStyle)
            metric("Distance", model.freeRide.flatMap { $0.hasUsableFix ? "~" + Format.distance($0.metres) : nil } ?? "--",
                   titleStyle: titleStyle, estimated: true)
            metric("Altitude", sample(at: date)?.altitude.map { "~" + Format.metres($0) } ?? "--",
                   titleStyle: titleStyle, estimated: true)
        }
    }


    private func metric(_ title: String, _ value: String, titleStyle: AnyShapeStyle, estimated: Bool = false) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).font(.caption.weight(.medium)).foregroundStyle(titleStyle)
            Text(value).font(.system(.title2, design: .rounded).weight(.bold)).monospacedDigit()
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(estimated ? "\(title), estimated" : title)
        .accessibilityValue(value == "--" ? "Unavailable" : value.replacingOccurrences(of: "~", with: ""))
        .accessibilityIdentifier("freeRideMetric-\(title)")
    }

    private func button(_ symbol: String, _ label: String, _ fill: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 2) {
                Image(systemName: symbol).font(.title2.weight(.semibold))
                    .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                if dynamicTypeSize < .accessibility1 { Text(label).font(.caption2.weight(.semibold)) }
            }
                .frame(minWidth: 60, maxWidth: .infinity, minHeight: 60)
                .background(fill, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(label)
    }
}

/// Starts a ride without a destination, asking about recording when it is off.
struct FreeRideSection: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Section {
            Button {
                if model.recordsRides { model.startFreeRide() } else { model.askAboutFreeRide() }
            } label: {
                Label {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Just ride").foregroundStyle(Color.primary)
                        Text("No destination: speed, map, group and recording").font(.caption).foregroundStyle(Color.secondary)
                    }
                } icon: {
                    Image(systemName: "road.lanes")
                }
            }
            .accessibilityIdentifier("justRideButton")
            if let message = model.freeRideMessage {
                Text(message).font(.footnote).foregroundStyle(RideTheme.warning)
            }
        }
    }
}

/// Asked when nothing would be recorded, and before a widget's link starts anything.
struct FreeRideQuestion: ViewModifier {
    @Environment(AppModel.self) private var model
    @State private var endedRide = false
    @State private var endMessage = ""
    @State private var canViewRide = false
    @State private var confirmedSaved = false

    func body(content: Content) -> some View {
        @Bindable var model = model
        content.alert(model.recordsRides ? "Ride without a destination?" : "Record this ride?", isPresented: $model.asksAboutFreeRide) {
            if model.recordsRides {
                Button("Start riding") { model.startFreeRide() }
            } else {
                Button("Record GPS track") { model.startFreeRide(recording: true) }
                Button("Ride without recording") { model.startFreeRide() }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            if !model.recordsRides {
                Text("Recording saves precise positions, times, speed and altitude on this phone, for this and later rides. Turn it off in History settings.")
            }
        }
        .onChange(of: model.freeRide?.id) { old, new in
            guard let old, new == nil else { return }
            let summary = model.history.rides.contains { $0.id == old }
            let track = model.tracks.tracks.contains { $0.id == old }
            confirmedSaved = summary && model.history.problem == nil
            canViewRide = confirmedSaved || track || (model.recordsRides && (model.history.problem != nil || model.tracks.problem != nil))
            if confirmedSaved {
                endMessage = "A ride summary was saved on this phone."
            } else if canViewRide {
                endMessage = "Check History for this ride; the recording may be incomplete or still saving."
            } else {
                endMessage = "Ride ended — nothing was saved."
            }
            endedRide = true
        }
        .alert("Ride ended", isPresented: $endedRide) {
            if canViewRide {
                Button(confirmedSaved ? "View saved ride" : "Check History") { model.selectedTab = .history }
            }
            Button("Done", role: .cancel) {}
        } message: {
            Text(endMessage)
        }
    }
}
