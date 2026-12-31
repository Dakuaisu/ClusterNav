import CoreLocation
import MapKit
import RideCore
import SwiftUI

/// What the recap map and summary draw from a track, computed once per render.
struct RideRecapGeometry: Equatable {
    let segments: [[CLLocationCoordinate2D]]
    let drawingSegments: [[CLLocationCoordinate2D]]
    let isolatedPoints: [CLLocationCoordinate2D]
    /// Summed within each segment, never across a gap; nil without two points in a segment.
    let distance: CLLocationDistance?

    init(track: RideTrack) {
        let recorded = track.segments.filter { !$0.isEmpty }
        let segments = recorded.map { segment in
            segment.map { CLLocationCoordinate2D(latitude: $0.coordinate.latitude, longitude: $0.coordinate.longitude) }
        }
        self.segments = segments
        drawingSegments = segments.map(Self.simplified)
        let isolated = segments.enumerated().compactMap { index, segment in
            segment.count == 1 && index != 0 && index != segments.count - 1 ? segment.first : nil
        }
        let endpoints = (segments.first?.count == 1 ? 1 : 0) + (segments.count > 1 && segments.last?.count == 1 ? 1 : 0)
        let limit = 50 - endpoints
        isolatedPoints = isolated.count <= limit ? isolated : (0..<limit).map { isolated[$0 * (isolated.count - 1) / (limit - 1)] }
        let pairs = recorded.flatMap { zip($0, $0.dropFirst()) }
        distance = pairs.isEmpty ? nil
            : pairs.reduce(0) { $0 + $1.0.coordinate.distance(to: $1.1.coordinate) }
    }

    static func == (lhs: RideRecapGeometry, rhs: RideRecapGeometry) -> Bool {
        lhs.distance == rhs.distance && lhs.segments.elementsEqual(rhs.segments) { left, right in
            left.elementsEqual(right) { $0.latitude == $1.latitude && $0.longitude == $1.longitude }
        }
    }

    /// Keeps the largest bends while limiting only the map's drawing geometry.
    private static func simplified(_ coordinates: [CLLocationCoordinate2D]) -> [CLLocationCoordinate2D] {
        guard coordinates.count > 2_000 else { return coordinates }
        let world = MKMapSize.world.width
        var points: [CGPoint] = []
        for coordinate in coordinates {
            let point = MKMapPoint(coordinate)
            var x = point.x
            // Keep consecutive points together across the date line.
            if let previous = points.last { x += ((previous.x - x) / world).rounded() * world }
            points.append(CGPoint(x: x, y: point.y))
        }
        let scale = max(MKMetersPerMapPointAtLatitude(coordinates[coordinates.count / 2].latitude), .leastNonzeroMagnitude)
        var tolerance = 3 / scale
        while true {
            if let indices = keptIndices(points, tolerance: tolerance) { return indices.map { coordinates[$0] } }
            tolerance *= 2
        }
    }

    private static func keptIndices(_ points: [CGPoint], tolerance: Double) -> [Int]? {
        var kept = [Bool](repeating: false, count: points.count)
        kept[0] = true
        kept[points.count - 1] = true
        var count = 2
        var pending = [(0, points.count - 1)]
        while let (first, last) = pending.popLast() {
            guard last > first + 1 else { continue }
            let start = points[first], end = points[last], dx = end.x - start.x, dy = end.y - start.y
            let length = dx * dx + dy * dy
            var farthest: Int?, greatest = tolerance * tolerance
            for index in (first + 1)..<last {
                let point = points[index]
                let fraction = length > 0 ? max(0, min(1, ((point.x - start.x) * dx + (point.y - start.y) * dy) / length)) : 0
                let x = point.x - start.x - fraction * dx, y = point.y - start.y - fraction * dy
                let distance = x * x + y * y
                if distance > greatest { (farthest, greatest) = (index, distance) }
            }
            if let farthest {
                kept[farthest] = true
                count += 1
                if count > 2_000 { return nil }
                pending.append((first, farthest))
                pending.append((farthest, last))
            }
        }
        return kept.indices.filter { kept[$0] }
    }

    var region: MKCoordinateRegion? {
        let coordinates = segments.flatMap { $0 }
        guard let first = coordinates.first else { return nil }
        // East and west of the first point, because longitudes jump from 180 to -180 at the date line.
        var south = first.latitude, north = first.latitude, west = 0.0, east = 0.0
        for coordinate in coordinates {
            let across = (coordinate.longitude - first.longitude).remainder(dividingBy: 360)
            south = min(south, coordinate.latitude)
            north = max(north, coordinate.latitude)
            west = min(west, across)
            east = max(east, across)
        }
        return MKCoordinateRegion(
            center: CLLocationCoordinate2D(latitude: (south + north) / 2,
                                           longitude: (first.longitude + (west + east) / 2).remainder(dividingBy: 360)),
            span: MKCoordinateSpan(latitudeDelta: min(180, max(0.01, (north - south) * 1.4)),
                                   longitudeDelta: min(360, max(0.01, (east - west) * 1.4))))
    }
}

