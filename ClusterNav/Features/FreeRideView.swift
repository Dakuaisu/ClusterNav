import RideCore
import SwiftUI

/// Riding without a destination: speed, time, distance, the map and the group.
struct FreeRideView: View {
    @Environment(AppModel.self) private var model
    @State private var confirmingEnd = false
    @State private var showingSettings = false
    @State private var cardHeight: CGFloat = 0
    @State private var controlsRow: CGFloat = 48
    @Binding var coveredTop: CGFloat
    @Binding var coveredBottom: CGFloat

    private static let tint = Color.black.opacity(0.64)
    private static let shape = RoundedRectangle(cornerRadius: 30, style: .continuous)

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            VStack(spacing: 10) {
                speed(at: context.date)
                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { coveredTop = $0 }
                Spacer(minLength: 0)
                MapControls(rowHeight: $controlsRow)
                card(at: context.date)
                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { cardHeight = $0 }
                    .onChange(of: cardHeight + controlsRow + 10, initial: true) { _, covered in coveredBottom = covered }
            }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 10)
        .padding(.bottom, 8)
        .environment(\.colorScheme, .dark)
        .sheet(isPresented: $showingSettings) { RideSettingsView() }
        .confirmationDialog("End this ride?", isPresented: $confirmingEnd, titleVisibility: .visible) {
            Button("End ride", role: .destructive) { model.stopNavigation() }
            Button("Cancel", role: .cancel) {}
        } message: {
            if model.group.isActive { Text("You also leave the group.") }
        }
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
        return HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text(speed ?? "--")
                .font(.system(size: 64, weight: .bold, design: .rounded))
                .monospacedDigit()
                .contentTransition(.numericText())
                .accessibilityLabel(speed.map { "\($0) km/h" } ?? "Speed unavailable")
            Text("km/h").font(.title3.weight(.semibold)).foregroundStyle(.white.opacity(0.85))
                .accessibilityHidden(true)
            Spacer(minLength: 8)
            VStack(alignment: .trailing, spacing: 6) {
                if sample == nil { Label("No GPS", systemImage: "location.slash").foregroundStyle(.orange) }
                Label(model.isRecording ? "Recording" : "Not recording",
                      systemImage: model.isRecording ? "record.circle" : "circle.slash")
                    .foregroundStyle(model.isRecording ? .red : .white.opacity(0.7))
                    .accessibilityIdentifier("freeRideRecording")
                if model.isHot { Label("Phone is hot", systemImage: "thermometer.sun.fill").foregroundStyle(.orange) }
            }
            .font(.subheadline.weight(.semibold))
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 10)
        .glassSurface(Self.shape, tint: Self.tint)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("freeRideSpeed")
    }

    private func card(at date: Date) -> some View {
        VStack(spacing: 14) {
            HStack(spacing: 8) {
                metric("Time", model.freeRide.map { Self.clock(date.timeIntervalSince($0.startedAt)) } ?? "--")
                metric("Distance", Format.distance(model.freeRide?.metres ?? 0))
                metric("Altitude", sample(at: date)?.altitude.map { "\(Int($0.rounded())) m" } ?? "--")
            }
            HStack(spacing: 10) {
                button("gearshape.fill", "Ride settings", .white.opacity(0.16)) { showingSettings = true }
                button("stop.fill", "End ride", Color(red: 0.78, green: 0.13, blue: 0.16)) { confirmingEnd = true }
                    .accessibilityIdentifier("endFreeRideButton")
            }
        }
        .padding(14)
        .glassSurface(Self.shape, tint: Self.tint)
    }

    static func clock(_ seconds: TimeInterval) -> String {
        let total = max(0, Int(seconds))
        return total < 3_600 ? String(format: "%d:%02d", total / 60, total % 60)
            : String(format: "%d:%02d:%02d", total / 3_600, total / 60 % 60, total % 60)
    }

    private func metric(_ title: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).font(.caption.weight(.medium)).foregroundStyle(.white.opacity(0.65))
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
                if model.recordsRides { model.startFreeRide() } else { model.asksAboutFreeRide = true }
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
        content.confirmationDialog(model.recordsRides ? "Ride without a destination?" : "Record this ride?",
                                   isPresented: $model.asksAboutFreeRide, titleVisibility: .visible) {
            if model.recordsRides {
                Button("Start riding") { model.startFreeRide() }
            } else {
                Button("Record GPS track") {
                    model.tracks.setEnabled(true)
                    model.startFreeRide()
                }
                Button("Ride without recording") { model.startFreeRide() }
            }
        } message: {
            if !model.recordsRides {
                Text("Recording saves precise positions, times, speed and altitude on this phone, for this and later rides. Turn it off in History settings.")
            }
        }
    }
}
