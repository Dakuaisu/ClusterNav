import AppIntents
import SwiftUI
import WidgetKit

private struct SnapshotEntry: TimelineEntry {
    let date: Date
    let snapshot: WidgetSnapshot?
    var target = QuickTarget.home
}

private let sample = WidgetSnapshot(parkedAt: Date().addingTimeInterval(-2_400), hasHome: true, hasWork: true)

// MARK: Parked bike

/// The app reloads the widgets when something changes, so nothing is scheduled.
private struct ParkedProvider: TimelineProvider {
    func placeholder(in context: Context) -> SnapshotEntry { SnapshotEntry(date: .now, snapshot: sample) }
    func getSnapshot(in context: Context, completion: @escaping (SnapshotEntry) -> Void) {
        completion(SnapshotEntry(date: .now, snapshot: context.isPreview ? sample : WidgetSnapshot.read()))
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<SnapshotEntry>) -> Void) {
        completion(Timeline(entries: [SnapshotEntry(date: .now, snapshot: WidgetSnapshot.read())], policy: .never))
    }
}

struct ParkedBikeWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "ParkedBike", provider: ParkedProvider()) { entry in
            ParkedBikeWidgetView(snapshot: entry.snapshot)
                .containerBackground(.background, for: .widget)
                .widgetURL(URL(string: "n250ride://bike"))
        }
        .configurationDisplayName("Parked bike")
        .description("When you left your bike. Tap for the map and the way back.")
        .supportedFamilies([.systemSmall, .accessoryCircular, .accessoryRectangular, .accessoryInline])
    }
}

struct ParkedBikeWidgetView: View {
    @Environment(\.widgetFamily) private var family
    let snapshot: WidgetSnapshot?

    var body: some View {
        switch family {
        case .accessoryInline:
            Label { age } icon: { Image(systemName: BikeSymbol.filled) }
        case .accessoryCircular:
            VStack(spacing: 0) {
                Image(systemName: BikeSymbol.filled).font(.title3)
                age.font(.caption2).minimumScaleFactor(0.6)
            }
            .multilineTextAlignment(.center)
        case .accessoryRectangular:
            VStack(alignment: .leading) {
                Label("Parked bike", systemImage: BikeSymbol.filled).font(.headline)
                age
                if moved { Text("May have moved").font(.caption) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        default:
            VStack(alignment: .leading, spacing: 4) {
                Image(systemName: BikeSymbol.filled).font(.title).foregroundStyle(.blue)
                Spacer(minLength: 0)
                Text("Parked").font(.headline)
                age.font(.subheadline).foregroundStyle(.secondary)
                if moved { Text("May have moved").font(.caption).foregroundStyle(.orange) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private var moved: Bool { snapshot?.parkedAt != nil && snapshot?.mayHaveMoved == true }

    @ViewBuilder private var age: some View {
        if snapshot == nil {
            Text("Couldn't read. Open ClusterNav to check.")
        } else if let parkedAt = snapshot?.parkedAt {
            Text(parkedAt, style: .relative).lineLimit(1)
        } else {
            Text("Not saved").lineLimit(1)
        }
    }
}

// MARK: Quick ride

enum QuickTarget: String, AppEnum {
    case home, work, group, ride

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Shortcut"
    static let caseDisplayRepresentations: [QuickTarget: DisplayRepresentation] = [
        .home: "Home", .work: "Work", .group: "Group ride", .ride: "Just ride",
    ]

    var title: String {
        switch self {
        case .home: "Home"
        case .work: "Work"
        case .group: "Group"
        case .ride: "Just ride"
        }
    }

    var symbol: String {
        switch self {
        case .home: "house.fill"
        case .work: "briefcase.fill"
        case .group: "person.2.fill"
        case .ride: "road.lanes"
        }
    }

    var url: URL { URL(string: "n250ride://\(rawValue)")! }

    func isSet(in snapshot: WidgetSnapshot) -> Bool {
        switch self {
        case .home: snapshot.hasHome
        case .work: snapshot.hasWork
        case .group, .ride: true
        }
    }
}

struct QuickRideConfiguration: WidgetConfigurationIntent {
    static let title: LocalizedStringResource = "Quick ride"
    static let description = IntentDescription("Opens a route or your group in one tap.")
    @Parameter(title: "Opens", default: .home) var target: QuickTarget
}

private struct QuickProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> SnapshotEntry { SnapshotEntry(date: .now, snapshot: sample) }
    func snapshot(for configuration: QuickRideConfiguration, in context: Context) async -> SnapshotEntry {
        SnapshotEntry(date: .now, snapshot: context.isPreview ? sample : WidgetSnapshot.read(), target: configuration.target)
    }
    func timeline(for configuration: QuickRideConfiguration, in context: Context) async -> Timeline<SnapshotEntry> {
        Timeline(entries: [SnapshotEntry(date: .now, snapshot: WidgetSnapshot.read(), target: configuration.target)], policy: .never)
    }
}

struct QuickRideWidget: Widget {
    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: "QuickRide", intent: QuickRideConfiguration.self, provider: QuickProvider()) { entry in
            QuickRideWidgetView(snapshot: entry.snapshot, target: entry.target)
                .containerBackground(.background, for: .widget)
        }
        .configurationDisplayName("Quick ride")
        .description("Home, Work, your group or a ride without a destination. You still tap Start in the app.")
        .supportedFamilies([.systemSmall, .systemMedium, .accessoryCircular])
    }
}

struct QuickRideWidgetView: View {
    @Environment(\.widgetFamily) private var family
    let snapshot: WidgetSnapshot?
    let target: QuickTarget

    var body: some View {
        switch family {
        case .systemMedium:
            VStack(alignment: .leading, spacing: 4) {
                if snapshot == nil { Text("Couldn't read. Open ClusterNav to check.").font(.caption) }
                HStack(spacing: 10) {
                    ForEach([QuickTarget.home, .work, .group, .ride], id: \.self) { item in
                        Link(destination: item.url) { tile(item) }
                    }
                }
            }
        case .accessoryCircular:
            VStack(spacing: 1) {
                Image(systemName: target.symbol).font(.title3)
                if snapshot == nil {
                    Text("Couldn't read").font(.caption2).lineLimit(1)
                    Text("Open app").font(.caption2).lineLimit(1)
                } else {
                    Text(title(target)).font(.caption2).minimumScaleFactor(0.6).lineLimit(1)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(spoken(target))
            .widgetURL(target.url)
        default:
            VStack(alignment: .leading, spacing: 4) {
                Image(systemName: target.symbol).font(.title).foregroundStyle(.blue)
                Spacer(minLength: 0)
                Text(title(target)).font(.headline)
                Text(snapshot == nil ? "Couldn't read. Open ClusterNav to check." : "Tap to open")
                    .font(.subheadline).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .widgetURL(target.url)
        }
    }

    private func spoken(_ item: QuickTarget) -> String {
        snapshot == nil ? "\(item.title). Couldn't read. Open ClusterNav to check." : title(item)
    }

    private func title(_ item: QuickTarget) -> String {
        guard let snapshot else { return item.title }
        return item.isSet(in: snapshot) ? item.title : "Set \(item.title)"
    }

    private func tile(_ item: QuickTarget) -> some View {
        VStack(spacing: 8) {
            Image(systemName: item.symbol).font(.title2).foregroundStyle(.blue)
                .frame(width: 54, height: 54)
                .background(.blue.opacity(0.14), in: Circle())
            Text(title(item)).font(.caption.weight(.semibold)).lineLimit(1).minimumScaleFactor(0.7)
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spoken(item))
    }
}
