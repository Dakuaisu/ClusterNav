import CoreLocation
import MapKit
import RideCore
import SwiftUI

/// What the recap map and summary draw from a track, computed once per render.
struct RideRecapGeometry: Equatable {
    let segments: [[CLLocationCoordinate2D]]
    /// Summed within each segment, never across a gap; nil without two points in a segment.
    let distance: CLLocationDistance?

    init(track: RideTrack) {
        let recorded = track.segments.filter { !$0.isEmpty }
        segments = recorded.map { segment in
            segment.map { CLLocationCoordinate2D(latitude: $0.coordinate.latitude, longitude: $0.coordinate.longitude) }
        }
        let pairs = recorded.flatMap { zip($0, $0.dropFirst()) }
        distance = pairs.isEmpty ? nil
            : pairs.reduce(0) { $0 + $1.0.coordinate.distance(to: $1.1.coordinate) }
    }

    static func == (lhs: RideRecapGeometry, rhs: RideRecapGeometry) -> Bool {
        lhs.distance == rhs.distance && lhs.segments.elementsEqual(rhs.segments) { left, right in
            left.elementsEqual(right) { $0.latitude == $1.latitude && $0.longitude == $1.longitude }
        }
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
    let track: RideTrack
    let geometry: RideRecapGeometry
    @State private var position: MapCameraPosition = .automatic

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Map(position: $position) {
                ForEach(Array(geometry.segments.enumerated()), id: \.offset) { _, segment in
                    if segment.count > 1 {
                        MapPolyline(coordinates: segment)
                            .stroke(.white, style: StrokeStyle(lineWidth: 9, lineCap: .round, lineJoin: .round))
                    }
                }
                ForEach(Array(geometry.segments.enumerated()), id: \.offset) { _, segment in
                    if segment.count > 1 {
                        MapPolyline(coordinates: segment)
                            .stroke(RideTheme.cobalt, style: StrokeStyle(lineWidth: 5, lineCap: .round, lineJoin: .round))
                    }
                }
                ForEach(Array(geometry.segments.enumerated()), id: \.offset) { index, segment in
                    if segment.count == 1, index != 0, index != geometry.segments.count - 1,
                       let point = segment.first {
                        Annotation("Visible recorded point", coordinate: point) {
                            Circle()
                                .fill(RideTheme.cobalt)
                                .frame(width: 10, height: 10)
                                .overlay(Circle().strokeBorder(.white, lineWidth: 2))
                        }
                        .annotationTitles(.hidden)
                    }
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
