import Foundation
import RideCore

struct RideHistoryEntry: Identifiable, Equatable {
    let id: RideID
    let startedAt: Date
    let summary: RideSummary?
    let track: RideTrackMetadata?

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
