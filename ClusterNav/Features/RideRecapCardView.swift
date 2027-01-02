import RideCore
import SwiftUI
import UniformTypeIdentifiers

/// What a shared picture of a ride shows. Worked out from the whole ride, except the shape
/// of the route, which can leave out where it began and ended.
struct RideCard: Sendable, Equatable {
    let date: Date
    let distance: String
    let time: String
    let average: String?
    let climb: String?
    /// Each part from 0 to 1 in both directions, north up, in true proportion.
    let shape: [[CGPoint]]
    var canShare: Bool { !shape.isEmpty }

    static let maxShapePoints = 600

    init(_ track: RideTrack, hidingEnds: Bool) {
        date = track.startedAt
        distance = RideRecapGeometry(track: track).distance.map { Format.distance($0) } ?? "--"
        // The phone's clock may have been set back during the ride.
        time = track.endedAt.flatMap { $0 > track.startedAt ? Format.duration($0.timeIntervalSince(track.startedAt)) : nil } ?? "--"
        average = track.speedSummary.averageKmh.map { String(format: "%.0f km/h", $0) }
        let ascents = track.segments.compactMap { segment in
            ElevationProfile(segment.map { ($0.coordinate, $0.reliableAltitude) }, noiseMetres: 10)?.ascent
        }
        climb = ascents.isEmpty ? nil : Format.metres(ascents.reduce(0, +))
        shape = Self.shape((hidingEnds ? track.hidingEnds() : track).segments.map { $0.map(\.coordinate) })
    }

    private static func shape(_ segments: [[Coordinate]]) -> [[CGPoint]] {
        let all = segments.flatMap { $0 }
        guard all.count > 1, let first = all.first else { return [] }
        let shrink = cos(first.latitude * .pi / 180)
        // From the first point, because longitudes jump from 180 to -180 at the date line.
        func x(_ place: Coordinate) -> Double { (place.longitude - first.longitude).remainder(dividingBy: 360) * shrink }
        let xs = all.map(x), ys = all.map(\.latitude)
        let west = xs.min()!, north = ys.max()!
        let width = xs.max()! - west, height = north - ys.min()!
        let size = max(width, height)
        guard size > 0 else { return [] }
        let step = max(1, all.count / maxShapePoints)
        return segments.compactMap { segment in
            guard segment.count > 1 else { return nil }
            return segment.indices.filter { $0 % step == 0 || $0 == segment.count - 1 }.map { i in
                CGPoint(x: (x(segment[i]) - west) / size + (1 - width / size) / 2,
                        y: (north - segment[i].latitude) / size + (1 - height / size) / 2)
            }
        }
    }
}

struct RideRecapCardView: View {
    let card: RideCard
    static let size = CGSize(width: 360, height: 450)

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            VStack(alignment: .leading, spacing: 2) {
                Text(card.date.formatted(date: .complete, time: .omitted)).font(.headline)
                Text("ClusterNav").font(.caption.weight(.semibold)).foregroundStyle(.white.opacity(0.6))
            }
            GeometryReader { geometry in
                let side = min(geometry.size.width, geometry.size.height)
                let line = path(side: side, offset: CGPoint(x: (geometry.size.width - side) / 2,
                                                           y: (geometry.size.height - side) / 2))
                line.stroke(Color.cyan.opacity(0.25), style: StrokeStyle(lineWidth: 11, lineCap: .round, lineJoin: .round))
                line.stroke(Color.cyan, style: StrokeStyle(lineWidth: 4, lineCap: .round, lineJoin: .round))
            }
            .padding(8)
            Grid(alignment: .leading, horizontalSpacing: 24, verticalSpacing: 10) {
                GridRow {
                    stat("Distance", card.distance)
                    stat("Time", card.time)
                }
                GridRow {
                    if let average = card.average { stat("Average", average) }
                    if let climb = card.climb { stat("Climbed", climb) }
                }
            }
        }
        .padding(22)
        .frame(width: Self.size.width, height: Self.size.height)
        .foregroundStyle(.white)
        .background(LinearGradient(colors: [Color(red: 0.07, green: 0.13, blue: 0.27), Color(red: 0.02, green: 0.03, blue: 0.07)],
                                   startPoint: .topLeading, endPoint: .bottomTrailing))
    }

    private func path(side: CGFloat, offset: CGPoint) -> Path {
        Path { path in
            for part in card.shape {
                path.addLines(part.map { CGPoint(x: offset.x + $0.x * side, y: offset.y + $0.y * side) })
            }
        }
    }

    private func stat(_ title: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(title).font(.caption.weight(.medium)).foregroundStyle(.white.opacity(0.6))
            Text(value).font(.system(.title2, design: .rounded).weight(.bold)).monospacedDigit().lineLimit(1).minimumScaleFactor(0.6)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @MainActor
    static func picture(_ card: RideCard, encode: @escaping @Sendable (UIImage) -> Data? = { $0.pngData() }) async -> Data? {
        await renderedPicture(card, encode: encode)?.data
    }

    @MainActor
    static func renderedPicture(_ card: RideCard, encode: @escaping @Sendable (UIImage) -> Data? = { $0.pngData() }) async -> (data: Data, image: UIImage)? {
        let renderer = ImageRenderer(content: RideRecapCardView(card: card).environment(\.dynamicTypeSize, .large))
        renderer.scale = 3
        guard let image = renderer.uiImage else { return nil }
        guard let data = await Task.detached(priority: .userInitiated, operation: { encode(image) }).value else { return nil }
        return (data, image)
    }
}

