import Charts
import Foundation
import SwiftUI

enum RideChartMetric: Sendable {
    case speed, elevation

    var title: String { self == .speed ? "Speed" : "Elevation" }
    var unit: String { self == .speed ? "km/h" : "m" }

    func value(for point: RideTrackPoint) -> Double? {
        switch self {
        case .speed:
            guard let speed = point.speed, speed.isFinite, speed >= 0 else { return nil }
            let kmh = speed * 3.6
            return kmh.isFinite ? kmh : nil
        case .elevation: return point.reliableAltitude
        }
    }

    func formatted(_ value: Double) -> String {
        self == .speed ? String(format: "%.1f km/h", value) : String(format: "%.0f m", value)
    }
}

struct RideChartPoint: Identifiable, Sendable {
    let id: Int
    let timestamp: Date
    let value: Double
    let segment: Int
    var isolated = false
}

struct RideChartSeries: Sendable {
    static let maximumPlotPoints = 600
    let samples: [RideChartPoint]
    let plotPoints: [RideChartPoint]

    init(segments: [[RideTrackPoint]], metric: RideChartMetric) {
        var readings: [RideChartPoint] = []
        var segmentID = 0
        var pointID = 0
        for segment in segments {
            var previous: Date?
            for point in segment {
                if pointID.isMultiple(of: 256), Task.isCancelled {
                    samples = []
                    plotPoints = []
                    return
                }
                defer { pointID += 1 }
                guard point.timestamp.timeIntervalSinceReferenceDate.isFinite,
                      let value = metric.value(for: point) else {
                    previous = nil
                    continue
                }
                if let previous {
                    let interval = point.timestamp.timeIntervalSince(previous)
                    if interval <= 0 || interval > 5 { segmentID += 1 }
                } else {
                    segmentID += 1
                }
                readings.append(RideChartPoint(id: pointID, timestamp: point.timestamp, value: value,
                                               segment: segmentID))
                previous = point.timestamp
            }
        }
        if Task.isCancelled {
            samples = []
            plotPoints = []
            return
        }
        readings.sort {
            $0.timestamp == $1.timestamp ? $0.id < $1.id : $0.timestamp < $1.timestamp
        }
        samples = readings
        var plotted = Self.downsample(readings)
        let segmentCounts = Dictionary(grouping: plotted, by: \.segment).mapValues(\.count)
        for index in plotted.indices {
            plotted[index].isolated = segmentCounts[plotted[index].segment] == 1
        }
        plotPoints = plotted
    }

    var domain: ClosedRange<Date>? {
        guard let first = samples.first?.timestamp, let last = samples.last?.timestamp else { return nil }
        return first == last ? first.addingTimeInterval(-0.5)...last.addingTimeInterval(0.5) : first...last
    }

    func nearestIndex(to date: Date) -> Int? {
        guard !samples.isEmpty, date.timeIntervalSinceReferenceDate.isFinite, gap(at: date) == nil else { return nil }
        var low = 0, high = samples.count
        while low < high {
            let middle = (low + high) / 2
            if samples[middle].timestamp < date { low = middle + 1 } else { high = middle }
        }
        if low == 0 { return 0 }
        if low == samples.count { return samples.count - 1 }
        let before = date.timeIntervalSince(samples[low - 1].timestamp)
        let after = samples[low].timestamp.timeIntervalSince(date)
        return before <= after ? low - 1 : low
    }

    func gap(at date: Date) -> (previous: RideChartPoint, next: RideChartPoint)? {
        guard date.timeIntervalSinceReferenceDate.isFinite else { return nil }
        var low = 0, high = samples.count
        while low < high {
            let middle = (low + high) / 2
            if samples[middle].timestamp < date { low = middle + 1 } else { high = middle }
        }
        guard low > 0, low < samples.count else { return nil }
        let previous = samples[low - 1], next = samples[low]
        guard previous.timestamp < date, date < next.timestamp, previous.segment != next.segment else { return nil }
        return (previous, next)
    }

    private static func downsample(_ readings: [RideChartPoint]) -> [RideChartPoint] {
        guard readings.count > maximumPlotPoints else { return readings }
        // Where each line begins and ends, or short ones would be missing. Not when there are too many to draw.
        var kept = Set(readings.indices.filter { i in
            i == 0 || i == readings.count - 1 || readings[i - 1].segment != readings[i].segment || readings[i + 1].segment != readings[i].segment
        })
        if kept.count > maximumPlotPoints / 2 { kept = [] }
        let buckets = (maximumPlotPoints - kept.count) / 4
        let size = (readings.count + buckets - 1) / buckets
        for start in stride(from: 0, to: readings.count, by: size) {
            if Task.isCancelled { return [] }
            let end = min(start + size, readings.count)
            var minimum = start, maximum = start
            for index in start..<end {
                if readings[index].value < readings[minimum].value { minimum = index }
                if readings[index].value > readings[maximum].value { maximum = index }
            }
            kept.formUnion([start, minimum, maximum, end - 1])
        }
        return kept.sorted().map { readings[$0] }
    }
}

private struct RideRecapChartData: Sendable {
    let speed: RideChartSeries
    let elevation: RideChartSeries

    init(track: RideTrack) {
        speed = RideChartSeries(segments: track.segments, metric: .speed)
        elevation = RideChartSeries(segments: track.segments, metric: .elevation)
    }
}

