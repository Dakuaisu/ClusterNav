import Foundation
import MapKit
import RideCore
import Testing
@testable import ClusterNav

@MainActor
private final class ReusableAnnotationMap: MKMapView {
    var reusable: [String: MKAnnotationView] = [:]

    override func dequeueReusableAnnotationView(withIdentifier identifier: String) -> MKAnnotationView? {
        reusable.removeValue(forKey: identifier)
    }
}

/// Two complete app models in one group, each on its own virtual clock.
@MainActor
struct GroupRideFlowTests {
    let relay = FakeRelay()
    let me: RideHarness
    let friend: RideHarness
    let start = Coordinate(latitude: 12.97, longitude: 77.59)!

    init() throws {
        me = RideHarness(relay: relay)
        friend = RideHarness(relay: relay)
        me.model.group.name = "Asha"
        friend.model.group.name = "Ravi"
    }

    private func north(_ metres: Double) -> Coordinate {
        Coordinate(latitude: start.latitude + metres / 110_574, longitude: start.longitude)!
    }

    private func move(_ h: RideHarness, to place: Coordinate, speed: Double = 12) {
        h.spy.shareHandler?(LocationSample(coordinate: place, horizontalAccuracy: 5, timestamp: h.clock.wallNow,
                                           speed: speed, course: 0))
    }

    @Test(arguments: [true, false]) func aPoorPositionDoesNotLoseACallForHelp(old: Bool) throws {
        try joinBoth()
        let sample = LocationSample(coordinate: start, horizontalAccuracy: old ? 5 : 10_001,
                                    timestamp: me.clock.wallNow.addingTimeInterval(old ? -86_401 : 0))
        me.model.group.moved(to: sample)
        me.model.group.say(.help)
        #expect(friend.model.group.someoneNeedsHelp)
    }

    @Test func aRestartWithAnEarlierClockCanStillBeHeard() throws {
        try joinBoth()
        me.clock.advance(by: .seconds(120))
        me.model.group.say(.fuel)
        me.groupTransport.drop()
        let restarted = RideHarness(storage: me.storage, defaults: me.defaults, relay: relay)
        restarted.model.rejoinGroup()
        restarted.model.group.say(.help)
        #expect(friend.model.group.someoneNeedsHelp)
    }

    @Test func aLongPlanDoesNotWaitForEver() throws {
        me.model.group.name = String(repeating: "🏍", count: 24)
        try joinBoth()
        let far = try #require(Coordinate(latitude: -12.12345678912345, longitude: -177.12345678912345))
        me.model.group.moved(to: LocationSample(coordinate: far, horizontalAccuracy: 12.34567891234567,
                                               timestamp: me.clock.wallNow, speed: 12.34567891234567, course: 123.4567891234567))
        me.model.group.meet(at: far)
        me.model.group.role = .sweep
        me.model.group.say(.help)
        me.model.group.offer((0...Itinerary.maxStops).map { _ in .init(at: far, label: String(repeating: "\"", count: 24)) })
        wait(12)
        #expect(!me.model.group.planIsWaiting)
        #expect(friend.model.group.someoneNeedsHelp)
    }

    private func wait(_ seconds: Int) {
        for _ in 0..<seconds {
            me.timers.advance(by: .seconds(1))
            friend.timers.advance(by: .seconds(1))
        }
    }

