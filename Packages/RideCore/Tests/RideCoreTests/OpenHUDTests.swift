import Foundation
import Testing
@testable import RideCore

/// The bytes that the app's driver and the decoder in hud/decoder are both checked against.
struct OpenHUDVectors: Decodable {
    struct UUIDs: Decodable { var service, frame, events: String }
    struct Case: Decodable {
        struct Input: Decodable {
            var phase, maneuver: String
            var stepMetres, remainingMetres, remainingMinutes, arrivalHour24, arrivalMinute: Int
            var roadText, roundaboutDirection: String?
            var roundaboutExit: Int?
        }
        var name: String
        var seq: Int
        var input: Input
        /// Nil when the display has no picture for it.
        var frames: [String]?
    }
    struct Heartbeat: Decodable { var name, frame: String; var seq, hour, minute, second, batteryBars: Int; var groupNeedsHelp: Bool }
    struct Clear: Decodable { var seq: Int; var frame: String }
    struct Event: Decodable {
        struct Fields: Decodable { var type: String; var major, minor, capabilities, buttons, button, percent: Int?; var press: String?; var charging: Bool? }
        var name, hex: String
        var fields: Fields
    }

    var uuids: UUIDs
    var cases: [Case]
    var heartbeats: [Heartbeat]
    var clear: Clear
    var events: [Event]

    static let url = Bundle.module.url(forResource: "open-hud-v1", withExtension: "json", subdirectory: "open-hud")!
    static let shared = try! JSONDecoder().decode(OpenHUDVectors.self, from: Data(contentsOf: url))
}

@Suite("Open HUD frames")
struct OpenHUDTests {
    /// A package can't reach outside its folder for a resource, so there are two copies.
    @Test func theVectorsAreTheOnesInTheHUDFolder() throws {
        var root = URL(filePath: #filePath)
        for _ in 0..<5 { root.deleteLastPathComponent() }
        #expect(try Data(contentsOf: root.appending(path: "hud/vectors/open-hud-v1.json")) == Data(contentsOf: OpenHUDVectors.url))
        #expect(OpenHUDVectors.shared.cases.count == 14)
    }
}