struct RideRecapCharts: View {
    let track: RideTrack
    let revision: UUID
    @State private var data: RideRecapChartData?

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            Text("Recorded charts")
                .font(.headline)
                .accessibilityAddTraits(.isHeader)
            if let data {
                RideMetricChart(metric: .speed, series: data.speed)
                RideMetricChart(metric: .elevation, series: data.elevation)
                Text("Drag or use the reading buttons to inspect recorded values. Lines stop at recording or sensor gaps. GPS elevation can be approximate.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                if data.speed.samples.count > data.speed.plotPoints.count ||
                    data.elevation.samples.count > data.elevation.plotPoints.count {
                    Text("Dense charts show fewer points; inspection uses all recorded readings.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            } else {
                ProgressView("Preparing charts")
            }
        }
        .task(id: revision) {
            let preparation = Task.detached(priority: .userInitiated) { RideRecapChartData(track: track) }
            let result = await withTaskCancellationHandler {
                await preparation.value
            } onCancel: {
                preparation.cancel()
            }
            guard !Task.isCancelled else { return }
            data = result
        }
    }
}

struct RideMetricChart: View {
    let metric: RideChartMetric
    let series: RideChartSeries
    @State private var selection: Date?

    init(metric: RideChartMetric, series: RideChartSeries) {
        self.metric = metric
        self.series = series
    }

    var body: some View {
        let gap = selection.flatMap { series.gap(at: $0) }
        let selected = selection.flatMap { series.nearestIndex(to: $0) }.map { series.samples[$0] }
        VStack(alignment: .leading, spacing: 8) {
            Text(metric.title).font(.subheadline.weight(.semibold))
            if let domain = series.domain {
                if let gap {
                    Text("No reading in this gap")
                        .font(.subheadline.weight(.semibold))
                    Text("Previous: \(reading(gap.previous))")
                        .font(.caption).foregroundStyle(.secondary)
                    Text("Next: \(reading(gap.next))")
                        .font(.caption).foregroundStyle(.secondary)
                } else if let selected {
                    Text(metric.formatted(selected.value))
                        .font(.title3.weight(.semibold))
                        .monospacedDigit()
                    Text("Nearest reading · \(selected.timestamp.formatted(date: .abbreviated, time: .standard))")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                } else {
                    Text("\(metric.unit) · Drag to inspect")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Chart {
                    ForEach(series.plotPoints) { point in
                        if point.isolated {
                            PointMark(x: .value("Time", point.timestamp), y: .value(metric.title, point.value))
                                .symbolSize(24)
                                .foregroundStyle(.tint)
                        } else {
                            LineMark(x: .value("Time", point.timestamp), y: .value(metric.title, point.value),
                                     series: .value("Segment", point.segment))
                                .lineStyle(StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
                                .foregroundStyle(.tint)
                        }
                    }
                    if let selected {
                        RuleMark(x: .value("Selected time", selected.timestamp))
                            .foregroundStyle(Color.secondary)
                        PointMark(x: .value("Time", selected.timestamp), y: .value(metric.title, selected.value))
                            .symbolSize(50)
                            .foregroundStyle(.tint)
                    } else if gap != nil, let selection {
                        RuleMark(x: .value("Selected time", selection))
                            .foregroundStyle(Color.secondary)
                    }
                }
                .chartXScale(domain: domain)
                .chartYScale(domain: .automatic(includesZero: metric == .speed))
                .chartXSelection(value: $selection)
                .sensoryFeedback(.selection, trigger: selected?.id)
                .chartLegend(.hidden)
                .frame(height: 160)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(Text("\(metric.title) chart"))
                .accessibilityValue(Text(accessibilityValue(selected, gap: gap)))
                .accessibilityHint(Text("Swipe up or down for individual readings. Use actions to move by ten per cent of readings."))
                .accessibilityAdjustableAction { adjust($0) }
                .accessibilityAction(named: "Previous ten per cent of readings") { move(-1, amount: max(1, series.samples.count / 10)) }
                .accessibilityAction(named: "Next ten per cent of readings") { move(1, amount: max(1, series.samples.count / 10)) }
                .accessibilityIdentifier("ride\(metric.title)Chart")
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 16) { readingButtons }
                    VStack(alignment: .leading, spacing: 0) { readingButtons }
                }
            } else {
                Text("\(metric.title) was not recorded for this ride.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder private var readingButtons: some View {
        Button("Previous reading") { move(-1) }
            .frame(minHeight: 44)
            .accessibilityIdentifier("previous\(metric.title)Reading")
        Button("Next reading") { move(1) }
            .frame(minHeight: 44)
            .accessibilityIdentifier("next\(metric.title)Reading")
    }

    private func reading(_ point: RideChartPoint) -> String {
        "\(metric.formatted(point.value)), \(point.timestamp.formatted(date: .abbreviated, time: .standard))"
    }

    private func accessibilityValue(_ point: RideChartPoint?, gap: (previous: RideChartPoint, next: RideChartPoint)?) -> String {
        if let gap { return "No reading in this gap. Previous: \(reading(gap.previous)). Next: \(reading(gap.next))." }
        guard let point else { return "\(series.samples.count) recorded readings, in \(metric.unit)" }
        return reading(point)
    }

    private func adjust(_ direction: AccessibilityAdjustmentDirection) {
        switch direction {
        case .increment: move(1)
        case .decrement: move(-1)
        @unknown default: return
        }
    }

    private func move(_ direction: Int, amount: Int = 1) {
        guard !series.samples.isEmpty else { return }
        if let selection, let gap = series.gap(at: selection) {
            self.selection = (direction > 0 ? gap.next : gap.previous).timestamp
            return
        }
        let current = selection.flatMap { series.nearestIndex(to: $0) }
        let initial = direction > 0 ? -amount : series.samples.count - 1 + amount
        let index = min(max((current ?? initial) + direction * amount, 0), series.samples.count - 1)
        selection = series.samples[index].timestamp
    }
}