    private func joinBoth() throws {
        me.model.startGroup()
        let secret = try #require(me.model.group.link?.fragment)
        friend.model.handleOpenURL(try #require(URL(string: "n250ride://group#\(secret)")))
        friend.model.joinGroup(try #require(friend.model.group.offered))
        move(me, to: start)
        move(friend, to: north(-500))
        wait(3)
    }

    /// It follows the red banner on the phone, also when no route is being ridden.
    @Test func aCallForHelpShowsOnTheDisplayUntilItIsTakenBack() throws {
        // The display connects afterwards: a link is given up when a write goes unanswered, and joining takes seconds.
        try joinBoth()
        let transport = RecordingTransport(), driver = try #require(ClusterProfile.openHUD.driver(name: "OpenHUD"))
        let pump = me.model.bike.installValidatedLink(transport, info: .init(navigationWriteMode: .withResponse, statusWriteMode: nil, maximumWriteLength: 20), driver: driver)
        func help() throws -> Bool {
            for _ in 0..<5 {
                wait(1)
                while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) }
            }
            return try #require(transport.writes.last { $0[0] == 3 }).last == 0x08
        }
        #expect(try !help())
        friend.model.group.say(.help)
        #expect(try help() && me.model.group.someoneNeedsHelp)
        friend.model.group.say(.allGood)
        #expect(try !help())
        friend.model.group.say(.help)
        #expect(try help())
        me.model.group.dismissBanner()
        #expect(try !help(), "seen and dismissed")
    }
    #if DEBUG
    /// The UI-test relay answers in process and never opens a network connection.
    @Test func loopbackTransportAcknowledgesWithoutARelay() throws {
        let transport = LoopbackGroupTransport()
        var events: [String] = []
        transport.onOpen = { events.append("open") }
        transport.onText = { events.append($0) }
        transport.onAlive = { events.append("ping \($0)") }
        transport.connect(to: try #require(URL(string: "wss://example.invalid/room")))
        transport.send("keep 0123456789abcdefmore")
        transport.ping(4)
        transport.close(after: nil)
        transport.send("ignored")
        #expect(events == ["open", "relay 2", "got 0123456789abcdef", "ping 4"])
    }
#endif

    /// An invitation must not be visible in the app switcher's inactive scene.
    @Test func anInactiveInvitationDoesNotRevealItsCode() {
        #expect(InviteCode.revealsCode(in: .active))
        #expect(!InviteCode.revealsCode(in: .inactive))
        #expect(!InviteCode.revealsCode(in: .background))
    }

    @Test func friendsAppearOnEachOthersMapsWithHeadingAndDistance() throws {
        try joinBoth()
        #expect(me.model.group.riders.map(\.name) == ["Ravi"] && friend.model.group.riders.map(\.name) == ["Asha"])
        #expect(me.spy.markers.first?.coordinate == north(-500) && me.spy.markers.first?.course == 0)
        #expect(me.spy.markers.first?.detail == "500 m behind" && friend.spy.markers.first?.detail == "500 m ahead")
        move(friend, to: north(-300))
        wait(2)
        #expect(me.spy.markers.first?.coordinate == north(-300))
        #expect(me.groupTransport.sent.allSatisfy { !$0.contains("Asha") })
    }

    /// A clock tick alone does not change what is drawn on the map.
    @Test func unchangedGroupTicksDoNotRefreshTheMap() {
        var changes = 0
        me.model.group.onMapChange = { changes += 1 }
        me.model.startGroup()
        wait(6)
        #expect(changes == 0)
        me.model.group.meet(at: start)
        #expect(changes == 1)
        wait(4)
        #expect(changes == 1, "the meeting point was already shown")
        me.model.group.meet(at: nil)
        #expect(changes == 2)
    }

    /// A friend's marker still changes when their last position becomes stale.
    @Test func aStaleGroupMarkerStillRefreshesTheMap() throws {
        try joinBoth()
        var changes = 0
        me.model.group.onMapChange = { changes += 1 }
        friend.groupTransport.drop()
        wait(30)
        #expect(me.model.group.markers.first?.stale == true && changes > 0)
        let marker = try #require(me.model.group.markers.first)
        #expect(marker.name.contains("Rider"))
        #expect(marker.detail.contains("last known"))
        #expect(marker.detail.contains("500 m"))
    }

    /// Map annotations should reuse views without carrying the previous rider's state.
    @Test func groupAnnotationViewsAreReusedAndReconfigured() throws {
        let map = ReusableAnnotationMap(), layer = GroupMapLayer(map: map)
        let first = FriendAnnotation(GroupMarker(id: UUID(), name: "Asha", detail: "Seen 1 min ago", slot: 0,
                                                 coordinate: start, course: nil, stale: true))
        let friendView = layer.view(for: first)
        let friendID = try #require(friendView.reuseIdentifier)
        map.reusable[friendID] = friendView
        let next = FriendAnnotation(GroupMarker(id: UUID(), name: "Ravi", detail: "500 m ahead", slot: 1,
                                                coordinate: north(500), course: 90, stale: false))
        let reusedFriend = layer.view(for: next)
        #expect(reusedFriend === friendView && (reusedFriend.annotation as AnyObject?) === next)
        #expect(reusedFriend.alpha == 1 && reusedFriend.accessibilityLabel == "Ravi, 500 m ahead")

        let meeting = MeetingPointAnnotation(start), meetingView = layer.view(for: meeting)
        let meetingID = try #require(meetingView.reuseIdentifier)
        #expect(meetingID != friendID)
        map.reusable[meetingID] = meetingView
        let nextMeeting = MeetingPointAnnotation(north(100)), reusedMeeting = layer.view(for: nextMeeting)
        #expect(reusedMeeting === meetingView && (reusedMeeting.annotation as AnyObject?) === nextMeeting)
    }

    /// Hazard markers appear, reuse their view and disappear when the pin expires.
    @Test func hazardAnnotationsAreShownRemovedAndReused() throws {
        var roster = GroupRoster()
        let first = GroupMessage.Hazard(kind: .pothole, at: start, age: 0)
        roster.addHazard(first, by: "Ravi", rider: UUID(), heldFor: .zero, now: me.clock.now)
        let pin = try #require(roster.hazards.first)
        let map = ReusableAnnotationMap(), layer = GroupMapLayer(map: map)
        layer.showHazards([pin])
        let annotation = try #require(map.annotations.compactMap { $0 as? HazardAnnotation }.first)
        let view = layer.view(for: annotation)
        let identifier = try #require(view.reuseIdentifier)
        #expect(view.image != nil && view.canShowCallout)
        map.reusable[identifier] = view
        let reused = layer.view(for: HazardAnnotation(pin))
        #expect(reused === view)
        for kind in GroupMessage.HazardKind.allCases {
            var each = GroupRoster()
            each.addHazard(.init(kind: kind, at: start, age: 0), by: "Ravi", rider: UUID(), heldFor: .zero, now: me.clock.now)
            let candidate = HazardAnnotation(try #require(each.hazards.first))
            let marker = layer.view(for: candidate)
            #expect((marker.annotation as AnyObject?) === candidate && candidate.title != nil)
            #expect(marker.image != nil)
            #expect(marker.bounds.width >= 44 && marker.bounds.height >= 44)
            #expect(marker.canShowCallout)
        }
        layer.showHazards([])
        #expect(map.annotations.compactMap { $0 as? HazardAnnotation }.isEmpty)
    }

    /// The app forwards its own pins to the provider and clears them on leaving.
    @Test func hazardPinsReachTheMapProvider() {
        me.model.startGroup()
        move(me, to: start)
        #expect(me.model.group.mark(.water))
        #expect(me.spy.hazards.count == 1 && me.spy.hazards.first?.kind == .water)
        me.model.group.leave()
        #expect(me.spy.hazards.isEmpty)
    }

    /// A recycled view must not expose the old rider before it is configured again.
    @Test func aFriendAnnotationClearsItsTransientStateForReuse() throws {
        let marker = GroupMarker(id: UUID(), name: "Asha", detail: "Seen 1 min ago", slot: 0,
                                 coordinate: start, course: 90, stale: true)
        let view = FriendAnnotationView(annotation: FriendAnnotation(marker))
        view.show(marker, mapHeading: 0)
        view.prepareForReuse()
        let disc = try #require(view.subviews.compactMap { $0 as? UIImageView }.first)
        let label = try #require(view.subviews.compactMap { $0 as? UILabel }.first)
        #expect(view.alpha == 1 && view.accessibilityLabel == nil && !view.isAccessibilityElement)
        #expect(disc.image == nil && disc.backgroundColor == nil && disc.transform == .identity && label.text == nil)
    }

    @Test func openingALinkSharesNothingUntilJoining() throws {
        me.model.startGroup()
        let link = try #require(me.model.group.link)
        friend.model.handleIncoming("Ride with us \(link.absoluteString)")
        #expect(friend.model.showingGroup && friend.model.group.offered != nil)
        #expect(friend.spy.shareHandler == nil && friend.groupTransport.connects == 0 && friend.model.inbox.items.isEmpty)
    }

    @Test func aNameAndARelayAreNeeded() {
        me.model.group.name = "  "
        me.model.startGroup()
        #expect(!me.model.group.isActive && me.spy.shareHandler == nil)
        let bare = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil,
                                                            liveNavigationAuthorized: false, provenStatusProfile: nil),
                            defaults: UserDefaults(suiteName: "bare-\(UUID())")!, provider: SpyProvider(),
                            dependencies: .virtual(ManualRideTimers(clock: ManualClock())))
        #expect(bare.groupBlocker != nil)
    }

