import Foundation
import Testing
@testable import ClusterNav

struct BoundedResponseTests {
    @Test(arguments: [3, 4]) func aResponseCannotExceedTheLimit(_ count: Int) async throws {
        let url = try #require(URL(string: "https://packs.test/\(UUID())"))
        PackStubProtocol.set(.init(body: Data(count: count)), for: url)
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [PackStubProtocol.self]
        let result = try? await BoundedResponse.read(URLRequest(url: url), configuration: configuration, limit: 3)
        #expect(result?.data.count == (count == 3 ? 3 : nil))
    }
}
