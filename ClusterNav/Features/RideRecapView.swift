import RideCore
import SwiftUI

struct RideHistoryView: View {
    @Environment(AppModel.self) private var model
    @State private var showingSettings = false
    @State private var search = ""
    @State private var filter = RideHistoryEntry.Filter.all
    @State private var period = HistoryMetrics.Period.recent

    var body: some View {
        let entries = RideHistoryEntry.merged(summaries: model.history.rides, tracks: model.tracks.tracks)
        let shown = entries.filter { $0.matches(filter) && $0.matches(search) }
        let groupedDays = days(shown)
        let looking = filter != .all || !search.isEmpty
        let metrics = HistoryMetrics(entries: entries, period: period, archive: model.history.archive)
        let everything = HistoryMetrics(entries: entries, period: .allTime, archive: model.history.archive)
        List {
            Group {
            if let problem = model.history.problem {
                Section {
                    Label(problem, systemImage: "exclamationmark.triangle")
                        .foregroundStyle(RideTheme.warning)
                }
            }
            if let problem = model.tracks.problem {
                Section {
                    Label(problem, systemImage: "exclamationmark.triangle")
                        .foregroundStyle(RideTheme.warning)
                }
            }

            if everything.rideCount > 0, !looking {
                Section {
                    Picker("Period", selection: $period) {
                        ForEach(HistoryMetrics.Period.allCases, id: \.self) { Text($0.title).tag($0) }
                    }
                    .pickerStyle(.segmented)
                    .accessibilityIdentifier("historyPeriod")
                    RideHistorySummary(metrics: metrics, period: period, hasStorageProblem: hasStorageProblem)
                }
            }
            if everything.rideCount > 0, looking {
                Section {
                    Text("Totals are hidden while search or filters are active. They cover all rides in the selected period, not just the results.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }

            if !entries.isEmpty {
                Section { filters }
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(Color.clear)
            }

            if groupedDays.isEmpty, looking {
                Section {
                    Text(emptySearchMessage).foregroundStyle(.secondary)
                        .accessibilityIdentifier("noMatchingRides")
                    Button("Clear search and filters") {
                        search = ""
                        filter = .all
                    }
                    .accessibilityIdentifier("clearHistorySearchAndFilters")
                }
            } else if groupedDays.isEmpty {
                Section {
                    VStack(alignment: .leading, spacing: 8) {
                        Label(hasStorageProblem ? "Rides unavailable" : "No rides yet",
                              systemImage: "clock.arrow.circlepath")
                            .font(.headline)
                        Text(emptyMessage)
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }
                    .padding(.vertical, 4)
                }
            } else {
                ForEach(groupedDays) { day in
                    Section {
                        ForEach(day.entries) { entry in
                            NavigationLink(value: entry.id) {
                                RideHistoryRow(entry: entry)
                            }
                        }
                    } header: {
                        Text(dayTitle(day.date))
                    }
                }
            }
            }
            .listRowBackground(RideTheme.card)
        }
        .rideListStyle()
        .navigationDestination(for: RideID.self) { id in
            RideRecapDetailView(id: id)
        }
        .navigationTitle("History")
        .searchable(text: $search, prompt: "Destination or date")
        .task { await model.tracks.findHighestPoints() }
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    showingSettings = true
                } label: { Text("History settings") }
                .accessibilityLabel("History settings")
                .accessibilityIdentifier("historySettingsButton")
            }
        }
        .sheet(isPresented: $showingSettings) { RideHistorySettingsView() }
    }

    private var filters: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(RideHistoryEntry.Filter.allCases, id: \.self) { choice in
                    Button { filter = choice } label: {
                        Text(choice.title)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(filter == choice ? RideTheme.onCobalt : Color.primary)
                            .padding(.horizontal, 16)
                            .frame(minHeight: 44)
                            .background(filter == choice ? AnyShapeStyle(RideTheme.cobalt) : AnyShapeStyle(RideTheme.card), in: Capsule())
                    }
                    .buttonStyle(PressStyle())
                    .accessibilityAddTraits(filter == choice ? .isSelected : [])
                    .accessibilityIdentifier("historyFilter-\(choice.title)")
                }
            }
        }
        .scrollClipDisabled()
    }

    private var emptySearchMessage: String {
        filter == .all ? "No saved ride matches." : "No saved ride matches. Rides from before this version have no type or destination."
    }

    private func days(_ entries: [RideHistoryEntry]) -> [RideHistoryDay] {
        let grouped = Dictionary(grouping: entries) { Calendar.current.startOfDay(for: $0.startedAt) }
        return grouped.keys.sorted(by: >).map { RideHistoryDay(date: $0, entries: grouped[$0] ?? []) }
    }

    private var emptyMessage: String {
        if hasStorageProblem {
            return "Saved rides may be unavailable. Open History settings for details."
        }
        return model.history.enabled || model.tracks.enabled
            ? "Your next recorded ride will appear here."
            : "Turn on ride summaries or GPS recording in History settings to save your next ride."
    }

    private var hasStorageProblem: Bool {
        model.history.problem != nil || model.tracks.problem != nil
    }

    private func dayTitle(_ date: Date) -> String {
        if Calendar.current.isDateInToday(date) { return "Today" }
        if Calendar.current.isDateInYesterday(date) { return "Yesterday" }
        return date.formatted(date: .abbreviated, time: .omitted)
    }

    static func outcome(_ outcome: RideSummary.Outcome) -> String {
        switch outcome {
        case .completed: "Arrived"
        case .endedByRider: "Ended early"
        case .interrupted: "Interrupted"
        }
    }
}

