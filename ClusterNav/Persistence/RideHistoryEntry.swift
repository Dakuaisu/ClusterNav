import Foundation
import RideCore

struct RideHistoryEntry: Identifiable, Equatable {
    let id: RideID
    let startedAt: Date
    let summary: RideSummary?
    let track: RideTrackMetadata?

    enum Filter: CaseIterable {
        case all, routes, group, free

        var title: String {
            switch self {
            case .all: "All"
            case .routes: "Routes"
            case .group: "Group"
            case .free: "Free rides"
            }
        }
    }

    var about: RideAbout? { summary?.about ?? track?.about }

    func matches(_ filter: Filter) -> Bool {
        switch filter {
        case .all: true
        case .routes: about?.isFree == false
        case .group: about?.inGroup == true
        case .free: about?.isFree == true
        }
    }

    /// Every word has to be in the destination or the date ("home december", "23 dec").
    func matches(_ search: String) -> Bool {
        let words = search.split(whereSeparator: \.isWhitespace)
        guard !words.isEmpty else { return true }
        let text = [about?.title ?? "", about?.isFree == true ? "Just ride" : "", about?.inGroup == true ? "Group ride" : "",
                    startedAt.formatted(.dateTime.weekday(.wide).day().month(.wide).year()),
                    startedAt.formatted(date: .numeric, time: .omitted)].joined(separator: " ")
        return words.allSatisfy { text.localizedStandardContains($0) }
    }

    /// Summary dates take precedence when both independently recorded sources exist.
    static func merged(summaries: [RideSummary], tracks: [RideTrackMetadata]) -> [RideHistoryEntry] {
        var entries: [RideID: RideHistoryEntry] = [:]
        for summary in summaries {
            if let previous = entries[summary.id]?.summary, previous.revision >= summary.revision { continue }
            entries[summary.id] = RideHistoryEntry(id: summary.id, startedAt: summary.startedAt,
                                                    summary: summary, track: nil)
        }
        for track in tracks {
            let summary = entries[track.id]?.summary
            entries[track.id] = RideHistoryEntry(id: track.id, startedAt: summary?.startedAt ?? track.startedAt,
                                                 summary: summary, track: track)
        }
        return entries.values.sorted {
            if $0.startedAt != $1.startedAt { return $0.startedAt > $1.startedAt }
            return $0.id.description < $1.id.description
        }
    }
}
