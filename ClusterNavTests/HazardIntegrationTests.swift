import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct HazardIntegrationTests {
    /// An imported fixture becomes an offline warning without moving a kilometre first.
    @Test func importingARealPackMakesItsWarningAvailable() async throws {
        let root = TestStorage.directory(), store = HazardPackStore(directory: root)
        let clock = ManualClock(), speech = FakeSpeech(), audio = FakeAudio()
        let timers = ManualRideTimers(clock: clock), voice = VoiceGuide(speech: speech, audio: audio, style: .essential)
        let defaults = UserDefaults(suiteName: "HazardIntegration-\(UUID())")!
        let alerts = RoadAlerts(store: store, defaults: defaults, clock: clock, timers: timers, voice: voice,
                                now: { .now }, query: nil)
        let position = try #require(Coordinate(latitude: 0.01, longitude: 0.011))
        let sample = LocationSample(coordinate: position, horizontalAccuracy: 5, timestamp: clock.wallNow,
                                    speed: 12.5, course: 270)
        alerts.moved(to: sample, route: nil)
        await alerts.settle()
        #expect(alerts.current == nil && speech.texts.isEmpty)

        let sourceFolder = TestStorage.directory()
        try FileManager.default.createDirectory(at: sourceFolder, withIntermediateDirectories: true)
        let source = sourceFolder.appending(path: "hazards.sqlite")
        try Fixtures.data("hazards.sqlite").write(to: source)
        _ = try await store.importPack(from: source)
        alerts.invalidate()
        await alerts.settle()
        #expect(alerts.current?.kind == .bump && alerts.hapticCount == 1)
        #expect(speech.texts == ["Speed bump ahead."])
    }
}