struct RideHistorySummary: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let metrics: HistoryMetrics
    let period: HistoryMetrics.Period
    let hasStorageProblem: Bool

    init(metrics: HistoryMetrics, period: HistoryMetrics.Period, hasStorageProblem: Bool) {
        self.metrics = metrics
        self.period = period
        self.hasStorageProblem = hasStorageProblem
    }

    @MainActor private static let durationFormatter: DateComponentsFormatter = {
        let formatter = DateComponentsFormatter()
        formatter.allowedUnits = [.day, .hour, .minute, .second]
        formatter.unitsStyle = .abbreviated
        formatter.maximumUnitCount = 2
        return formatter
    }()

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(period.title)
                .font(.headline)
                .accessibilityAddTraits(.isHeader)
            if dynamicTypeSize >= .xxxLarge {
                stackedStats
            } else {
                ViewThatFits(in: .horizontal) {
                    VStack(alignment: .leading, spacing: 12) {
                        HStack(alignment: .top, spacing: 12) { stats }
                        if hasRecords { HStack(alignment: .top, spacing: 12) { records } }
                    }
                    stackedStats
                }
            }
            Text(qualification)
                .font(.footnote)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(.vertical, 4)
        .accessibilityIdentifier("historyThirtyDaySummary")
    }

    private var stackedStats: some View {
        VStack(alignment: .leading, spacing: 12) {
            stats
            records
        }
            .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder private var stats: some View {
        RideHistorySummaryStat(title: "Rides", value: "\(metrics.rideCount)")
        RideHistorySummaryStat(title: "Distance", value: metrics.distanceMetres.map { Format.distance($0) } ?? "Not recorded")
        RideHistorySummaryStat(title: "Ride time", value: metrics.durationSeconds.flatMap { Self.durationFormatter.string(from: $0) } ?? "Not recorded")
    }

    private var hasRecords: Bool { metrics.longestMetres != nil || metrics.highestMetres != nil }

    @ViewBuilder private var records: some View {
        if let longest = metrics.longestMetres { RideHistorySummaryStat(title: "Longest ride", value: Format.distance(longest)) }
        if let highest = metrics.highestMetres { RideHistorySummaryStat(title: "Highest point", value: Format.metres(highest)) }
    }

    private var qualification: String {
        var notes = [period == .recent ? "Totals cover all saved rides in the last 30 days."
            : "All-time totals include archived rides whose individual summaries are no longer available, from this version on."]
        if metrics.distanceMetres != nil { notes.append("Distance is estimated from GPS, not the odometer.") }
        if metrics.elapsedTimeCount > 0 {
            notes.append("Time includes elapsed time, including stops, for \(rides(metrics.elapsedTimeCount)).")
        }
        if metrics.missingDistanceCount > 0 { notes.append("Distance missing for \(rides(metrics.missingDistanceCount)).") }
        if metrics.missingTimeCount > 0 { notes.append("Time missing for \(rides(metrics.missingTimeCount)).") }
        if metrics.incompleteTrackCount > 0 { notes.append("GPS may be incomplete for \(rides(metrics.incompleteTrackCount)).") }
        if hasStorageProblem { notes.append("Some saved rides may be unavailable.") }
        return notes.joined(separator: " ")
    }

    private func rides(_ count: Int) -> String { "\(count) \(count == 1 ? "ride" : "rides")" }
}

private struct RideHistorySummaryStat: View {
    let title: String
    let value: String

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(value)
                .font(.system(.title2, design: .rounded).weight(.bold))
                .monospacedDigit()
                .fixedSize(horizontal: false, vertical: true)
            Text(title).font(.caption.weight(.medium)).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(title))
        .accessibilityValue(Text(value))
    }
}

private struct RideHistoryDay: Identifiable {
    let date: Date
    let entries: [RideHistoryEntry]
    var id: Date { date }
}

