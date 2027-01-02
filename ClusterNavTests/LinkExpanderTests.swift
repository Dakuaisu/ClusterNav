import Foundation
import Testing
@testable import ClusterNav

struct LinkExpanderTests {
    @Test func everyDestinationUsesTheStandardHTTPSPort() throws {
        #expect(LinkExpander.mayFollow(try #require(URL(string: "https://maps.app.goo.gl:443/a"))))
        #expect(!LinkExpander.mayFollow(try #require(URL(string: "https://maps.app.goo.gl:8080/a"))))
    }

    @Test func eachConsentDestinationIsChecked() throws {
        func end(_ target: String) throws -> URL? {
            let consent = "https://consent.google.com/m?continue="
            let url = try #require(URL(string: consent + consent + target))
            let response = try #require(HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil))
            return LinkExpander.end(of: response)
        }
        #expect(try end("https://www.google.com/maps")?.host == "www.google.com")
        #expect(try end("https://www.google.com:8080/maps") == nil)
    }
}