    @Test func endingTheRideStopsSharingAndSaysGoodbye() throws {
        me.startRide()
        try joinBoth()
        me.model.stopNavigation()
        #expect(!me.model.group.isActive && me.spy.shareHandler == nil && me.spy.markers.isEmpty)
        #expect(friend.model.group.riders.isEmpty && friend.model.group.banner?.text == "Asha left the group")
        let sent = me.groupTransport.sent.count
        wait(30)
        #expect(me.groupTransport.sent.count == sent && me.groupTransport.connects == 1, "no more is sent after leaving")
        me.model.rejoinGroup()
        wait(3)
        #expect(friend.model.group.riders.count == 1)
    }

    @Test func cancellingAPreviewKeepsTheGroup() throws {
        try joinBoth()
        me.model.propose(me.office, label: "Office")
        me.model.confirmDestination(label: "Office", saveAsFavourite: nil)
        me.spy.pendingRoute?(.success(me.spy.options))
        me.model.cancelPreview()
        #expect(me.model.group.isActive)
    }

    @Test func aFriendWithoutSignalFadesInsteadOfLookingLive() throws {
        try joinBoth()
        friend.groupTransport.drop()
        wait(30)
        let marker = try #require(me.spy.markers.first)
        #expect(marker.stale && marker.course == nil && marker.detail.hasPrefix("Seen "))
    }

    @Test func aLostConnectionIsRetriedWithBackoffAndRecovers() throws {
        try joinBoth()
        me.groupTransport.reachable = false
        me.groupTransport.drop()
        me.groupTransport.onClose?(nil)
        #expect(me.model.group.connection == .offline)
        wait(2)
        #expect(me.model.group.connection == .connecting)
        me.groupTransport.reachable = true
        wait(20)
        move(me, to: north(100))
        wait(3)
        #expect(me.model.group.connection == .online && !(friend.spy.markers.first?.stale ?? true))
        #expect(me.groupTransport.connects <= 4)
    }

    @Test func aSilentConnectionIsReplaced() throws {
        me.model.startGroup()
        me.groupTransport.answers = false
        wait(50)
        #expect(me.groupTransport.connects == 2)
    }

    @Test func notesAreShownAndSpokenOnceButNeverOverADirection() throws {
        try joinBoth()
        friend.model.group.say(.fuel)
        #expect(me.model.group.banner?.text == "Ravi: stopping for fuel" && me.speech.texts == ["Ravi: stopping for fuel"])
        wait(20)
        #expect(me.speech.texts.count == 1 && me.model.group.banner == nil)
        friend.model.group.say(.help)
        wait(20)
        #expect(me.model.group.banner?.urgent == true, "a call for help stays")
    }

    /// Essential still speaks a friend's call for help but not ordinary group news.
    @Test func essentialStyleKeepsGroupHelpAndSilencesRoutineNotes() throws {
        try joinBoth()
        me.model.voiceStyle = .essential
        friend.model.group.say(.fuel)
        #expect(me.model.group.banner?.text == "Ravi: stopping for fuel" && me.speech.texts.isEmpty)
        friend.model.group.say(.help)
        #expect(me.speech.texts == ["Ravi: needs help"])
    }

    /// The group voice switch also silences calls for help, as its footer says.
    @Test func turningOffGroupNewsAlsoSilencesHelp() throws {
        try joinBoth()
        me.model.speaksGroupNews = false
        friend.model.group.say(.help)
        #expect(me.model.group.banner?.urgent == true && me.speech.texts.isEmpty)
    }

    /// Arrivals are opt-in, spoken once, and use the chosen voice language.
    @Test(arguments: [SpeechLanguage.english, .spanish]) func arrivalsAreOptInAndSpokenInTheVoiceLanguage(_ language: SpeechLanguage) throws {
        try joinBoth()
        me.speech.language = language
        #expect(!me.model.group.announcesArrivals)
        me.model.group.meet(at: north(-500))
        move(friend, to: north(-500), speed: 0)
        wait(12)
        #expect(me.speech.texts.isEmpty)
        me.model.group.announcesArrivals = true
        wait(2)
        #expect(me.speech.texts == [language == .spanish ? "Ravi llegó al punto de encuentro" : "Ravi reached the meeting point"])
        me.speech.finish()
        wait(12)
        #expect(me.speech.texts.count == 1)
    }

    /// A rider's own remaining stop can trigger the same arrival callout.
    @Test func aFriendAtTheRidersStopIsAnnounced() throws {
        me.startRide(stop: me.fuel)
        try joinBoth()
        me.model.group.announcesArrivals = true
        move(friend, to: me.fuel.coordinate, speed: 0)
        wait(12)
        #expect(me.speech.texts == ["Ravi reached Fuel"])
    }