private struct RideHistoryRow: View {
    let entry: RideHistoryEntry

    @MainActor private static let durationFormatter: DateComponentsFormatter = {
        let formatter = DateComponentsFormatter()
        formatter.allowedUnits = [.hour, .minute, .second]
        formatter.unitsStyle = .abbreviated
        formatter.maximumUnitCount = 2
        return formatter
    }()

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if let title {
                Label(title, systemImage: entry.about?.inGroup == true ? "person.2.fill" : entry.about?.isFree == true ? "road.lanes" : "mappin")
                    .font(.headline)
                    .lineLimit(2)
            }
            HStack(alignment: .firstTextBaseline) {
                Text(entry.startedAt.formatted(date: .omitted, time: .shortened))
                    .font(.headline)
                    .monospacedDigit()
                Spacer(minLength: 8)
                Text(status)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(isIncomplete ? RideTheme.warning : Color.secondary)
                    .multilineTextAlignment(.trailing)
            }
            Text("\(distance) · \(duration)")
                .font(.subheadline.weight(.medium))
                .accessibilityLabel(Text("\(distance), \(duration)"))
            if !speeds.isEmpty {
                Text(speeds.joined(separator: " · "))
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .accessibilityLabel(Text(speeds.joined(separator: ", ")))
            }
        }
        .monospacedDigit()
        .fixedSize(horizontal: false, vertical: true)
        .padding(.vertical, 6)
        .accessibilityElement(children: .combine)
    }

    private var title: String? {
        entry.about.flatMap { $0.isFree ? "Just ride" : $0.title ?? ($0.inGroup ? "Group ride" : nil) }
    }

    private var distance: String {
        if let metres = entry.track?.distanceMetres, metres.isFinite, metres >= 0 {
            return "GPS \(Format.distance(metres))"
        }
        if let metres = entry.summary?.estimatedMetres, metres.isFinite, metres >= 0 {
            return "About \(Format.distance(metres))"
        }
        return "Distance unavailable"
    }

    private var duration: String {
        if let seconds = entry.summary?.activeSeconds, let value = formattedDuration(seconds) {
            return "Active \(value)"
        }
        if let track = entry.track, let endedAt = track.endedAt,
           let value = formattedDuration(endedAt.timeIntervalSince(track.startedAt)) {
            return "Elapsed \(value)"
        }
        return "Duration unavailable"
    }

    private func formattedDuration(_ seconds: TimeInterval) -> String? {
        guard seconds.isFinite, seconds >= 0, seconds < TimeInterval(Int.max) else { return nil }
        return Self.durationFormatter.string(from: seconds)
    }

    private var speeds: [String] {
        var values: [String] = []
        if let speed = entry.track?.averageKmh, speed.isFinite, speed >= 0 {
            values.append("Avg \(String(format: "%.1f km/h", speed))")
        }
        if let speed = entry.track?.maximumKmh, speed.isFinite, speed >= 0 {
            values.append("Max \(String(format: "%.1f km/h", speed))")
        }
        return values
    }

    private var isIncomplete: Bool {
        guard let track = entry.track else { return false }
        return track.endedAt == nil || !track.complete
    }

    private var status: String {
        var values: [String] = []
        if let summary = entry.summary { values.append(RideHistoryView.outcome(summary.outcome)) }
        if let track = entry.track {
            if track.endedAt == nil {
                values.append("GPS unfinished")
            } else if !track.complete {
                values.append("GPS incomplete")
            } else if entry.summary == nil {
                values.append("Complete")
            }
        } else {
            values.append("Summary only")
        }
        return values.joined(separator: " · ")
    }
}

