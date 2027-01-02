import Foundation
import Testing
@testable import RideCore

private func time(_ seconds: Double) -> MonotonicInstant { MonotonicInstant(offset: .seconds(seconds)) }

@Suite("Group ride")
struct GroupRideTests {
    let invite = GroupInvite()
    let ravi = UUID()
    let today = Date(timeIntervalSince1970: 1_800_000_000)

    func message(_ sent: Int64, at place: Coordinate = at(0, 0), speed: Double? = 10, note: GroupMessage.SentNote? = nil,
                 meet: GroupMessage.Meet? = nil, leaving: Bool? = nil) -> GroupMessage {
        GroupMessage(rider: ravi, sent: sent, name: "Ravi", position: .init(at: place, accuracy: 5, speed: speed, course: 90),
                     note: note, meet: meet, leaving: leaving)
    }

    /// An arrival is once per rider and place until the rider has gone 300 m away.
    @Test func arrivalsRearmOnlyAfterTheRiderLeaves() {
        var roster = GroupRoster(), watch = GroupArrivalWatch()
        let place = GroupArrivalWatch.Place(at: at(0, 0), label: "fuel stop")
        func arrived(_ now: Double) -> [String] {
            watch.check(riders: roster.riders, places: [place], now: time(now)).map { "\($0.rider): \($0.place)" }
        }
        _ = roster.receive(message(1, at: at(0, 70), speed: 2), heldFor: .zero, now: time(0))
        #expect(arrived(0) == ["Ravi: fuel stop"] && arrived(1).isEmpty)
        _ = roster.receive(message(2, at: at(0, 200), speed: 2), heldFor: .zero, now: time(2))
        #expect(arrived(2).isEmpty)
        _ = roster.receive(message(3, at: at(0, 350), speed: 8), heldFor: .zero, now: time(3))
        #expect(arrived(3).isEmpty)
        _ = roster.receive(message(4, at: at(0, 20), speed: 0), heldFor: .zero, now: time(4))
        #expect(arrived(4) == ["Ravi: fuel stop"])
    }

    /// Stale, fast or unknown-speed positions are not evidence of arrival.
    @Test func arrivalsNeedAFreshSlowPositionAndRespectAccuracy() {
        var roster = GroupRoster(), watch = GroupArrivalWatch()
        let place = GroupArrivalWatch.Place(at: at(0, 0), label: "fuel stop")
        func arrived(_ now: Double) -> Int { watch.check(riders: roster.riders, places: [place], now: time(now)).count }
        _ = roster.receive(message(1, at: at(0, 70), speed: 3), heldFor: .zero, now: time(0))
        #expect(arrived(0) == 0)
        _ = roster.receive(message(2, at: at(0, 70), speed: nil), heldFor: .zero, now: time(1))
        #expect(arrived(1) == 0)
        _ = roster.receive(message(3, at: at(0, 70), speed: 0), heldFor: .seconds(30), now: time(40))
        #expect(arrived(40) == 0)
        var approximate = message(4, at: at(0, 100), speed: 0)
        approximate.position?.accuracy = 120
        _ = roster.receive(approximate, heldFor: .zero, now: time(41))
        #expect(arrived(41) == 1)
    }

    @Test func anUnnamedStopDoesNotProduceAnUnfinishedCall() {
        var roster = GroupRoster(), watch = GroupArrivalWatch()
        _ = roster.receive(message(1, at: at(0, 0), speed: 0), heldFor: .zero, now: time(0))
        let stop = GroupArrivalWatch.Place(at: at(0, 0), label: "")
        #expect(watch.check(riders: roster.riders, places: [stop], now: time(0)).isEmpty)
    }

    /// Low accuracy must not cause repeated arrivals while the rider stays far away.
    @Test func aWideAccuracyRadiusDoesNotRepeatAtADistance() {
        var roster = GroupRoster(), watch = GroupArrivalWatch()
        let place = GroupArrivalWatch.Place(at: at(0, 0), label: "fuel stop")
        var approximate = message(1, at: at(0, 400), speed: 0)
        approximate.position?.accuracy = 500
        _ = roster.receive(approximate, heldFor: .zero, now: time(0))
        #expect(watch.check(riders: roster.riders, places: [place], now: time(0)).isEmpty)
        #expect(watch.check(riders: roster.riders, places: [place], now: time(1)).isEmpty)
        #expect(watch.check(riders: roster.riders, places: [place], now: time(2)).isEmpty)
        _ = roster.receive(message(2, at: at(0, 200), speed: 0), heldFor: .zero, now: time(3))
        #expect(watch.check(riders: roster.riders, places: [place], now: time(3)).isEmpty)
        _ = roster.receive(message(3, at: at(0, 50), speed: 0), heldFor: .zero, now: time(4))
        #expect(watch.check(riders: roster.riders, places: [place], now: time(4)).count == 1)
    }

