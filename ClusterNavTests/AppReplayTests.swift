import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct AppReplayTests {
    typealias E = AppReplayRunner.Event

    static let ride: [E] = [
        .fix(x: 0, y: 0), .confirm, .routeOK, .start,
        .advance(milliseconds: 1_000), .fix(x: 0, y: 20),
        .advance(milliseconds: 1_000), .fix(x: 0, y: 40),
        .advance(milliseconds: 4_999),
        .advance(milliseconds: 1),
        .fix(x: 0, y: 60, age: 6),
        .advance(milliseconds: 500), .fix(x: 0, y: 80),
        .stop,
    ]

    @Test func genuineFixesDriveTheDashboardAndExpire() {
        let log = AppReplayRunner().run(Self.ride)
        #expect(log[3].hasPrefix("start: navigating health=go intent=icon73/"), "the last fresh fix guides at once")
        #expect(log[8].contains("health=go"), "4.999 s after the last fix")
        #expect(log[9].contains("health=paused intent=clear(stale)"), "5 s after it, with no new fix")
        #expect(log[10].contains("health=paused"), "a 6 s old cached fix is not evidence")
        #expect(log[12].contains("health=go"), "a genuine new fix restores guidance")
        #expect(log[13].hasPrefix("stop: choosing health=paused intent=clear(noSession)"))
        #expect(log.allSatisfy { !$0.contains("queries=2") }, "one route request for the whole ride")
    }

    @Test func lateRouteAfterStopChangesNothing() {
        let runner = AppReplayRunner()
        let log = runner.run([.fix(x: 0, y: 0), .confirm, .stop, .routeOK, .advance(milliseconds: 60_000)])
        #expect(log.last?.hasPrefix("advance(milliseconds: 60000): choosing") == true)
        #expect(runner.directions.cancels >= 1 && runner.model.routeOptions.isEmpty)
    }

    @Test func manualAndAutomaticRerouteMakeOneRequest() {
        let runner = AppReplayRunner()
        let log = runner.run([.fix(x: 0, y: 0), .confirm, .routeOK, .start, .advance(milliseconds: 3_000),
                              .fix(x: 0, y: 30), .reroute, .automaticReroute, .reroute, .routeOK,
                              .advance(milliseconds: 500), .fix(x: 0, y: 40)])
        #expect(runner.directions.queries.count == 2)
        #expect(log.last?.contains("gen=1") == true, "the committed reroute is generation 1")
    }

    /// The next position can be a second away, or on the far side of a tunnel.
    @Test(arguments: [1_000, 6_000]) func aNewRouteGuidesFromThePositionAlreadyKnown(_ age: Int) {
        let runner = AppReplayRunner()
        let log = runner.run([.fix(x: 0, y: 0), .confirm, .routeOK, .start, .advance(milliseconds: 3_000),
                              .fix(x: 0, y: 30), .reroute, .advance(milliseconds: age), .routeOK])
        #expect(log.last?.contains(age == 1_000 ? "health=go intent=icon" : "health=paused intent=clear") == true, "\(log.last ?? "")")
        #expect(log.last?.contains(age == 1_000 ? "gen=1" : "gen=-1") == true, "nothing of the old route")
        #expect(runner.run([.advance(milliseconds: 4_000)]).last?.contains("health=paused intent=clear") == true, "no longer than that position lasts")
    }

    @Test func failedRerouteKeepsGuidingOnTheOldRoute() {
        let runner = AppReplayRunner()
        let log = runner.run([.fix(x: 0, y: 0), .confirm, .routeOK, .start, .advance(milliseconds: 3_000),
                              .fix(x: 0, y: 30), .reroute, .routeFails, .advance(milliseconds: 500), .fix(x: 0, y: 40)])
        #expect(log.last?.contains("navigating health=go") == true && log.last?.contains("gen=0") == true)
        #expect(runner.model.routeOperation == .failed(.manual, RouteRequestFailure.network.message))
    }

    /// Long enough to park, but not until somebody remembers to end the ride.
    @Test(arguments: [false, true]) func positionsStopAWhileAfterArriving(_ inGroup: Bool) {
        let runner = AppReplayRunner()
        _ = runner.run([.fix(x: 0, y: 0), .confirm, .routeOK, .start] + (inGroup ? [.joinGroup] : []))
        for y in stride(from: 50.0, through: 500, by: 50) { _ = runner.run([.advance(milliseconds: 5_000), .fix(x: 0, y: y)]) }
        for x in stride(from: -50.0, through: -400, by: -50) { _ = runner.run([.advance(milliseconds: 5_000), .fix(x: x, y: 500)]) }
        #expect(runner.model.guidance?.state == .arrived && runner.location.isRunning)
        _ = runner.run([.advance(milliseconds: 5 * 60_000)])
        #expect(runner.location.isRunning)
        let log = runner.run([.advance(milliseconds: 5 * 60_000)])
        #expect(runner.location.isRunning == inGroup, "friends still see where the rider is")
        #expect(log.last?.contains("navigating health=go") == true && runner.model.guidance?.state == .arrived)
        runner.model.stopNavigation()
        #expect(!runner.location.isRunning)
    }

    @Test func replayIsDeterministic() {
        let first = AppReplayRunner().run(Self.ride)
        for _ in 0..<100 { #expect(AppReplayRunner().run(Self.ride) == first) }
    }

    // MARK: Tunnel, no signal, wrong exit

    /// Towards a left turn 500 m ahead: into a tunnel that also cuts mobile data and the
    /// group, out of the wrong exit still without signal, then signal again.
    static let tunnel: [E] = [
        .fix(x: 0, y: 0, speed: 10), .confirm, .routeOK, .start, .joinGroup,
        .advance(milliseconds: 3_000), .fix(x: 0, y: 30, speed: 10),
        .advance(milliseconds: 3_000), .fix(x: 0, y: 60, speed: 10),
        .signal(false), .say(.wait),
        .advance(milliseconds: 4_000), .advance(milliseconds: 3_000), .advance(milliseconds: 13_000), .advance(milliseconds: 20_000),
        .fix(x: 150, y: 420, speed: 10), .advance(milliseconds: 1_000), .fix(x: 160, y: 425, speed: 10),
        .advance(milliseconds: 1_000), .fix(x: 170, y: 430, speed: 10),
        .advance(milliseconds: 16_000), .fix(x: 200, y: 440, speed: 10),
        .friendSays(.fuel),
        .signal(true), .advance(milliseconds: 2_000),
        .routeFrom(x: 200, y: 440),
        .advance(milliseconds: 1_000), .fix(x: 200, y: 460, speed: 10), .friendSays(.allGood),
    ]

    /// The same wrong exit with offline maps on the phone, and the signal never comes back.
    static let wrongExitWithOfflineMaps: [E] = [
        .fix(x: 0, y: 0, speed: 10), .confirm, .routeOK, .start,
        .advance(milliseconds: 3_000), .fix(x: 0, y: 30, speed: 10),
        .advance(milliseconds: 3_000), .fix(x: 0, y: 60, speed: 10),
        .signal(false),
        .advance(milliseconds: 4_000), .advance(milliseconds: 3_000), .advance(milliseconds: 13_000), .advance(milliseconds: 20_000),
        .fix(x: 150, y: 420, speed: 10), .advance(milliseconds: 1_000), .fix(x: 160, y: 425, speed: 10),
        .advance(milliseconds: 1_000), .fix(x: 170, y: 430, speed: 10),
        .localRouteFrom(x: 170, y: 430),
        .advance(milliseconds: 1_000), .fix(x: 170, y: 450, speed: 10),
    ]

    @Test func aWrongExitWithoutSignalIsReroutedOnThePhone() throws {
        let runner = AppReplayRunner(offlineMaps: true), log = runner.run(Self.wrongExitWithOfflineMaps), last = try #require(log.last)
        #expect(log.contains { $0.contains("local=1") } && log.allSatisfy { $0.contains("queries=1") || $0.contains("queries=0") }, "Apple was asked once, at the start: \(log)")
        #expect(last.contains("health=go") && last.contains("gen=1") && !last.contains("back="), "\(last)")
        #expect(runner.speech.texts.contains("Rerouting."), "\(runner.speech.texts)")
    }

    @Test func theOfflineRerouteReplayIsDeterministic() {
        let first = AppReplayRunner(offlineMaps: true).run(Self.wrongExitWithOfflineMaps)
        for _ in 0..<20 { #expect(AppReplayRunner(offlineMaps: true).run(Self.wrongExitWithOfflineMaps) == first) }
    }

    @Test func aTunnelThenAWrongExitWithoutSignalRecoversByItself() throws {
        let runner = AppReplayRunner()
        let log = runner.run(Self.tunnel)
        func line(_ start: String, after: Int = 0) throws -> (index: Int, text: String) {
            let index = try #require(log.indices.first { $0 >= after && log[$0].hasPrefix(start) }, "\(start)")
            return (index, log[index])
        }
        let lost = try line("signal(false)").index
        let out = try line("fix(x: 150.0").index
        let back = try line("signal(true)").index
        let routed = try line("routeFrom").index

        // In the tunnel: an estimate on the phone, nothing on the dashboard, no route asked for.
        let inside = log[(lost + 3)..<out]
        #expect(inside.allSatisfy { $0.contains("health=paused intent=clear(stale)") && $0.contains("queries=1") }, "\(inside)")
        #expect(inside.map { $0.components(separatedBy: "estimate=").last?.prefix(4) } == ["400m", "200m", "near"])

        // Out of the wrong exit: the turn from before the tunnel never comes back.
        #expect(log[out..<routed].allSatisfy {
            // The wrong-way sign, while a new route is on its way, is the one thing it may show.
            !$0.contains("health=go") && (!$0.contains("intent=icon") || $0.contains("intent=icon\(ClusterIcon.wrongWay)/"))
        }, "\(log[out..<routed])")
        #expect(log[back - 1].contains("back=west") && log[back - 1].contains("queries=1"), "the way back is known without signal")

        // Signal: the group at once, the route as soon as another request is allowed.
        #expect(log[back].contains("group=online") && log[back + 1].contains("queries=2"))
        #expect(log.last?.contains("health=go") == true && log.last?.contains("gen=1") == true && log.last?.contains("back=") == false)
        #expect(runner.friendHeard.contains { $0.note?.kind == "wait" }, "written in the tunnel, delivered after it")
        #expect(runner.model.group.riders.map(\.name) == ["Ravi"] && runner.mine.connects <= 6)

        let spoken = runner.speech.texts
        #expect(spoken.first == "No GPS. In about 400 metres, turn left. Watch for it.")
        #expect(!spoken.contains { $0.hasPrefix("Now") || $0.contains("paused until GPS") }, "\(spoken)")
    }

    @Test func theTunnelReplayIsDeterministic() {
        let first = AppReplayRunner().run(Self.tunnel)
        for _ in 0..<20 { #expect(AppReplayRunner().run(Self.tunnel) == first) }
    }
}