private struct RideHistorySettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var showingConsent = false
    @State private var confirmingDeleteSummaries = false
    @State private var confirmingDiscard = false
    @State private var confirmingDeleteTracks = false
    @State private var confirmingForgetDestinations = false
    @State private var actionError: String?

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    Section {
                        Toggle("Keep ride history", isOn: Binding(get: { model.history.enabled },
                                                                  set: { model.history.setEnabled($0) }))
                            .accessibilityIdentifier("historyTabToggle")
                        if let problem = model.history.problem {
                            Text(problem).font(.footnote).foregroundStyle(RideTheme.warning)
                        }
                        if model.history.isDiscardable {
                            Button("Discard stored history", role: .destructive) { confirmingDiscard = true }
                                .accessibilityIdentifier("discardHistoryButton")
                        }
                        Toggle("Remember destinations", isOn: Binding(get: { model.keepsDestinations },
                                                                       set: { enabled in
                                                                           if enabled { model.keepsDestinations = true }
                                                                           else { confirmingForgetDestinations = true }
                                                                       }))
                            .accessibilityIdentifier("destinationsToggle")
                            .alert("Forget saved destinations?", isPresented: $confirmingForgetDestinations) {
                                Button("Forget names", role: .destructive) { model.keepsDestinations = false }
                                Button("Cancel", role: .cancel) {}
                            } message: {
                                Text("This removes the saved destination names from ride summaries and GPS tracks. It cannot be undone.")
                            }
                        if !model.history.rides.isEmpty {
                            ShareLink(item: SummariesFile { [model] in model.history.exportJSON() }, preview: SharePreview("Ride summaries")) {
                                Label("Export summaries (JSON)", systemImage: "square.and.arrow.up")
                            }
                        }
                        Button("Delete all summaries", role: .destructive) { confirmingDeleteSummaries = true }
                            .disabled(model.history.isBlocked || (model.history.rides.isEmpty && model.history.archive.rides == 0 && !model.history.isRecording))
                    } header: {
                        Text("Ride summaries")
                    } footer: {
                        Text("Off by default. Saves the date, ride time, an estimated distance, whether you rode in a group, and the name of your destination, on this phone, for 30 days (up to 100 rides). After that only the totals are kept. Never positions or a track. Summary JSON can include remembered destinations but no GPS positions. Turn off Remember destinations to leave the names out, here and with GPS tracks; it also removes those already saved. Starts with your next ride. Rides under a minute are not kept. Deleting summaries does not delete GPS tracks or exported copies.")
                    }

                    Section {
                        Toggle(isOn: Binding(
                            get: { model.tracks.enabled },
                            set: { on in
                                if on {
                                    showingConsent = true
                                } else {
                                    model.tracks.setEnabled(false)
                                }
                            })) {
                                Label {
                                    Text("Record GPS tracks")
                                } icon: {
                                    Image(systemName: "location.circle.fill")
                                        .foregroundStyle(RideTheme.cobalt)
                                }
                            }
                        .accessibilityIdentifier("trackRecordingToggle")
                        if let problem = model.tracks.problem {
                            Text(problem).font(.footnote).foregroundStyle(RideTheme.warning)
                        }
                        Button("Delete all GPS tracks", role: .destructive) { confirmingDeleteTracks = true }
                            .disabled(model.tracks.isUnavailable || model.tracks.tracks.isEmpty && model.tracks.problem == nil)
                            .accessibilityIdentifier("deleteAllTracksButton")
                    } header: {
                        Text("GPS tracks")
                    } footer: {
                        Text("Off by default and separate from ride history. Recording starts with your next new ride. Turning it off stops the current recording but keeps saved tracks until you delete them. The latest \(RideTrackStore.maxTracks) tracks are kept. GPS distances are estimates, not the bike's odometer. Deleting tracks does not delete summaries or exported copies.")
                    }
                }
                .listRowBackground(RideTheme.card)
            }
            .rideListStyle()
            .navigationTitle("History settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .alert("Record GPS tracks?", isPresented: $showingConsent) {
                Button("Turn on recording") { model.tracks.setEnabled(true) }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Future rides can save precise GPS locations, timestamps and accuracy on this phone, along with available speed, altitude, course and navigation and dashboard data, including turn distances, states and reasons for clearing the dashboard. Recording starts with your next new ride. Turning it off stops recording but does not delete saved tracks.")
            }
            .alert("Delete all ride summaries?", isPresented: $confirmingDeleteSummaries) {
                Button("Delete all summaries", role: .destructive) {
                    if !model.history.deleteAll() {
                        actionError = model.history.problem ?? "The summaries could not be deleted. Please try again."
                    }
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("This deletes saved summaries and archived totals, and stops the current summary recording. GPS tracks, separately saved routes and exported copies are not deleted.")
            }
            .alert("Discard the stored history?", isPresented: $confirmingDiscard) {
                Button("Discard", role: .destructive) {
                    model.history.discardStored()
                    if model.history.isBlocked {
                        actionError = model.history.problem ?? "The stored history could not be discarded. Please try again."
                    }
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("It can't be read by this version.")
            }
            .alert("Delete all GPS tracks?", isPresented: $confirmingDeleteTracks) {
                Button("Delete all tracks", role: .destructive) {
                    if !model.tracks.deleteAll() {
                        actionError = model.tracks.problem ?? "The saved tracks could not be deleted. Please try again."
                    }
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("This also discards any unreadable saved tracks and stops the current track. Ride-history summaries, separately saved routes and exported copies are not deleted.")
            }
            .alert("Couldn't complete the action", isPresented: Binding(
                get: { actionError != nil }, set: { if !$0 { actionError = nil } })) {
                    Button("OK", role: .cancel) { actionError = nil }
                } message: {
                    Text(actionError ?? "Please try again.")
                }
        }
    }
}
