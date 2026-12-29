import RideCore
import SwiftUI

/// Riding without a destination: speed, time, distance, the map and the group.
struct FreeRideView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var confirmingEnd = false
    @State private var showingSettings = false
    @State private var cardHeight: CGFloat = 0
    @State private var steadyControls: CGFloat = 48
    @Binding var coveredTop: CGFloat
    @Binding var coveredBottom: CGFloat
    #if DEBUG
    var onControlsEvaluation: (() -> Void)?
    #endif

    private static let shape = RoundedRectangle(cornerRadius: 30, style: .continuous)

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
        .sheet(isPresented: $showingSettings) { RideSettingsView() }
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
        guard model.lastFixTime != nil, let sample = model.provider?.lastFix?.sample,
              abs(date.timeIntervalSince(sample.timestamp)) < RideHealthEvaluator.maxMeasurementAge.seconds else { return nil }
        return sample
    }

    private func speed(at date: Date) -> some View {
        let sample = sample(at: date)
        let speed = sample?.speed.map { String(format: "%.0f", $0 * 3.6) }
        let isLarge = dynamicTypeSize >= .xxxLarge
        let layout = isLarge ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 8))
        return layout {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text(speed ?? "--")
                    .font(.system(size: 64, weight: .bold, design: .rounded))
                    .monospacedDigit()
                    .contentTransition(.numericText())
                    .accessibilityLabel(speed.map { "\($0) km/h" } ?? "Speed unavailable")
                Text("km/h").font(.title3.weight(.semibold)).foregroundStyle(.white.opacity(0.85))
                    .accessibilityHidden(true)
                Spacer(minLength: 8)
            }
            VStack(alignment: isLarge ? .leading : .trailing, spacing: 6) {
                if sample == nil { Label("No GPS", systemImage: "location.slash").foregroundStyle(.orange) }
                Label(model.isRecording ? "Recording" : "Not recording",
                      systemImage: model.isRecording ? "record.circle" : "circle.slash")
                    .foregroundStyle(model.isRecording ? .red : .white.opacity(0.85))
                    .accessibilityIdentifier("freeRideRecording")
                if model.isHot { Label("Phone is hot", systemImage: "thermometer.sun.fill").foregroundStyle(.orange) }
            }
            .font(.subheadline.weight(.semibold))
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 10)
        .glassSurface(Self.shape, tint: RideTheme.overMap)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("freeRideSpeed")
    }

    private func card(at date: Date) -> some View {
        let layout = dynamicTypeSize >= .xxxLarge
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: 8))
        return VStack(spacing: 14) {
            RoadAlertBanner()
            layout {
                metric("Time", model.freeRide.map { Format.clock(date.timeIntervalSince($0.startedAt)) } ?? "--")
                metric("Distance", Format.distance(model.freeRide?.metres ?? 0))
                metric("Altitude", sample(at: date)?.altitude.map(Format.metres) ?? "--")
            }
            HStack(spacing: 10) {
                button("gearshape.fill", "Ride settings", .white.opacity(0.16)) { showingSettings = true }
                button("stop.fill", "End ride", RideTheme.red) { confirmingEnd = true }
                    .accessibilityIdentifier("endFreeRideButton")
            }
            HazardButton()
        }
        .padding(14)
        .glassSurface(Self.shape, tint: RideTheme.overMap)
    }


    private func metric(_ title: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).font(.caption.weight(.medium)).foregroundStyle(.white.opacity(0.85))
            Text(value).font(.system(.title2, design: .rounded).weight(.bold)).monospacedDigit().lineLimit(1).minimumScaleFactor(0.6)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(title)
        .accessibilityValue(value == "--" ? "Unavailable" : value)
    }

    private func button(_ symbol: String, _ label: String, _ fill: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.title2.weight(.semibold))
                .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                .frame(maxWidth: .infinity, minHeight: 60)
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
                Text(message).font(.footnote).foregroundStyle(.orange)
            }
        }
    }
}

/// Asked when nothing would be recorded, and before a widget's link starts anything.
struct FreeRideQuestion: ViewModifier {
    @Environment(AppModel.self) private var model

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
    }
}