struct RideRecapMap: View {
    let geometry: RideRecapGeometry
    @State private var position: MapCameraPosition = .automatic

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Map(position: $position) {
                ForEach(Array(geometry.drawingSegments.enumerated()), id: \.offset) { _, segment in
                    if segment.count > 1 {
                        MapPolyline(coordinates: segment)
                            .stroke(.white, style: StrokeStyle(lineWidth: 9, lineCap: .round, lineJoin: .round))
                    }
                }
                ForEach(Array(geometry.drawingSegments.enumerated()), id: \.offset) { _, segment in
                    if segment.count > 1 {
                        MapPolyline(coordinates: segment)
                            .stroke(RideTheme.cobalt, style: StrokeStyle(lineWidth: 5, lineCap: .round, lineJoin: .round))
                    }
                }
                ForEach(Array(geometry.isolatedPoints.enumerated()), id: \.offset) { _, point in
                    Annotation("Visible recorded point", coordinate: point) {
                        Circle()
                            .fill(RideTheme.cobalt)
                            .frame(width: 10, height: 10)
                            .overlay(Circle().strokeBorder(.white, lineWidth: 2))
                    }
                    .annotationTitles(.hidden)
                }
                if let first = geometry.segments.first?.first, let last = geometry.segments.last?.last {
                    if pointCount == 1 {
                        Annotation("Only visible recorded point", coordinate: first) {
                            pointBadge("circle.fill")
                        }
                        .annotationTitles(.hidden)
                    } else if first.latitude == last.latitude && first.longitude == last.longitude {
                        Annotation("First and last visible recorded points", coordinate: first) {
                            HStack(spacing: 2) {
                                pointBadge("circle.fill")
                                pointBadge("square.fill")
                            }
                        }
                        .annotationTitles(.hidden)
                    } else {
                        let firstIsWest = first.longitude <= last.longitude
                        Annotation("First visible recorded point", coordinate: first,
                                   anchor: firstIsWest ? .trailing : .leading) {
                            pointMarker("circle.fill", anchorOnTrailingEdge: firstIsWest)
                        }
                        .annotationTitles(.hidden)
                        Annotation("Last visible recorded point", coordinate: last,
                                   anchor: firstIsWest ? .leading : .trailing) {
                            pointMarker("square.fill", anchorOnTrailingEdge: !firstIsWest)
                        }
                        .annotationTitles(.hidden)
                    }
                }
            }
            .mapControls { MapScaleView() }
            .frame(height: 280)
            .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
            .accessibilityLabel("Map of visible recorded GPS segments")
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 12) {
                    summary.fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 8)
                    fitButton.fixedSize(horizontal: true, vertical: false)
                }
                VStack(alignment: .leading, spacing: 4) {
                    summary
                    fitButton
                }
            }
        }
        .onAppear(perform: fitRoute)
        .onChange(of: geometry) { _, _ in
            // A changed preview must not retain a camera centered on hidden points.
            fitRoute()
        }
    }

    private var pointCount: Int {
        geometry.segments.reduce(0) { $0 + $1.count }
    }

    private var summary: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("\(pointCount) visible \(pointCount == 1 ? "point" : "points") · \(geometry.segments.count) \(geometry.segments.count == 1 ? "segment" : "segments")")
            if geometry.segments.count > 1 {
                Text("\(geometry.segments.count - 1) gaps between recorded segments. The lines are not connected across gaps.")
            }
            if pointCount > 1 {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 12) {
                        pointLegend
                    }
                    VStack(alignment: .leading, spacing: 4) {
                        pointLegend
                    }
                }
            }
        }
        .font(.caption)
        .foregroundStyle(.secondary)
    }

    @ViewBuilder private var pointLegend: some View {
        Label("First visible", systemImage: "circle.fill")
        Label("Last visible", systemImage: "square.fill")
    }

    private var fitButton: some View {
        Button(action: fitRoute) {
            Label("Fit route", systemImage: "viewfinder")
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .font(.subheadline.weight(.semibold))
        .foregroundStyle(.tint)
        .buttonStyle(PressStyle())
        .disabled(pointCount == 0)
        .accessibilityHint("Show all visible recorded points on the map.")
        .accessibilityIdentifier("fitRecapRouteButton")
    }

    private func pointBadge(_ symbol: String) -> some View {
        Image(systemName: symbol)
            .font(.system(size: 11, weight: .bold))
            .foregroundStyle(.white)
            .frame(width: 28, height: 28)
            .background(RideTheme.cobalt, in: Circle())
            .overlay(Circle().strokeBorder(.white, lineWidth: 2))
            .shadow(color: .black.opacity(0.35), radius: 2, y: 1)
    }

    private func pointMarker(_ symbol: String, anchorOnTrailingEdge: Bool) -> some View {
        HStack(spacing: 0) {
            if !anchorOnTrailingEdge { pointAnchor }
            pointBadge(symbol)
            if anchorOnTrailingEdge { pointAnchor }
        }
        .environment(\.layoutDirection, .leftToRight)
    }

    private var pointAnchor: some View {
        Circle().fill(RideTheme.cobalt).frame(width: 4, height: 4)
    }

    private func fitRoute() {
        if let region = geometry.region {
            position = .region(region)
        } else {
            position = .region(MKCoordinateRegion(
                center: CLLocationCoordinate2D(latitude: 0, longitude: 0),
                span: MKCoordinateSpan(latitudeDelta: 180, longitudeDelta: 360)))
        }
    }
}
