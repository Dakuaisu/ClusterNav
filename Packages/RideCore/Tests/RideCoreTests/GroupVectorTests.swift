import CryptoKit
import Foundation
import Testing
@testable import RideCore

/// What the app and the join page in relay/public have to agree on, to the byte.
private struct GroupVectors: Decodable {
    struct Sealed: Decodable { var name, nonceHex, plaintext, base64, id: String }
    struct Frame: Decodable { var frame: String; var opens: Bool; var heldMs: Int? }
    struct Link: Decodable { var text, ownRelay: String; var kind, relay: String? }
    /// `keeps` has the parts that are left once the values that can't be true are dropped.
    struct Message: Decodable { var name, plaintext: String; var opens: Bool; var keeps: [String] }
    struct Cleaned: Decodable { var text, result: String }

    var secretHex, fragment, link, room, keyHex: String
    var now: Double
    var sealed: [Sealed]
    var frames: [Frame]
    var links: [Link]
    var messages: [Message]
    var cleaned, labels: [Cleaned]

    static let url = Bundle.module.url(forResource: "group-vectors", withExtension: "json")!
    static let shared = try! JSONDecoder().decode(GroupVectors.self, from: Data(contentsOf: url))
}

@Suite("Group ride vectors shared with the join page")
struct GroupVectorTests {
    private let vectors = GroupVectors.shared
    private let invite = GroupInvite(message: GroupVectors.shared.link)!
    private var now: Date { Date(timeIntervalSince1970: vectors.now) }

    @Test func derivationMatchesTheSharedVectors() {
        #expect(invite.secret == Data(bytes(vectors.secretHex)) && vectors.link.hasSuffix("#" + vectors.fragment))
        #expect(invite.room == vectors.room)
        #expect(invite.key.withUnsafeBytes { Data($0) } == Data(bytes(vectors.keyHex)))
        #expect(invite.link(relayHost: "relay.example.dev") == vectors.link)
    }

    @Test func sealedVectorsOpenAndSealToTheSameCharacters() throws {
        #expect(vectors.sealed.count == 4)
        for vector in vectors.sealed {
            #expect(GroupMessage.open(frame: "0 " + vector.base64, invite: invite, now: now) != nil, "\(vector.name)")
            let box = try AES.GCM.seal(Data(vector.plaintext.utf8), using: invite.key, nonce: AES.GCM.Nonce(data: bytes(vector.nonceHex)))
            #expect(box.combined?.base64EncodedString() == vector.base64, "\(vector.name)")
            #expect(RelayFrame.id(of: vector.base64) == vector.id)
        }
    }

    @Test func framesOpenOrNotAsTheVectorsSay() {
        for vector in vectors.frames {
            let opened = GroupMessage.open(frame: vector.frame, invite: invite, now: now)
            #expect((opened != nil) == vector.opens && opened?.heldFor == vector.heldMs.map { .milliseconds($0) }, "\(vector.frame.prefix(30))")
        }
    }

    @Test func linksAreReadAsTheVectorsSay() {
        for vector in vectors.links {
            let expected: GroupLink? = switch vector.kind {
            case "invitation": .invitation(invite, relay: vector.relay)
            case "incomplete": .incomplete
            default: nil
            }
            #expect(GroupLink(message: vector.text, ownRelay: vector.ownRelay) == expected, "\(vector.text)")
        }
    }

    @Test func messagesAreAcceptedOrDroppedAsTheVectorsSay() throws {
        for vector in vectors.messages {
            let sealed = try #require(try AES.GCM.seal(Data(vector.plaintext.utf8), using: invite.key).combined).base64EncodedString()
            let message = GroupMessage.open(frame: "0 " + sealed, invite: invite, now: now)?.message
            #expect((message != nil) == vector.opens, "\(vector.name)")
            guard let message else { continue }
            let kept = [("position", message.position != nil), ("speed", message.position?.speed != nil), ("course", message.position?.course != nil),
                        ("role", message.role.flatMap(GroupMessage.Role.init) != nil), ("meet", message.meet != nil), ("plan", message.plan != nil)]
            #expect(kept.filter(\.1).map(\.0) == vector.keeps, "\(vector.name)")
        }
    }

    @Test func namesAndLabelsAreCleanedAsTheVectorsSay() {
        for vector in vectors.cleaned { #expect(GroupMessage.cleaned(vector.text) == vector.result, "\(vector.text.debugDescription)") }
        for vector in vectors.labels { #expect(GroupMessage.Plan.Place.shortened(vector.text) == vector.result, "\(vector.text.debugDescription)") }
    }

    /// The page's tests read their own copy, and a package can't reach outside its folder for a resource.
    @Test func bothCopiesOfTheVectorsAreTheSame() throws {
        var root = URL(filePath: #filePath)
        for _ in 0..<5 { root.deleteLastPathComponent() }
        let page = try Data(contentsOf: root.appending(path: "relay/test/vectors/group-vectors.json"))
        #expect(try page == Data(contentsOf: GroupVectors.url))
    }
}