    @Test func inviteLinksRoundTripInBothForms() throws {
        let link = invite.link(relayHost: "relay.example.dev")
        #expect(GroupInvite(message: link) == invite)
        let app = "n250ride://group#" + (try #require(link.split(separator: "#").last))
        #expect(GroupInvite(message: " \(app)\n") == invite)
        #expect(GroupInvite(message: "H" + link.dropFirst()) == invite, "a keyboard's capital letter")
        #expect(GroupInvite(message: app.replacingOccurrences(of: "n250ride://group", with: "N250RIDE://GROUP")) == invite)
        #expect(GroupInvite(message: "Ride with us on Sunday!\n\(link) see you") == invite && GroupInvite(message: "See you on Sunday") == nil)
        #expect(invite.room.wholeMatch(of: /[0-9a-f]{32}/) != nil && invite.room != GroupInvite().room)
        for bad in ["", "https://relay.example.dev/join", "https://relay.example.dev/join#short",
                    "http://relay.example.dev/join#\(link.suffix(22))", "https://maps.apple.com/#\(link.suffix(22))"] {
            #expect(GroupInvite(message: bad) == nil, "\(bad)")
        }
    }

    @Test func aLinkIsFoundInWhateverIsWrittenAroundIt() throws {
        let link = invite.link(relayHost: "Relay.example.dev"), secret = String(link.suffix(22))
        for text in ["Join us: \(link).", "(\(link))", "<\(link)>, see you", "Sunday:\(link)!", "\"\(link)\"", "https://maps.apple.com/join \(link)"] {
            #expect(GroupLink(message: text) == .invitation(invite, relay: "relay.example.dev"), "\(text)")
        }
        #expect(GroupLink(message: "n250ride://group?relay=relay.example.dev#\(secret)") == .invitation(invite, relay: "relay.example.dev"))
        #expect(GroupLink(message: "N250RIDE://group/?x=1&relay=Relay.example.dev#\(secret).") == .invitation(invite, relay: "relay.example.dev"))
        #expect(GroupLink(message: "n250ride://group#\(secret)") == .invitation(invite, relay: nil))
        for text in ["n250ride://group#\(secret.dropLast())", "n250ride://group?relay=x#\(secret)A", "https://relay.example.dev/join#\(secret.prefix(9))…",
                     "https://relay.example.dev/join#", "https://relay.example.dev/join"] {
            #expect(GroupLink(message: text, ownRelay: "Relay.example.dev") == .incomplete, "\(text)")
            #expect(GroupLink(message: "\(text) or \(link)", ownRelay: "relay.example.dev") == .invitation(invite, relay: "relay.example.dev"))
        }
        for text in ["", "n250ride://group", "n250ride://group#", "https://example.com/join", "https://example.com/join#us", "n250ride://ride"] {
            #expect(GroupLink(message: text, ownRelay: "relay.example.dev") == nil, "\(text)")
        }
    }

    /// Fixed values for an implementation on another platform to check itself against.
    @Test func derivationIsFixed() throws {
        let known = try #require(GroupInvite(message: "n250ride://group#AAECAwQFBgcICQoLDA0ODw"))
        #expect(known.secret == Data(0...15))
        #expect(known.room == "df27bf26618d21c341257263449820a9")
    }

    @Test func onlyTheGroupCanReadOrWriteMessages() throws {
        let sent = message(5)
        let sealed = try sent.sealed(for: invite)
        #expect(sealed.count < 2_048 && !sealed.contains("Ravi"))
        let opened = try #require(GroupMessage.open(frame: "1500 " + sealed, invite: invite, now: today))
        #expect(opened.message == sent && opened.heldFor == .milliseconds(1_500))
        #expect(GroupMessage.open(frame: "0 " + sealed, invite: GroupInvite(), now: today) == nil)
        var bytes = try #require(Data(base64Encoded: sealed))
        bytes[20] ^= 1
        #expect(GroupMessage.open(frame: "0 " + bytes.base64EncodedString(), invite: invite, now: today) == nil)
        for frame in ["", sealed, "-5 " + sealed, "x " + sealed, "0 !!"] {
            #expect(GroupMessage.open(frame: frame, invite: invite, now: today) == nil)
        }
    }

    @Test func whatTheRelaySaysItselfIsNotAMessage() throws {
        let sealed = try message(1).sealed(for: invite)
        #expect(RelayFrame("relay 2") == .version(2) && RelayFrame("got " + sealed.prefix(16)) == .got(RelayFrame.id(of: sealed)))
        for frame in ["", "relay", "relay x", "got", "later news", "0 " + sealed] { #expect(RelayFrame(frame) == nil, "\(frame)") }
        for frame in ["relay 2", "got " + sealed] { #expect(GroupMessage.open(frame: frame, invite: invite, now: today) == nil, "older apps ignore it") }
    }

    @Test func hostileValuesAreCleaned() throws {
        var odd = message(1)
        odd.name = "A\nvery long name that goes on and on"
        odd.position?.speed = 9_000
        odd.position?.course = 720
        let opened = try #require(GroupMessage.open(frame: "0 " + odd.sealed(for: invite), invite: invite, now: today)).message
        #expect(opened.name.count <= GroupMessage.maxNameLength && !opened.name.contains("\n"))
        #expect(opened.position?.speed == nil && opened.position?.course == nil)
        odd.position?.accuracy = -1
        #expect(GroupMessage.open(frame: "0 " + (try odd.sealed(for: invite)), invite: invite, now: today) == nil)
    }

    /// The newest wins, so one from the far future would win for good.
    @Test func aPhoneCanBeADayAheadButNotAYear() throws {
        let hour: Int64 = 3_600_000, now: Int64 = 1_800_000_000_000
        for (ahead, counts) in [(-9_000 * hour, true), (14 * hour, true), (25 * hour, false), (9_000 * hour, false)] {
            var sent = message(now + ahead, meet: .init(at: at(0, 500), by: "Ravi", set: now + ahead))
            sent.plan = .init(places: [.init(at: at(0, 0), label: "Nandi")], by: "Ravi", set: now + ahead)
            let opened = try #require(GroupMessage.open(frame: "0 " + sent.sealed(for: invite), invite: invite, now: today)).message
            #expect((opened.meet != nil) == counts && (opened.plan != nil) == counts && opened.position != nil, "\(ahead / hour) h")
        }
    }

    /// Counting on from the largest number there is would end the app.
    @Test(arguments: [Int64.max, Int64.max / 2, 0, Int64.min])
    func anImpossibleTimeIsIgnoredAndTheRiderCanStillSetTheirOwn(set: Int64) throws {
        var hostile = message(5, meet: .init(at: at(0, 500), by: "Ravi", set: set))
        hostile.plan = .init(places: [.init(at: at(0, 0), label: "Nandi")], by: "Ravi", set: set)
        let opened = try #require(GroupMessage.open(frame: "0 " + hostile.sealed(for: invite), invite: invite, now: today)).message
        #expect(opened.meet == nil && opened.plan == nil && opened.position != nil, "the rest of the message counts")
        var roster = GroupRoster()
        #expect(roster.receive(opened, heldFor: .zero, now: time(0)) == [.joined("Ravi")])
        roster.setMeet(.init(at: at(0, 900), by: "Me", set: 40))
        #expect(roster.meet?.set == 40)
        #expect(roster.offer(.init(places: [.init(at: at(0, 0), label: "Mine")], by: "Me", set: 41)).set == 41)
    }

    @Test func aFriendWhoseGPSIsGoneStaysInTheGroup() {
        var roster = GroupRoster()
        var indoors = message(1)
        indoors.position?.age = 4_000
        #expect(roster.receive(indoors, heldFor: .zero, now: time(5_000)) == [.joined("Ravi")])
        roster.prune(now: time(5_002))
        indoors.sent = 2
        #expect(roster.receive(indoors, heldFor: .zero, now: time(5_010)).isEmpty, "not joining again every ten seconds")
        #expect(roster.riders.first?.isStale(at: time(5_010)) == true)
        roster.prune(now: time(8_700))
        #expect(roster.riders.isEmpty, "nothing heard for an hour")
    }

    @Test func aMessageHeldForAnHourBringsNobodyBack() {
        var roster = GroupRoster()
        #expect(roster.receive(message(1), heldFor: .seconds(3_600), now: time(9_000)).isEmpty && roster.riders.isEmpty)
        #expect(roster.receive(message(2), heldFor: .seconds(3_500), now: time(9_000)) == [.joined("Ravi")])
    }

    /// Ghosts of riders who left without a word must not keep a new one out.
    @Test func aFullListForgetsWhoeverWasHeardLongestAgo() {
        var roster = GroupRoster()
        func other(_ sent: Int64, leaving: Bool? = nil) -> (UUID, GroupMessage) {
            let id = UUID()
            return (id, GroupMessage(rider: id, sent: sent, name: "Rider \(sent)", leaving: leaving))
        }
        var ids: [UUID] = []
        for n in 0..<GroupRoster.maxRiders {
            let (id, message) = other(Int64(n + 1))
            ids.append(id)
            _ = roster.receive(message, heldFor: .zero, now: time(n == 5 ? 0 : Double(n) + 100))
        }
        #expect(roster.receive(message(99), heldFor: .zero, now: time(200)) == [.joined("Ravi")])
        #expect(roster.riders.count == GroupRoster.maxRiders && !roster.riders.contains { $0.id == ids[5] })
        for n in 0..<500 { _ = roster.receive(other(Int64(n + 1), leaving: true).1, heldFor: .zero, now: time(300)) }
        #expect(roster.departed.count <= GroupRoster.maxRiders)
        #expect(roster.receive(message(100, leaving: true), heldFor: .zero, now: time(301)) == [.left("Ravi")])
        #expect(roster.receive(message(98), heldFor: .zero, now: time(302)).isEmpty, "still remembered")
    }

    @Test func nobodyKnowsHowLongSomebodyWithoutSignalHasStood() {
        var roster = GroupRoster()
        for i in 0...12 { _ = roster.receive(message(Int64(i + 1), speed: 0), heldFor: .zero, now: time(Double(i) * 10)) }
        #expect(roster.riders[0].hasStopped(at: time(120)))
        _ = roster.receive(message(50, speed: 0), heldFor: .zero, now: time(2_400))
        _ = roster.receive(message(51, speed: 0), heldFor: .zero, now: time(2_410))
        #expect(!roster.riders[0].hasStopped(at: time(2_410)), "they may have been somewhere else in between")
        _ = roster.receive(message(52, speed: 0), heldFor: .zero, now: time(2_420))
        _ = roster.receive(message(53, speed: 0), heldFor: .zero, now: time(2_440))
        for i in 0...6 { _ = roster.receive(message(Int64(60 + i), speed: 0), heldFor: .zero, now: time(2_440 + Double(i) * 10)) }
        #expect(roster.riders[0].hasStopped(at: time(2_500)) && roster.riders[0].stoppedSince == time(2_410))
    }

    @Test func nobodyKnowsHowLongSomebodyWithoutGPSHasStood() {
        var roster = GroupRoster()
        for i in 0...6 { _ = roster.receive(message(Int64(i + 1), speed: 0), heldFor: .zero, now: time(Double(i) * 10)) }
        for i in 7...180 {
            var indoors = message(Int64(i + 1), speed: 0)
            indoors.position = nil
            _ = roster.receive(indoors, heldFor: .zero, now: time(Double(i) * 10))
        }
        _ = roster.receive(message(200, speed: 0), heldFor: .zero, now: time(1_810))
        #expect(!roster.riders[0].hasStopped(at: time(1_810)) && roster.riders[0].stoppedSince == nil)
    }

    @Test func replaysAndOldMessagesChangeNothing() {
        var roster = GroupRoster()
        #expect(roster.receive(message(10), heldFor: .zero, now: time(0)) == [.joined("Ravi")])
        #expect(roster.receive(message(9, at: at(0, 900)), heldFor: .zero, now: time(1)).isEmpty)
        #expect(roster.riders[0].position?.at == at(0, 0))
        #expect(roster.receive(message(11, leaving: true), heldFor: .zero, now: time(2)) == [.left("Ravi")])
        #expect(roster.receive(message(10), heldFor: .zero, now: time(3)).isEmpty && roster.riders.isEmpty)
        #expect(roster.receive(message(12), heldFor: .zero, now: time(4)) == [.joined("Ravi")], "they can come back")
    }

    @Test func aRiderWithoutNewsGoesStaleInsteadOfLookingLive() {
        var roster = GroupRoster()
        _ = roster.receive(message(1), heldFor: .seconds(20), now: time(100))
        #expect(!roster.riders[0].isStale(at: time(104)))
        #expect(roster.riders[0].isStale(at: time(106)), "the time the relay held it counts")
        roster.prune(now: time(4_000))
        #expect(roster.riders.isEmpty)
    }

    @Test func stoppedNeedsAMinuteInOnePlace() {
        var roster = GroupRoster()
        for i in 0...8 {
            _ = roster.receive(message(Int64(i + 1), at: at(Double(i % 2) * 5, 0), speed: 0), heldFor: .zero, now: time(Double(i) * 10))
            #expect(roster.riders[0].hasStopped(at: time(Double(i) * 10)) == (i >= 7))
        }
        _ = roster.receive(message(20, at: at(0, 200), speed: 8), heldFor: .zero, now: time(90))
        #expect(!roster.riders[0].hasStopped(at: time(90)))
    }

    @Test func notesAreAnnouncedOnceAndOnlyWhenFresh() {
        var roster = GroupRoster()
        let fuel = GroupMessage.SentNote(kind: .fuel)
        #expect(roster.receive(message(1, note: fuel), heldFor: .zero, now: time(0)) == [.joined("Ravi"), .note(ravi, "Ravi", .fuel)])
        #expect(roster.receive(message(2, note: fuel), heldFor: .zero, now: time(2)).isEmpty)
        #expect(roster.receive(message(3, note: .init(kind: .wait)), heldFor: .seconds(90), now: time(4)).isEmpty)
        #expect(roster.receive(message(4, note: .init(kind: .help)), heldFor: .seconds(90), now: time(5)) == [.note(ravi, "Ravi", .help)])
        #expect(roster.receive(message(5, note: .init(kind: .help)), heldFor: .seconds(601), now: time(5)).isEmpty)
        var future = GroupMessage.SentNote(kind: .help)
        future.kind = "somethingNew"
        #expect(roster.receive(message(6, note: future), heldFor: .zero, now: time(6)).isEmpty)
    }

    @Test func aCallForHelpThatGoesOnIsAnnouncedOnce() {
        var roster = GroupRoster()
        let help = GroupMessage.SentNote(kind: .help), fuel = GroupMessage.SentNote(kind: .fuel)
        _ = roster.receive(message(1), heldFor: .zero, now: time(0))
        var heard: [GroupRoster.Event] = []
        for (sent, note) in [help, help, fuel, fuel, help].enumerated() {
            heard += roster.receive(message(Int64(sent + 2), note: note), heldFor: .zero, now: time(Double(sent)))
        }
        #expect(heard == [.note(ravi, "Ravi", .help), .note(ravi, "Ravi", .fuel)])
        #expect(roster.receive(message(9, note: .init(kind: .allGood)), heldFor: .seconds(300), now: time(9)) == [.note(ravi, "Ravi", .allGood)],
                "old news, but not of a call that is still on screen")
        #expect(roster.receive(message(10, note: .init(kind: .allGood)), heldFor: .seconds(300), now: time(10)).isEmpty)
    }

    @Test func theNewestMeetingPointWins() {
        var roster = GroupRoster()
        _ = roster.receive(message(1), heldFor: .zero, now: time(0))
        #expect(roster.receive(message(2, meet: .init(at: at(0, 500), by: "Ravi", set: 50)), heldFor: .zero, now: time(1)) == [.meet("Ravi")])
        roster.setMeet(.init(at: at(0, 900), by: "Me", set: 40))
        #expect(roster.meet?.at == at(0, 900) && roster.meet?.set == 51, "beats a phone whose clock runs ahead")
        #expect(roster.receive(message(3, meet: .init(at: at(0, 500), by: "Ravi", set: 50)), heldFor: .zero, now: time(2)).isEmpty)
        #expect(roster.receive(message(4, meet: .init(at: nil, by: "Ravi", set: 60)), heldFor: .zero, now: time(3)) == [.meetCleared("Ravi")])
        #expect(roster.meet?.at == nil)
    }

    @Test func gapsFollowTheRouteWhenBothAreOnIt() throws {
        let line = try #require(RouteLine(points: [at(0, 0), at(0, 2_000), at(2_000, 2_000)]))
        let me = LocationSample(coordinate: at(0, 1_500), horizontalAccuracy: 5, timestamp: .now, speed: 12, course: 0)
        let ahead = GroupGap(from: me, to: at(1_000, 2_010), route: (line, 1_500))
        #expect(ahead.side == .ahead && ahead.alongRoute && abs(ahead.metres - 1_500) < 5)
        let behind = GroupGap(from: me, to: at(0, 200), route: (line, 1_500))
        #expect(behind.side == .behind && abs(behind.metres - 1_300) < 5)
        let off = GroupGap(from: me, to: at(-3_000, 1_500), route: (line, 1_500))
        #expect(off.side == nil && !off.alongRoute, "off to the side is neither")
        #expect(GroupGap(from: me, to: at(0, -500), route: nil).side == .behind)
        var parked = me
        parked.speed = 0
        #expect(GroupGap(from: parked, to: at(0, -500), route: nil).side == nil)
    }

    @Test func theLargestPlanFitsInOneMessageAndSurvivesTheTrip() throws {
        let place = Coordinate(latitude: -12.123456789, longitude: -177.123456789)!
        let label = String(repeating: "ಕ", count: 60)
        var full = message(Int64(1_800_000_000_000), at: place, note: .init(kind: .allGood),
                           meet: .init(at: place, by: label, set: 1_800_000_000_000))
        full.name = GroupMessage.cleaned(label)
        full.role = GroupMessage.Role.sweep.rawValue
        full.plan = .init(places: (0...Itinerary.maxStops).map { _ in .init(at: place, label: label) },
                          by: GroupMessage.cleaned(label), set: 1_800_000_000_000)
        let sealed = try full.sealed(for: invite)
        #expect(sealed.count <= GroupMessage.maxSealedLength, "\(sealed.count)")
        let opened = try #require(GroupMessage.open(frame: "0 " + sealed, invite: invite, now: today)).message
        #expect(opened.plan == full.plan && opened.plan!.places[0].at.distance(to: place) < 2)
    }

    @Test func plansAreOfferedOnceAndTheNewestWins() {
        var roster = GroupRoster()
        func plan(_ set: Int64) -> GroupMessage.Plan { .init(places: [.init(at: at(0, 0), label: "Nandi")], by: "Ravi", set: set) }
        var first = message(1)
        first.plan = plan(50)
        first.role = "lead"
        #expect(roster.receive(first, heldFor: .zero, now: time(0)) == [.joined("Ravi"), .plan("Ravi")])
        #expect(roster.riders[0].role == .lead)
        var again = message(2)
        again.plan = plan(50)
        #expect(roster.receive(again, heldFor: .zero, now: time(1)).isEmpty)
        #expect(roster.receive(message(3), heldFor: .zero, now: time(2)).isEmpty && roster.plan == plan(50), "kept between messages")
        #expect(roster.offer(plan(10)).set == 51 && roster.plan == nil)
    }

    @Test func namesAreShortInBytesTooWithoutBreakingACharacter() {
        let family = "👨‍👩‍👧‍👦"
        let name = GroupMessage.cleaned(String(repeating: family, count: 24))
        #expect(name.utf8.count <= GroupMessage.maxNameBytes && name.allSatisfy { String($0) == family } && !name.isEmpty)
        #expect(GroupMessage.cleaned(String(repeating: "ಕ", count: 24)).count == 24)
    }

    @Test func thePlanFitsEvenWithTheLongestNames() throws {
        let place = Coordinate(latitude: -12.123456789, longitude: -177.123456789)!
        let name = GroupMessage.cleaned(String(repeating: "👨‍👩‍👧‍👦", count: 24))
        var full = message(1_800_000_000_000, at: place, note: .init(kind: .allGood), meet: .init(at: place, by: name, set: 1_800_000_000_000))
        full.name = name
        full.role = GroupMessage.Role.sweep.rawValue
        full.plan = .init(places: (0...Itinerary.maxStops).map { _ in .init(at: place, label: String(repeating: "\"", count: 60)) },
                          by: name, set: 1_800_000_000_000)
        #expect(try full.sealed(for: invite).count <= GroupMessage.maxSealedLength)
    }

    /// Pins survive a normal message round trip with coordinates rounded for sharing.
    @Test func hazardsRoundTripAndOlderMessagesHaveNoField() throws {
        let place = Coordinate(latitude: 12.1234567, longitude: 77.1234567)!
        let pin = GroupMessage.Hazard(kind: .pothole, at: place, age: 12)
        var sent = message(1_800_000_000_000)
        sent.hazards = [pin]
        let opened = try #require(GroupMessage.open(frame: "0 " + sent.sealed(for: invite), invite: invite, now: today)).message
        #expect(opened.hazards == [pin] && pin.at.latitude == 12.12346 && pin.at.longitude == 77.12346)
        let older = message(1_800_000_000_000)
        let data = try JSONEncoder().encode(older)
        let object = try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
        let decoded = try JSONDecoder().decode(GroupMessage.self, from: data)
        #expect(object["hazards"] == nil && decoded.hazards == nil)
    }

    /// Unknown kinds and expired or negative ages do not hide valid pins.
    @Test func onlyKnownRecentHazardsAreKept() throws {
        var unknown = GroupMessage.Hazard(kind: .pothole, at: at(0, 0), age: 1)
        unknown.kind = "future"
        let valid = (0..<5).map { GroupMessage.Hazard(kind: .gravel, at: at(0, Double($0)), age: Double($0)) }
        let bad = [GroupMessage.Hazard(kind: .water, at: at(0, 0), age: -1),
                   GroupMessage.Hazard(kind: .police, at: at(0, 0), age: 1_801)]
        var sent = message(1_800_000_000_000)
        sent.hazards = [unknown] + bad + valid
        let opened = try #require(GroupMessage.open(frame: "0 " + sent.sealed(for: invite), invite: invite, now: today)).message
        #expect(opened.hazards == Array(valid.prefix(4)))
    }

    /// One malformed pin, including null, must not discard the rider or later pins.
    @Test func malformedHazardsDoNotHideTheRider() throws {
        let id = UUID()
        let json = """
        {"v":1,"rider":"\(ravi.uuidString)","sent":5,"name":"Ravi",
         "position":{"at":{"latitude":12.97,"longitude":77.59},"accuracy":5,"age":0},
         "hazards":[{"id":"\(UUID().uuidString)","kind":"water","at":{"latitude":999,"longitude":0},"age":1},null,
                    {"id":"\(id.uuidString)","kind":"roadblock","at":{"latitude":12.97,"longitude":77.59},"age":2}]}
        """
        let decoded = try JSONDecoder().decode(GroupMessage.self, from: Data(json.utf8))
        #expect(decoded.rider == ravi && decoded.position != nil && decoded.hazards?.map(\.id) == [id])
    }

    /// The first copy fixes a pin's age and owner, and it outlives its rider.
    @Test func hazardPinsKeepTheirFirstCopyUntilExpiry() throws {
        var roster = GroupRoster()
        let pin = GroupMessage.Hazard(kind: .roadblock, at: at(0, 100), age: 10)
        var first = message(1)
        first.hazards = [pin]
        let events = roster.receive(first, heldFor: .seconds(20), now: time(100))
        #expect(events.contains(.hazard(pin.id, by: "Ravi", kind: .roadblock)))
        let saved = try #require(roster.hazards.first)
        #expect(saved.markedAt == time(70) && saved.by == "Ravi")
        var changed = pin
        changed.at = at(0, 500)
        var again = message(2)
        again.hazards = [changed]
        #expect(roster.receive(again, heldFor: .zero, now: time(110)).isEmpty)
        #expect(roster.hazards.first == saved)
        _ = roster.receive(message(3, leaving: true), heldFor: .zero, now: time(120))
        #expect(roster.riders.isEmpty && roster.hazards == [saved])
        roster.prune(now: time(1_870))
        #expect(roster.hazards.isEmpty)
    }

    /// Old pins can be shown without a new announcement, and the roster is bounded.
    @Test func oldHazardsAreQuietAndTheRosterIsBounded() {
        var roster = GroupRoster()
        let old = GroupMessage.Hazard(kind: .water, at: at(0, 100), age: 601)
        var first = message(1)
        first.hazards = [old]
        #expect(roster.receive(first, heldFor: .zero, now: time(1_000)) == [.joined("Ravi")])
        #expect(roster.hazards.count == 1)
        for i in 2...70 {
            var next = message(Int64(i))
            next.hazards = [GroupMessage.Hazard(kind: .gravel, at: at(0, Double(i)), age: 0)]
            _ = roster.receive(next, heldFor: .zero, now: time(1_000 + Double(i)))
        }
        #expect(roster.hazards.count == 64)
    }
}