struct RideCardPicture: Transferable {
    let data: Data

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: .png) { $0.data }.suggestedFileName("Ride.png")
    }
}

/// Shows exactly the picture that will be shared.
struct RideRecapCardSheet: View {
    @Environment(\.dismiss) private var dismiss
    let track: RideTrack
    @State private var hideEnds = true
    @State private var ready: (hidesEnds: Bool, card: RideCard, picture: (data: Data, image: UIImage)?)?
    @State private var width = RideRecapCardView.size.width
    @State private var attempt = 0

    private struct RenderKey: Equatable {
        let hidesEnds: Bool
        let attempt: Int
    }

    var body: some View {
        let scale = min(width / RideRecapCardView.size.width, 1)
        let height = RideRecapCardView.size.height * scale
        NavigationStack {
            ScrollView {
                VStack(spacing: 20) {
                    if let ready {
                        RideRecapCardView(card: ready.card)
                            .environment(\.dynamicTypeSize, .large)
                            .clipShape(RoundedRectangle(cornerRadius: 26, style: .continuous))
                            .scaleEffect(scale)
                            .frame(width: RideRecapCardView.size.width * scale, height: height)
                            .opacity(ready.hidesEnds == hideEnds ? 1 : 0.4)
                            .overlay { if ready.hidesEnds != hideEnds { ProgressView() } }
                            .accessibilityElement(children: .combine)
                            .accessibilityIdentifier("rideCard")
                        if ready.card.shape.isEmpty {
                            Text(ready.hidesEnds ? "The ride is too short to show without its start and end."
                                 : "There is no route to show.").font(.footnote).foregroundStyle(.secondary)
                        }
                    } else {
                        ProgressView().frame(height: height)
                    }
                    Toggle("Hide the start and end", isOn: $hideEnds)
                        .accessibilityIdentifier("hideCardEndsToggle")
                    Text(hideEnds
                         ? "The outline hides the ends; the date and totals still describe the whole ride. Someone familiar with the area may recognise it. Hidden ends do not make it anonymous."
                         : "The picture includes the whole route outline, date and totals, without a map or place names. Someone familiar with the area may recognise it.")
                        .font(.footnote).foregroundStyle(.secondary)
                    if let ready, ready.hidesEnds == hideEnds {
                        if let picture = ready.picture {
                            ShareLink(item: RideCardPicture(data: picture.data),
                                      preview: SharePreview("Ride", image: Image(uiImage: picture.image))) {
                                Label("Share picture", systemImage: "square.and.arrow.up")
                            }
                            .buttonStyle(PrimaryButtonStyle())
                            .disabled(!ready.card.canShare)
                            .accessibilityIdentifier("shareCardButton")
                        } else {
                            Label("The picture couldn't be made.", systemImage: "exclamationmark.triangle")
                                .font(.footnote).foregroundStyle(RideTheme.warning)
                            Button("Try again") { self.ready = nil; attempt += 1 }
                                .accessibilityIdentifier("retryCardButton")
                        }
                    }
                }
                .frame(maxWidth: .infinity)
                .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
                .padding(20)
            }
            .background(RideBackdrop())
            .task(id: RenderKey(hidesEnds: hideEnds, attempt: attempt)) {
                let hidesEnds = hideEnds
                let card = await Task.detached(priority: .userInitiated) { [track] in RideCard(track, hidingEnds: hidesEnds) }.value
                guard !Task.isCancelled else { return }
                let picture = await RideRecapCardView.renderedPicture(card)
                guard !Task.isCancelled else { return }
                ready = (hidesEnds, card, picture)
            }
            .navigationTitle("Share as a picture")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .tint(RideTheme.cobalt)
    }
}