    /// Offered and received group plans both supply places for arrivals.
    @Test(arguments: [true, false]) func aGroupPlanSuppliesArrivalPlaces(_ offeredHere: Bool) throws {
        try joinBoth()
        me.model.group.announcesArrivals = true
        let places = [GroupMessage.Plan.Place(at: north(-500), label: "Fuel")]
        if offeredHere { me.model.group.offer(places) } else { friend.model.group.offer(places); me.speech.finish() }
        move(friend, to: north(-500), speed: 0)
        wait(12)
        #expect(me.speech.texts.last == "Ravi reached Fuel")
    }

    /// The opt-in survives reopening the app and is off for a fresh installation.
    @Test func theArrivalSettingIsKept() {
        #expect(!me.model.group.announcesArrivals)
        me.model.group.announcesArrivals = true
        #expect(RideHarness(defaults: me.defaults).model.group.announcesArrivals)
    }

    /// A mark needs a position, and a second glove tap within three seconds is ignored.
    @Test func hazardMarksNeedAPositionAndIgnoreDoubleTaps() throws {
        me.model.startGroup()
        #expect(!me.model.group.mark(.pothole))
        move(me, to: start)
        #expect(me.model.group.mark(.pothole))
        #expect(!me.model.group.mark(.water))
        wait(3)
        #expect(me.model.group.mark(.water))
        let invite = try #require(me.model.group.link.flatMap { GroupInvite(message: $0.absoluteString) })
        let frame = try #require(me.groupTransport.sent.last)
        let message = try #require(GroupMessage.open(frame: "0 " + frame.replacingOccurrences(of: "keep ", with: ""),
                                                     invite: invite, now: me.clock.wallNow)).message
        #expect(message.hazards?.map(\.kind) == ["water", "pothole"])
    }

    /// Without GPS the last place may be a kilometre back.
    @Test func anOldPositionCannotBeMarked() {
        me.model.startGroup()
        move(me, to: start)
        wait(6)
        #expect(!me.model.group.mark(.pothole) && me.model.group.roster.hazards.isEmpty)
        #expect(me.model.group.banner?.text == "No current position. Nothing was marked.")
        move(me, to: start, speed: 0)
        wait(20)
        #expect(me.model.group.mark(.pothole), "standing still, new positions may not come")
        move(me, to: start, speed: 0)
        wait(31)
        #expect(!me.model.group.mark(.gravel))
    }

    @Test func aCallForHelpTakenBackWhileWaitingIsNotSpoken() throws {
        try joinBoth()
        me.model.group.speak = { [voice = me.model.voice] line, importance, relevant in
            voice.announce(line, importance: importance, whileRelevant: relevant)
        }
        me.model.voice.announce(SpokenLine("Something long.", ""))
        #expect(friend.model.group.say(.help))
        wait(3)
        #expect(me.model.group.someoneNeedsHelp)
        #expect(friend.model.group.say(.allGood))
        wait(3)
        #expect(!me.model.group.someoneNeedsHelp)
        me.speech.finish()
        #expect(!me.speech.texts.contains { $0.contains("needs help") } && me.speech.texts.last == "Ravi: all good")
    }

    @Test func aHazardPassedWhileWaitingIsNotSpoken() throws {
        try joinBoth()
        move(me, to: start)
        me.model.group.speak = { [voice = me.model.voice] line, importance, relevant in
            voice.announce(line, importance: importance, whileRelevant: relevant)
        }
        me.model.voice.announce(SpokenLine("Something long.", ""))
        move(friend, to: north(100), speed: 0)
        #expect(friend.model.group.mark(.gravel))
        move(me, to: north(150))
        me.speech.finish()
        #expect(me.speech.texts == ["Something long."])
    }

    /// A full shared plan and four pins still send within the relay's message limit.
    @Test func fourHazardsAndTheLongestPlanFallBackToAFittingMessage() throws {
        me.model.group.name = String(repeating: "👨‍👩‍👧‍👦", count: 24)
        me.model.startGroup()
        move(me, to: start)
        me.model.group.meet(at: start)
        me.model.group.say(.fuel)
        me.model.group.role = .sweep
        for kind in [GroupMessage.HazardKind.pothole, .gravel, .water, .roadblock] {
            move(me, to: start)
            #expect(me.model.group.mark(kind))
            wait(3)
        }
        let invite = try #require(me.model.group.link.flatMap { GroupInvite(message: $0.absoluteString) })
        let before = try #require(me.groupTransport.sent.last)
        let previous = try #require(GroupMessage.open(frame: "0 " + before.replacingOccurrences(of: "keep ", with: ""),
                                                      invite: invite, now: me.clock.wallNow)).message
        let hazards = try #require(previous.hazards)
        #expect(hazards.count == 4)
        let labels = (0...Itinerary.maxStops).map { _ in GroupMessage.Plan.Place(at: start, label: String(repeating: "\"", count: 60)) }
        me.model.group.offer(labels)
        let frame = try #require(me.groupTransport.sent.last)
        let payload = frame.hasPrefix("keep ") ? String(frame.dropFirst(5)) : frame
        let sent = try #require(GroupMessage.open(frame: "0 " + payload, invite: invite, now: me.clock.wallNow)).message
        var full = sent
        full.plan = me.model.group.offeredPlan
        full.hazards = hazards
        #expect(try full.sealed(for: invite).count > GroupMessage.maxSealedLength)
        var newest = full
        newest.hazards = Array(hazards.prefix(1))
        let newestFits = try newest.sealed(for: invite).count <= GroupMessage.maxSealedLength
        #expect(payload.count <= GroupMessage.maxSealedLength && sent.plan != nil)
        #expect(sent.hazards?.count ?? 0 == (newestFits ? 1 : 0))
    }

    /// The plan is sent again and again until the relay has it, and there is no room for the pins beside it.
    @Test func pinsAndALongPlanTakeTurns() throws {
        me.model.group.name = String(repeating: "👨‍👩‍👧‍👦", count: 24)
        me.model.startGroup()
        move(me, to: start, speed: 0)
        let invite = try #require(me.model.group.link.flatMap { GroupInvite(message: $0.absoluteString) })
        me.model.group.offer((0...Itinerary.maxStops).map { _ in .init(at: start, label: String(repeating: "\"", count: 60)) })
        for kind in [GroupMessage.HazardKind.pothole, .gravel, .water, .roadblock] {
            move(me, to: start, speed: 0)
            #expect(me.model.group.mark(kind))
            wait(3)
        }
        let before = me.groupTransport.sent.count
        wait(12)
        let sent = me.groupTransport.sent.dropFirst(before).compactMap { frame in
            GroupMessage.open(frame: "0 " + frame.replacingOccurrences(of: "keep ", with: ""), invite: invite, now: me.clock.wallNow)?.message
        }
        #expect(sent.contains { $0.hazards?.count == 4 } && sent.contains { $0.plan != nil }, "\(sent.map { ($0.plan != nil, $0.hazards?.count ?? 0) })")
    }

    /// Marks made offline say they will be sent after the connection returns.
    @Test func anOfflineHazardExplainsWhenItWillBeSent() {
        me.model.startGroup()
        move(me, to: start)
        me.groupTransport.drop()
        me.groupTransport.onClose?(nil)
        #expect(me.model.group.mark(.gravel))
        #expect(me.model.group.banner?.text.contains("when you're back online") == true)
    }

    /// Pins carry their elapsed age and stop being sent after thirty minutes.
    @Test func markedHazardsAgeAndExpire() throws {
        me.model.startGroup()
        move(me, to: start)
        #expect(me.model.group.mark(.pothole))
        let invite = try #require(me.model.group.link.flatMap { GroupInvite(message: $0.absoluteString) })
        func latest() throws -> GroupMessage {
            let frame = try #require(me.groupTransport.sent.last)
            return try #require(GroupMessage.open(frame: "0 " + frame.replacingOccurrences(of: "keep ", with: ""),
                                                 invite: invite, now: me.clock.wallNow)).message
        }
        me.clock.advance(by: .seconds(10))
        me.model.group.say(.fuel)
        #expect(try latest().hazards?.first?.age == 10)
        me.clock.advance(by: .seconds(1_790))
        me.model.group.say(.wait)
        #expect(try latest().hazards == nil)
    }

    /// A friend's pin is shown on both phones and announced once when approached.
    @Test func aFriendsHazardIsAnnouncedOnApproachOnce() throws {
        try joinBoth()
        move(friend, to: north(100), speed: 0)
        #expect(friend.model.group.mark(.pothole))
        #expect(me.model.group.roster.hazards.count == 1 && friend.model.group.roster.hazards.count == 1)
        #expect(me.speech.texts == ["Ravi marked a pothole ahead"])
        me.speech.finish()
        move(me, to: start)
        #expect(me.speech.texts.last == "Pothole in 100 metres, marked by Ravi.")
        me.speech.finish()
        move(me, to: north(10))
        #expect(me.speech.texts.count == 2)
    }

    /// A newly received pin behind the rider is shown but not spoken as ahead.
    @Test func aHazardBehindIsNotSpokenOnFirstSight() throws {
        try joinBoth()
        move(friend, to: north(-100), speed: 0)
        #expect(friend.model.group.mark(.roadblock))
        #expect(me.model.group.banner?.text == "Ravi marked a roadblock" && me.speech.texts.isEmpty)
    }

    /// The glove picker closes after six seconds or as soon as a mark is made.
    @Test func hazardPickerUsesVirtualTimeAndClosesAfterMarking() throws {
        try joinBoth()
        me.model.openHazardPicker()
        #expect(me.model.showingHazardPicker)
        wait(5)
        #expect(me.model.showingHazardPicker)
        wait(1)
        #expect(!me.model.showingHazardPicker)
        me.model.openHazardPicker()
        move(me, to: start)
        #expect(me.model.markHazard(.water) && !me.model.showingHazardPicker)
        #expect(friend.model.group.roster.hazards.contains { $0.kind == .water })
    }

    /// Reopening restarts the deadline, and leaving the group closes the picker.
    @Test func hazardPickerRestartsItsDeadlineAndClosesOnLeaving() throws {
        me.model.openHazardPicker()
        #expect(!me.model.showingHazardPicker)
        try joinBoth()
        me.model.openHazardPicker()
        wait(3)
        me.model.openHazardPicker()
        wait(3)
        #expect(me.model.showingHazardPicker)
        me.model.group.leave()
        #expect(!me.model.showingHazardPicker)
    }

    /// Every voice hazard maps to the same kind as the glove tiles.
    @Test func spokenHazardsMapToTheirGroupKinds() {
        #expect(SpokenHazard.pothole.kind == .pothole && SpokenHazard.gravel.kind == .gravel)
        #expect(SpokenHazard.water.kind == .water && SpokenHazard.police.kind == .police && SpokenHazard.roadblock.kind == .roadblock)
    }

    @Test func anUrgentCallUpdatesTheCompanionWithoutAnotherPosition() throws {
        me.startRide()
        me.emit()
        try joinBoth()
        wait(3)
        #expect(me.model.companion.state.navigation == nil, "the last position has expired")
        var events: [CompanionFeed.Event] = []
        me.model.companion.onEvents = { events += $0 }
        friend.model.group.say(.help)
        let call = try #require(me.model.companion.state.calls.first)
        #expect(call.text == "Ravi: needs help" && events.contains(.groupSOS(call)))
        let count = events.count
        wait(2)
        #expect(events.count == count)
        friend.model.group.say(.allGood)
        #expect(me.model.companion.state.calls.isEmpty)
    }

    @Test func leavingTheGroupClearsTheCompanionCall() throws {
        me.startRide()
        me.emit()
        try joinBoth()
        friend.model.group.say(.help)
        #expect(!me.model.companion.state.calls.isEmpty)
        me.model.group.leave()
        #expect(me.model.group.companionCalls.isEmpty && me.model.companion.state.calls.isEmpty)
    }

    @Test func directionsCutGroupNewsAndNewsWaitsForDirections() {
        let speech = FakeSpeech()
        let voice = VoiceGuide(speech: speech, audio: FakeAudio())
        let session = SessionID()
        func turn(_ sequence: Int) -> NavigationSnapshot {
            NavigationSnapshot(session: session, generation: RouteGeneration(0), observedAt: MonotonicInstant(offset: .zero),
                               state: .active, step: GuidanceStep(maneuver: .turnLeft, distanceMetres: 250, sequence: sequence),
                               remainingMetres: 5_000, remainingSeconds: 600)
        }
        voice.announce(SpokenLine("Ravi: wait for me", ""))
        voice.handle(turn(1), eligible: true)
        #expect(speech.texts.count == 2 && speech.texts[1].contains("turn left") && speech.stops == 1)
        voice.announce(SpokenLine("Ravi: stopping for fuel", ""))
        #expect(speech.texts.count == 2)
        speech.finish()
        #expect(speech.texts.last == "Ravi: stopping for fuel")
    }

    @Test func aFriendFarBehindIsMentionedOnceUntilTheyCatchUp() throws {
        try joinBoth()
        func ride(_ metres: Double) { move(me, to: start); move(friend, to: north(-metres)); wait(10) }
        ride(2_600)
        #expect(me.speech.texts.isEmpty, "a red light is not falling behind")
        ride(2_650)
        ride(2_700)
        #expect(me.speech.texts == ["Ravi is 2.7 kilometres behind"])
        me.speech.finish()
        ride(400)
        ride(2_600)
        ride(2_650)
        ride(2_600)
        #expect(me.speech.texts.count == 2)
    }

    @Test func nobodyIsCalledFarAwayWhileThisPhoneHasNoPosition() throws {
        try joinBoth()
        friend.model.group.role = .lead
        wait(26)
        for _ in 0..<4 { move(friend, to: north(2_600)); wait(10) }
        #expect(me.speech.texts.isEmpty, "this rider may be right behind them")
        for _ in 0..<3 { move(me, to: start); move(friend, to: north(2_600)); wait(10) }
        #expect(me.speech.texts == ["You are 2.6 kilometres behind Ravi, the lead"])
    }

    @Test func aCallForHelpReachesAFriendWhoHadNoSignal() throws {
        try joinBoth()
        friend.groupTransport.reachable = false
        friend.groupTransport.drop()
        friend.groupTransport.onClose?(nil)
        me.model.group.say(.help)
        wait(300)
        friend.groupTransport.reachable = true
        friend.connectivity.set(true)
        wait(12)
        #expect(friend.model.group.banner?.text == "Asha: needs help")
    }

    @Test func aSecondCallForHelpDoesNotHideTheFirst() throws {
        try joinBoth()
        let third = RideHarness(relay: relay)
        third.model.group.name = "Meera"
        third.model.joinGroup(try #require(me.model.group.membership?.invite))
        for rider in [friend, third, friend] { rider.model.group.say(.help) }
        #expect(me.model.group.banner?.text == "Ravi: needs help\nMeera: needs help")
        friend.model.group.say(.allGood)
        #expect(me.model.group.banner?.text == "Meera: needs help" && me.model.group.banner?.urgent == true)
        third.model.group.say(.allGood)
        #expect(me.model.group.banner?.text == "Meera: all good")
    }

    /// Somebody may come out of a stretch without signal minutes later.
    @Test func aCallForHelpGoesOnAfterAnotherMessage() throws {
        try joinBoth()
        func newcomerSees() throws -> String? {
            let newcomer = RideHarness(relay: relay)
            newcomer.model.group.name = "Meera"
            newcomer.model.joinGroup(try #require(me.model.group.membership?.invite))
            defer { newcomer.model.group.leave() }
            return newcomer.model.group.banner.flatMap { $0.urgent ? $0.text : nil }
        }
        me.model.group.say(.help)
        wait(4)
        friend.model.group.dismissBanner()
        me.model.group.say(.pullOver)
        #expect(friend.model.group.banner?.text == "Asha: pulling over")
        wait(60)
        #expect(try newcomerSees() == "Asha: needs help" && friend.model.group.banner?.urgent != true, "once is enough for the others")
        me.model.group.say(.wait)
        me.model.group.say(.allGood)
        wait(60)
        #expect(try newcomerSees() == nil)
        me.model.group.say(.help)
        wait(4)
        me.model.group.say(.wait)
        wait(11 * 60)
        #expect(try newcomerSees() == nil, "ten minutes, as without the other message")
    }

    /// Or the friend goes looking for somebody who has long been fine.
    @Test func takingBackACallForHelpReachesAFriendWhoHadNoSignal() throws {
        try joinBoth()
        me.model.group.say(.help)
        #expect(friend.model.group.banner?.urgent == true)
        friend.groupTransport.reachable = false
        friend.groupTransport.drop()
        friend.groupTransport.onClose?(nil)
        me.model.group.say(.wait)
        me.model.group.say(.allGood)
        wait(4)
        me.model.group.say(.fuel)
        wait(180)
        friend.groupTransport.reachable = true
        friend.connectivity.set(true)
        wait(3)
        #expect(friend.model.group.banner?.text == "Asha: all good" && friend.model.group.banner?.urgent == false)
    }

    @Test func ridersWithTheSameNameAreToldApart() throws {
        try joinBoth()
        let other = RideHarness(relay: relay)
        other.model.group.name = "Ravi"
        other.model.joinGroup(try #require(me.model.group.membership?.invite))
        friend.model.group.say(.help)
        other.model.group.say(.help)
        #expect(me.model.group.banner?.text == "Ravi: needs help\nRavi: needs help")
        other.model.group.say(.allGood)
        #expect(me.model.group.banner?.text == "Ravi: needs help" && me.model.group.banner?.urgent == true, "the first one still does")
        friend.model.group.name = "Ravi K"
        friend.model.group.say(.allGood)
        #expect(me.model.group.banner?.text == "Ravi K: all good")
    }

    @Test func whatIsWrongWithAnInvitationIsSaid() throws {
        let group = me.model.group, invite = GroupInvite()
        me.model.handleOpenURL(try #require(URL(string: "n250ride://group?relay=relay.test#AAECAwQFBgcI")))
        #expect(me.model.showingGroup && group.offered == nil && group.problem?.contains("incomplete") == true)
        me.model.handleIncoming("Join us: \(invite.link(relayHost: "relay.test")).")
        #expect(group.offered == invite && group.problem == nil)
        group.dismissOffer()
        #expect(group.offered == nil && !group.isActive)
        me.model.handleIncoming(invite.link(relayHost: "other.test"))
        #expect(group.offered == invite && group.problem?.contains("another relay (other.test)") == true, "their own relay may have two names")
        me.model.joinGroup(invite)
        #expect(group.isActive && group.offered == nil && group.problem == nil)
        #expect(!me.model.openGroupLink("https://maps.apple.com/?ll=12.95,77.58") && !me.model.openGroupLink("n250ride://group"))
    }

    /// The sheet is open while the first position comes, and nobody else is in the group yet.
    @Test func meetingWhereIAmIsOfferedAsSoonAsThatIsKnown() async {
        me.model.startGroup()
        var changes = 0
        #expect(withObservationTracking { me.model.group.knowsPosition } onChange: { MainActor.assumeIsolated { changes += 1 } } == false)
        move(me, to: start)
        #expect(changes == 1 && me.model.group.knowsPosition && me.model.group.here == start)
        me.model.group.leave()
        #expect(!me.model.group.knowsPosition)
    }

    @Test func meetingWhereIAmNeedsACurrentPositionAndKeepsThePointSetBefore() {
        me.model.startGroup()
        move(me, to: start)
        me.model.group.meetHere()
        #expect(me.model.group.meetingPoint?.at == start && me.model.group.problem == nil)
        me.wait(60)
        me.model.group.meetHere()
        #expect(me.model.group.meetingPoint?.at == start && me.model.group.problem?.contains("No current position") == true)
    }

    /// Gloves tap twice, and the sheet takes a moment to close.
    @Test func aSecondTapDoesNotUndoTheFirst() throws {
        try joinBoth()
        friend.model.group.meet(at: friend.model.group.here)
        let place = try #require(me.model.group.meetingPoint?.at)
        me.model.showingGroup = true
        for _ in 0..<2 { me.model.rideToMeetingPoint(place) }
        #expect(me.model.stage == .choosing && !me.model.showingGroup, "waits for the sheet to close")
        me.model.groupSheetClosed()
        guard case .confirming(let pending) = me.model.stage else { Issue.record("\(me.model.stage)"); return }
        #expect(pending.coordinate == place)
        me.model.cancelDestination()
        me.model.showingGroup = true
        me.startRide()
        me.model.rideToMeetingPoint(place)
        #expect(!me.model.showingGroup && me.model.isRiding)
    }

    @Test func anInvitationToAnotherGroupCanBeTakenInstead() throws {
        try joinBoth()
        let other = GroupInvite()
        me.model.handleIncoming("Join us \(other.link(relayHost: "relay.test"))")
        #expect(me.model.showingGroup && me.model.group.offered == other && friend.model.group.riders.count == 1, "only offered")
        me.model.joinGroup(other)
        #expect(me.model.group.membership?.invite == other && me.model.group.offered == nil && friend.model.group.riders.isEmpty)
    }

    /// The phone's clock is corrected in the middle of the ride.
    @Test(arguments: [-3_600.0, 50_400.0]) func aCorrectedClockDoesNotEndTheGroup(_ correction: Double) throws {
        try joinBoth()
        me.clock.correct(by: correction)
        wait(12)
        #expect(me.model.group.isActive && friend.model.group.isActive)
        move(me, to: north(900))
        wait(3)
        #expect(friend.spy.markers.first?.coordinate == north(900), "friends go on hearing from this phone")
        me.model.group.leave()
        me.model.rejoinGroup()
        #expect(me.model.group.isActive)
        me.timers.advance(by: .seconds(12 * 3_600 - 60))
        #expect(me.model.group.isActive)
        me.timers.advance(by: .seconds(60))
        #expect(!me.model.group.isActive && me.model.group.problem != nil, "twelve hours after joining, by any clock")
    }

    @Test func comingBackKeepsThePlaceInTheGroup() throws {
        try joinBoth()
        me.model.group.role = .lead
        wait(3)
        #expect(friend.model.group.riders.first?.role == .lead)
        let restarted = RideHarness(storage: me.storage, defaults: me.defaults, relay: relay)
        me.groupTransport.drop()
        restarted.model.rejoinGroup()
        #expect(restarted.model.group.role == .lead && friend.model.group.riders.count == 1)
        restarted.model.group.leave()
        #expect(restarted.model.group.role == nil)
        restarted.model.rejoinGroup()
        #expect(restarted.model.group.role == .lead)
        restarted.model.startGroup()
        #expect(restarted.model.group.role == nil, "another group")
    }

    /// Joined without signal, so the relay never had this rider.
    @Test func aRiderWhoWasNeverLetInHasNoPlaceToComeBackTo() throws {
        me.groupTransport.reachable = false
        let invite = GroupInvite()
        me.model.joinGroup(invite)
        me.model.group.leave()
        me.model.rejoinGroup()
        #expect(me.model.group.membership?.invite == invite)
        me.groupTransport.onOpen?()
        me.groupTransport.onClose?(GroupRide.groupFull)
        #expect(!me.model.group.isActive && me.model.group.rejoinable == nil && me.model.group.problem != nil)
    }

    @Test func slowTrafficDoesNotHideThatAFriendIsFarBehind() throws {
        try joinBoth()
        for speed in [12.0, 1, 12, 0.5, 12, 1] {
            move(me, to: start, speed: speed)
            move(friend, to: north(-2_600))
            wait(4)
        }
        #expect(me.speech.texts == ["Ravi is 2.6 kilometres behind"])
        me.speech.finish()
        me.model.group.warnMetres = 5_000
        me.model.group.warnMetres = 1_000
        for _ in 0..<3 { move(me, to: start); move(friend, to: north(-2_600)); wait(8) }
        #expect(me.speech.texts.count == 2, "asked anew")
    }

    @Test func aClockSetBackALittleDoesNotEndTheGroup() throws {
        for (seconds, isCurrent) in [(60.0, true), (3_600, false)] {
            let storage = TestStorage.directory()
            try RecordFile<GroupRide.Membership>(directory: storage, name: "group.json", schemaVersion: 1, maxBytes: 10_000)
                .save(.init(invite: GroupInvite(), rider: UUID(), joinedAt: me.clock.wallNow.addingTimeInterval(seconds)))
            #expect((RideHarness(storage: storage).model.group.rejoinable != nil) == isCurrent)
        }
    }

    @Test func aMeetingPointIsSharedAndBecomesTheNextStop() throws {
        me.startRide()
        try joinBoth()
        friend.model.group.meet(at: friend.model.group.here)
        wait(1)
        #expect(me.spy.meeting == north(-500))
        me.model.rideToMeetingPoint(try #require(me.model.group.meetingPoint?.at))
        #expect(me.spy.requests.last?.target == north(-500) && me.spy.requests.last?.reason == .replacement)
        me.model.group.meet(at: nil)
        #expect(friend.model.group.meetingPoint == nil && friend.spy.meeting == nil)
    }

    @Test func theGroupEndsAfterTwelveHoursAndIsNotRejoinedOnLaunch() throws {
        me.model.startGroup()
        let again = RideHarness(storage: me.storage, defaults: me.defaults)
        #expect(!again.model.group.isActive && again.model.group.rejoinable != nil, "offered, not automatic")
        me.timers.advance(by: .seconds(12 * 3_600 + 5))
        #expect(!me.model.group.isActive && me.model.group.rejoinable == nil && me.spy.shareHandler == nil)
    }

    @Test func sharingKeepsLocationOnAndStoppingReleasesIt() {
        let timers = ManualRideTimers(clock: ManualClock())
        let location = FakeLocation()
        let provider = AppleNavigationProvider(clock: timers.clock, timers: timers,
                                               defaults: UserDefaults(suiteName: "group-\(UUID())")!,
                                               location: location, directions: FakeDirections())
        var got = 0
        provider.sharePositions { _ in got += 1 }
        #expect(location.isRunning)
        location.deliver(start, clock: timers.clock)
        provider.stop()
        #expect(got == 1 && location.isRunning, "ending guidance alone doesn't stop sharing")
        provider.sharePositions(with: nil)
        #expect(!location.isRunning)
    }

    @Test func friendsOutsideTheMapGetSeparateEdgeArrows() {
        let rect = CGRect(x: 0, y: 100, width: 390, height: 400)
        var taken: [CGPoint] = []
        for angle in [0.0, 0.02, 0.04, Double.pi / 2, .pi] {
            let point = GroupMapLayer.edgePoint(angle, in: rect, avoiding: taken)
            #expect(rect.contains(point))
            #expect(taken.allSatisfy { hypot($0.x - point.x, $0.y - point.y) >= GroupMapLayer.edgeSize })
            taken.append(point)
        }
        #expect(abs(taken[0].x - 195) < 1 && taken[0].y < 140 && taken[3].x > 340 && taken[4].y > 450)
    }

    @Test func coincidentFriendsShareOneAccessibleEdgeTarget() throws {
        let map = MKMapView(frame: CGRect(x: 0, y: 0, width: 390, height: 700))
        map.setRegion(MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: 12.97, longitude: 77.59),
                                         latitudinalMeters: 1_000, longitudinalMeters: 1_000), animated: false)
        let layer = GroupMapLayer(map: map)
        let farAway = north(20_000)
        let markers = (0..<6).map { slot in
            GroupMarker(id: UUID(), name: "Rider \(slot)", detail: "Last known", slot: slot,
                        coordinate: farAway, course: nil, stale: true)
        }
        layer.show(markers, meeting: nil, animated: false)
        let buttons = layer.subviews.compactMap { $0 as? UIButton }
        #expect(buttons.count == 1)
        let button = try #require(buttons.first)
        #expect(button.bounds.width >= 60 && button.bounds.height >= 60)
        #expect(button.accessibilityLabel?.contains("6 riders") == true)
        #expect(button.accessibilityLabel?.contains("Rider 5") == true)
    }

    @Test func coincidentFriendsOnTheMapHaveOneLabelledMarker() throws {
        let map = MKMapView(frame: CGRect(x: 0, y: 0, width: 390, height: 700))
        let layer = GroupMapLayer(map: map)
        let markers = (0..<3).map { slot in
            GroupMarker(id: UUID(), name: "Rider \(slot)", detail: "Nearby", slot: slot,
                        coordinate: start, course: nil, stale: false)
        }
        layer.show(markers, meeting: nil, animated: false)
        let annotations = map.annotations.compactMap { $0 as? FriendAnnotation }
        let views = annotations.map { layer.view(for: $0) }.filter { !$0.isHidden }
        #expect(views.count == 1)
        #expect(views.first?.accessibilityLabel?.contains("3 riders") == true)
        #expect(views.first?.accessibilityLabel?.contains("Rider 2") == true)
    }

    @Test func aCallForHelpGetsThroughEvenWithAPlanTooBigToSend() throws {
        try joinBoth()
        let places = (0..<60).map { _ in GroupMessage.Plan.Place(at: start, label: "A place with a long name") }
        me.model.group.offer(places)
        me.model.group.say(.help)
        #expect(friend.model.group.banner?.text == "Asha: needs help" && friend.model.group.roster.plan == nil)
    }
}
