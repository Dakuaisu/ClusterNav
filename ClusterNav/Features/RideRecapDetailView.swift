import RideCore
import SwiftUI
import UniformTypeIdentifiers

struct RideRecapDetailView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let id: RideID

    @State private var sharingTrack: RideTrack?
    @State private var confirmingTrackDelete = false
    @State private var confirmingSummaryDelete = false
    @State private var showingExporter = false
    @State private var exportDocument: RideRecapGPXDocument?
    @State private var preparingExport = false
    @State private var exportRequest: UUID?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var actionError: String?
    @State private var savedRoute: (isSaved: Bool, message: String)?
    @State private var savingRoute = false
    @State private var choosingEnds = false
    @State private var pictureTrack: RideTrack?
    @State private var recap: Recap?
    @State private var loading = true

    /// Everything drawn from the track, worked out once per load rather than per render.
    private struct Recap: Sendable {
        let revision = UUID()
        let track: RideTrack
        let geometry: RideRecapGeometry
        let speeds: RideTrack.SpeedSummary
    }

    /// A ride still being recorded refreshes now and then, not on every fix.
    private struct LoadKey: Equatable {
        let id: RideID
        let endedAt: Date?
        let batch: Int?
    }

    var body: some View {
        let summary = model.history.rides.first { $0.id == id }
        let metadata = model.tracks.tracks.first { $0.id == id }
        let recap = metadata == nil ? nil : recap

        ScrollView {
            VStack(alignment: .leading, spacing: RideRecapStyle.sectionSpacing) {
                if let recap {
                    let track = recap.track, geometry = recap.geometry, speeds = recap.speeds

                    VStack(alignment: .leading, spacing: RideRecapStyle.compactSpacing) {
                        Text(track.startedAt.formatted(date: .abbreviated, time: .shortened))
                            .font(.title.weight(.bold))
                        Label(Self.status(track), systemImage: track.endedAt == nil || !track.complete
                              ? "exclamationmark.circle" : "checkmark.circle")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(track.endedAt == nil || !track.complete ? RideTheme.warning : Color.secondary)
                    }

                    VStack(alignment: .leading, spacing: RideRecapStyle.elementSpacing) {
                        if geometry.segments.isEmpty {
                            Text("No recorded GPS points are available to show on the map.")
                                .foregroundStyle(.secondary)
                        } else {
                        RideRecapMap(geometry: geometry, revision: recap.revision)
                                .recapMapInset()
                        }
                        if geometry.segments.count > 1 {
                            Text("GPS was lost during this ride, so the line has gaps.")
                                .font(.footnote)
                                .foregroundStyle(.secondary)
                        }
                    }

                    VStack(alignment: .leading, spacing: RideRecapStyle.elementSpacing) {
                        RideRecapStats(
                            distance: geometry.distance.map { Format.distance($0) } ?? "Not recorded",
                            elapsed: Self.elapsed(track),
                            average: speeds.averageKmh.map { String(format: "%.1f km/h", $0) } ?? "Not recorded",
                            maximum: speeds.maximumKmh.map { String(format: "%.1f km/h", $0) } ?? "Not recorded")
                            .recapCard()
                        Text("Distance is estimated from GPS, not the bike's odometer. Time and average speed include stops. An incomplete recording may be missing part of the ride.")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }

                    VStack(alignment: .leading, spacing: RideRecapStyle.elementSpacing) {
                        Button {
                            pictureTrack = track
                        } label: {
                            Label("Share as a picture", systemImage: "photo")
                        }
                        .buttonStyle(PrimaryButtonStyle())
                        .disabled(track.pointCount < 2)
                        .accessibilityIdentifier("shareAsPictureButton")
                        Button {
                            sharingTrack = track
                        } label: {
                            Label("Export GPX", systemImage: "square.and.arrow.up")
                                .frame(minHeight: RideRecapStyle.controlHeight)
                        }
                        .disabled(track.pointCount == 0)
                        .accessibilityIdentifier("exportTrackButton")
                        Button {
                            choosingEnds = true
                        } label: {
                            Label("Save as a route to ride again", systemImage: "arrow.clockwise")
                                .frame(minHeight: RideRecapStyle.controlHeight)
                        }
                        .disabled(track.endedAt == nil || track.pointCount < 2 || savingRoute)
                        .accessibilityIdentifier("saveTrackAsRouteButton")
                        .alert("Leave out the start and end?", isPresented: $choosingEnds) {
                            Button("Leave out at least 500 m at each end") { save(track, hidingEnds: true) }
                            Button("Save the whole ride") { save(track, hidingEnds: false) }
                            Button("Cancel", role: .cancel) {}
                        } message: {
                            Text("The saved route is a separate local copy. It remains if you delete this recap. Hiding the ends does not make it anonymous.")
                        }
                        Text(savedRoute?.message ?? "Your own rides work as routes without any connection.")
                            .font(.footnote)
                            .foregroundStyle(savedRoute?.isSaved == false ? RideTheme.warning : Color.secondary)
                        Text("Exported copies can be shared and remain wherever you save them, even after this recap is deleted.")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }

                    RideRecapCharts(track: track, revision: recap.revision)
                        .recapCard()

                    if let summary {
                        DisclosureGroup("Ride history details") {
                            VStack(alignment: .leading, spacing: RideRecapStyle.elementSpacing) {
                                LabeledContent("Outcome", value: RideHistoryView.outcome(summary.outcome))
                                LabeledContent("Active time", value: Self.summaryTime(summary.activeSeconds))
                                LabeledContent("Estimated distance", value: Self.summaryDistance(summary.estimatedMetres))
                                Text("This distance is an estimate from the ride summary, not the bike's odometer.")
                                    .font(.footnote)
                                    .foregroundStyle(.secondary)
                            }
                            .padding(.top, RideRecapStyle.elementSpacing)
                        }
                    }

                    DisclosureGroup("Recording details") {
                        VStack(alignment: .leading, spacing: RideRecapStyle.elementSpacing) {
                            LabeledContent("Started", value: track.startedAt.formatted(date: .abbreviated, time: .shortened))
                            LabeledContent("Ended", value: track.endedAt?.formatted(date: .abbreviated, time: .shortened)
                                           ?? "Not recorded")
                            LabeledContent("GPS points", value: "\(track.pointCount)")
                            LabeledContent("Segments", value: "\(geometry.segments.count)")
                            LabeledContent("Status", value: Self.status(track))
                        }
                        .padding(.top, RideRecapStyle.elementSpacing)
                    }
                } else if let metadata, loading {
                    VStack(alignment: .leading, spacing: RideRecapStyle.sectionSpacing) {
                        Text(metadata.startedAt.formatted(date: .abbreviated, time: .shortened))
                            .font(.title.weight(.bold))
                        ProgressView()
                            .frame(maxWidth: .infinity, minHeight: 340)
                            .background(RideTheme.card, in: RoundedRectangle(cornerRadius: RideRecapStyle.mapCornerRadius,
                                                                             style: .continuous))
                            .accessibilityLabel("Loading the recorded ride")
                    }
                } else if let summary {
                    summaryOnly(summary, unreadableTrack: metadata != nil)
                } else if let metadata {
                    VStack(alignment: .leading, spacing: RideRecapStyle.elementSpacing) {
                        Text(metadata.startedAt.formatted(date: .abbreviated, time: .shortened))
                            .font(.title2.weight(.semibold))
                        Label("The recorded GPS track couldn't be read.", systemImage: "exclamationmark.triangle")
                            .foregroundStyle(RideTheme.warning)
                    }
                } else {
                    Text("This ride is no longer available.").foregroundStyle(.secondary)
                }
                if summary != nil || metadata != nil {
                    Divider()
                    VStack(alignment: .leading, spacing: RideRecapStyle.compactSpacing) {
                        if summary != nil {
                            Button(role: .destructive) {
                                confirmingSummaryDelete = true
                            } label: {
                                Label("Delete ride summary", systemImage: "trash")
                                    .frame(minHeight: RideRecapStyle.controlHeight)
                            }
                            .accessibilityIdentifier("deleteSummaryButton")
                        }
                        if metadata != nil {
                            Button(role: .destructive) {
                                confirmingTrackDelete = true
                            } label: {
                                Label("Delete GPS track", systemImage: "trash")
                                    .frame(minHeight: RideRecapStyle.controlHeight)
                            }
                            .accessibilityIdentifier("deleteTrackButton")
                        }
                    }
                }
                if let problem = model.history.problem {
                    Text(problem).font(.footnote).foregroundStyle(RideTheme.warning)
                }
                if let problem = model.tracks.problem {
                    Text(problem).font(.footnote).foregroundStyle(RideTheme.warning)
                }
            }
            .frame(maxWidth: RideRecapStyle.contentWidth, alignment: .leading)
            .frame(maxWidth: .infinity, alignment: .center)
            .padding(.horizontal, RideRecapStyle.horizontalPadding)
            .padding(.vertical, RideRecapStyle.sectionSpacing)
        }
        .background(RideBackdrop())
        .task(id: LoadKey(id: id, endedAt: metadata?.endedAt, batch: metadata.map { $0.pointCount / 60 })) {
            let track = await model.tracks.loadRoute(id)
            let loaded = await Task.detached(priority: .userInitiated) {
                track.map { Recap(track: $0, geometry: RideRecapGeometry(track: $0), speeds: $0.speedSummary) }
            }.value
            guard !Task.isCancelled else { return }
            withAnimation(reduceMotion ? nil : .easeOut(duration: 0.2)) {
                self.recap = loaded
                loading = false
            }
        }
        .sheet(item: $pictureTrack) { RideRecapCardSheet(track: $0) }
        .navigationTitle("Ride recap")
        .navigationBarTitleDisplayMode(.inline)
        // The file picker opens only once this sheet has gone: two can't be presented at once.
        .sheet(item: $sharingTrack, onDismiss: {
            exportRequest = nil
            preparingExport = false
            showingExporter = exportDocument != nil
        }) { track in
            RideRecapExportSheet(track: track, isPreparing: preparingExport) { previewed in
                guard !preparingExport else { return }
                let request = UUID()
                exportRequest = request
                preparingExport = true
                Task {
                    // A long ride is megabytes of text.
                    let document = await Task.detached(priority: .userInitiated) { RideRecapGPXDocument(track: previewed) }.value
                    // The sheet may have been closed meanwhile.
                    guard exportRequest == request, sharingTrack != nil else { return }
                    exportDocument = document
                    sharingTrack = nil
                }
            }
        }
        .alert("Delete this GPS track?", isPresented: $confirmingTrackDelete) {
            Button("Delete GPS track", role: .destructive) {
                if model.tracks.delete(id) {
                    if !model.history.rides.contains(where: { $0.id == id }) { dismiss() }
                } else {
                    actionError = model.tracks.problem ?? "The GPS track could not be deleted. Please try again."
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This stops recording this track if it is still in progress. The ride summary, separately saved routes and exported copies are not deleted.")
        }
        .alert("Delete this ride summary?", isPresented: $confirmingSummaryDelete) {
            Button("Delete ride summary", role: .destructive) {
                if model.history.delete(id) {
                    if !model.tracks.tracks.contains(where: { $0.id == id }) { dismiss() }
                } else {
                    actionError = model.history.problem ?? "The ride summary could not be deleted. Please try again."
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This stops recording this summary if the ride is still in progress. The GPS track, separately saved routes and exported copies are not deleted.")
        }
        .fileExporter(isPresented: $showingExporter, document: exportDocument,
                      contentTypes: [RideRecapGPXDocument.contentType], defaultFilename: "ClusterNav-ride.gpx") { result in
            exportDocument = nil
            if case .failure(let error) = result {
                let failure = error as NSError
                if !(error is CancellationError),
                   !(failure.domain == NSCocoaErrorDomain && failure.code == NSUserCancelledError) {
                    actionError = "The GPX file could not be exported. Please try again."
                }
            }
        } onCancellation: {
            exportDocument = nil
        }
        .alert("Couldn't complete the action", isPresented: Binding(
            get: { actionError != nil }, set: { if !$0 { actionError = nil } })) {
                Button("OK", role: .cancel) { actionError = nil }
            } message: {
                Text(actionError ?? "Please try again.")
            }
    }

    private func save(_ track: RideTrack, hidingEnds: Bool) {
        savingRoute = true
        Task {
            savedRoute = await model.saveAsRoute(track, hidingEnds: hidingEnds)
            savingRoute = false
        }
    }

    private func summaryOnly(_ summary: RideSummary, unreadableTrack: Bool) -> some View {
        VStack(alignment: .leading, spacing: RideRecapStyle.sectionSpacing) {
            VStack(alignment: .leading, spacing: RideRecapStyle.compactSpacing) {
                Text("Ride summary")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                Text(summary.startedAt.formatted(date: .abbreviated, time: .shortened))
                    .font(.title2.weight(.semibold))
                Text(RideHistoryView.outcome(summary.outcome))
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.secondary)
            }

            RideSummaryStats(activeTime: Self.summaryTime(summary.activeSeconds),
                             distance: Self.summaryDistance(summary.estimatedMetres))

            Text("Distance is an estimate from GPS, not the bike's odometer.")
                .font(.footnote)
                .foregroundStyle(.secondary)

            Label(unreadableTrack ? "The recorded GPS track couldn't be read."
                  : "No GPS track is available for this ride.", systemImage: "location.slash")
                .foregroundStyle(unreadableTrack ? RideTheme.warning : Color.secondary)
        }
    }

    private static func status(_ track: RideTrack) -> String {
        if track.endedAt == nil { return "Unfinished" }
        return track.complete ? "Complete" : "Incomplete"
    }

    static func summaryTime(_ seconds: TimeInterval) -> String {
        guard seconds.isFinite, seconds >= 0, seconds < TimeInterval(Int.max) else { return "Not recorded" }
        return elapsed(seconds)
    }

    private static func summaryDistance(_ metres: Double) -> String {
        guard metres.isFinite, metres >= 0 else { return "Not recorded" }
        return "About \(Format.distance(metres))"
    }

    private static func elapsed(_ seconds: TimeInterval) -> String {
        let rounded = seconds.rounded()
        if (0..<60).contains(rounded) { return "\(Int(rounded)) sec" }
        return Format.duration(seconds)
    }

    private static func elapsed(_ track: RideTrack) -> String {
        guard let endedAt = track.endedAt, endedAt >= track.startedAt else { return "Not recorded" }
        return summaryTime(endedAt.timeIntervalSince(track.startedAt))
    }
}

private enum RideRecapStyle {
    static let compactSpacing: CGFloat = 8
    static let elementSpacing: CGFloat = 12
    static let horizontalPadding: CGFloat = 20
    static let sectionSpacing: CGFloat = 20
    static let mapInset: CGFloat = 8
    static let mapCornerRadius: CGFloat = 26
    static let controlHeight: CGFloat = 44
    static let contentWidth: CGFloat = 680
}

private extension View {
    func recapCard() -> some View {
        padding(18)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RideTheme.card,
                        in: RoundedRectangle(cornerRadius: RideRecapStyle.mapCornerRadius, style: .continuous))
    }

    func recapMapInset() -> some View {
        padding(RideRecapStyle.mapInset)
            .background(RideTheme.card,
                        in: RoundedRectangle(cornerRadius: RideRecapStyle.mapCornerRadius, style: .continuous))
    }
}

private struct RideRecapStats: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let distance: String
    let elapsed: String
    let average: String
    let maximum: String

    var body: some View {
        if dynamicTypeSize >= .xxxLarge {
            singleColumn
        } else {
            ViewThatFits(in: .horizontal) {
                Grid(alignment: .leading, horizontalSpacing: RideRecapStyle.sectionSpacing,
                     verticalSpacing: RideRecapStyle.horizontalPadding) {
                    GridRow(alignment: .top) {
                        RideRecapStat(title: "Estimated GPS distance", value: distance)
                        RideRecapStat(title: "Elapsed including stops", value: elapsed)
                    }
                    GridRow(alignment: .top) {
                        RideRecapStat(title: "Average recorded speed", value: average)
                        RideRecapStat(title: "Maximum recorded speed", value: maximum)
                    }
                }
                .fixedSize(horizontal: true, vertical: false)
                singleColumn
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private var singleColumn: some View {
        VStack(alignment: .leading, spacing: RideRecapStyle.horizontalPadding) {
            RideRecapStat(title: "Estimated GPS distance", value: distance)
            RideRecapStat(title: "Elapsed including stops", value: elapsed)
            RideRecapStat(title: "Average recorded speed", value: average)
            RideRecapStat(title: "Maximum recorded speed", value: maximum)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct RideSummaryStats: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let activeTime: String
    let distance: String

    var body: some View {
        if dynamicTypeSize >= .xxxLarge {
            singleColumn
        } else {
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .top, spacing: RideRecapStyle.sectionSpacing) {
                    RideRecapStat(title: "Active time", value: activeTime)
                    RideRecapStat(title: "Estimated distance", value: distance)
                }
                .fixedSize(horizontal: true, vertical: false)
                singleColumn
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private var singleColumn: some View {
        VStack(alignment: .leading, spacing: RideRecapStyle.horizontalPadding) {
            RideRecapStat(title: "Active time", value: activeTime)
            RideRecapStat(title: "Estimated distance", value: distance)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct RideRecapStat: View {
    let title: String
    let value: String

    var body: some View {
        VStack(alignment: .leading, spacing: RideRecapStyle.compactSpacing) {
            Text(title)
                .font(.caption.weight(.medium))
                .foregroundStyle(.secondary)
            Text(value)
                .font(.system(.title2, design: .rounded).weight(.bold))
                .monospacedDigit()
                .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(title))
        .accessibilityValue(Text(value))
    }
}

/// What exactly will leave the phone, shown before anything is saved.
private struct RideRecapExportSheet: View {
    @Environment(\.dismiss) private var dismiss
    let track: RideTrack
    let isPreparing: Bool
    let export: (RideTrack) -> Void
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var hideEnds = true
    @State private var preview: Preview?

    /// Exactly what will be saved; never one choice on screen and another in the file.
    private struct Preview: Sendable {
        let hidesEnds: Bool
        let track: RideTrack
    let geometry: RideRecapGeometry
    let revision = UUID()

        init(_ track: RideTrack, hidingEnds: Bool) {
            hidesEnds = hidingEnds
            self.track = hidingEnds ? track.hidingEnds() : track
            geometry = RideRecapGeometry(track: self.track)
        }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: RideRecapStyle.sectionSpacing) {
                    VStack(alignment: .leading, spacing: RideRecapStyle.compactSpacing) {
                        Text("What will be shared")
                            .font(.title2.weight(.semibold))
                            .accessibilityAddTraits(.isHeader)
                        Text("Preview the GPS points included in this file.")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }

                    if let preview {
                        if preview.geometry.segments.isEmpty {
                            Text(preview.hidesEnds ? "Nothing is left to share with the start and end hidden."
                                 : "No recorded GPS points are available to share.")
                                .foregroundStyle(.secondary)
                        } else {
                    RideRecapMap(geometry: preview.geometry, revision: preview.revision, endsHidden: preview.hidesEnds)
                                .recapMapInset()
                        }
                        LabeledContent("Points in the file", value: "\(preview.track.pointCount) of \(track.pointCount)")
                            .font(.headline)
                            .monospacedDigit()
                            .contentTransition(.numericText())
                            .accessibilityIdentifier("exportPointCount")
                    } else {
                        ProgressView().frame(maxWidth: .infinity, minHeight: 340)
                    }

                    VStack(alignment: .leading, spacing: RideRecapStyle.compactSpacing) {
                        Toggle("Hide the start and end", isOn: $hideEnds)
                            .accessibilityIdentifier("hideEndsToggle")
                        Text("Leaves out at least \(Int(RideTrack.privacyRadiusMetres)) m around the recorded start and end. Less accurate GPS can hide more of the track.")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }

                    Text("The file contains these precise coordinates, their timestamps and GPS accuracy. It may also include available speed, altitude, course and navigation and dashboard data, including turn distances, states and reasons for clearing the dashboard. Anyone you share it with can see where and when you travelled; hiding the ends does not change remaining timestamps or make the ride anonymous. Road names and IDs are not exported. Saved or shared copies remain after you delete this recap.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)

                    Button {
                        if let preview, preview.hidesEnds == hideEnds { export(preview.track) }
                    } label: {
                        Label("Choose where to save", systemImage: "square.and.arrow.down")
                    }
                    .buttonStyle(PrimaryButtonStyle())
                    .disabled(isPreparing || preview?.hidesEnds != hideEnds || preview?.track.pointCount == 0)
                    .accessibilityIdentifier("confirmExportButton")
                }
                .frame(maxWidth: RideRecapStyle.contentWidth, alignment: .leading)
                .frame(maxWidth: .infinity, alignment: .center)
                .padding(.horizontal, RideRecapStyle.horizontalPadding)
                .padding(.vertical, RideRecapStyle.sectionSpacing)
            }
            .background(RideBackdrop())
            .task(id: hideEnds) {
                let hidingEnds = hideEnds
                let next = await Task.detached(priority: .userInitiated) { [track] in Preview(track, hidingEnds: hidingEnds) }.value
                guard !Task.isCancelled else { return }
                withAnimation(reduceMotion ? nil : .snappy) { preview = next }
            }
            .navigationTitle("Export GPX")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
            }
        }
    }
}

struct RideRecapGPXDocument: FileDocument {
    static let contentType = UTType(filenameExtension: "gpx", conformingTo: .xml) ?? .xml
    static var readableContentTypes: [UTType] { [contentType] }
    let data: Data

    init(track: RideTrack) {
        data = Data(track.gpx.utf8)
    }

    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        self.data = data
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}
