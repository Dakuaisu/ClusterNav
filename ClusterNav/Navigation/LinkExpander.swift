import Foundation
import RideCore

/// Expands shortened map links (maps.app.goo.gl, goo.gl/maps) by following their
/// redirects. Only the final URL is used; no page content is read. HTTPS only,
/// at most five redirects, and every hop must stay on a known map or Google host:
/// credentials, IP literals and other hosts end the expansion.
enum LinkExpander {
    static let maxRedirects = 5
    static let timeout: TimeInterval = 10

    /// Whether a URL may be fetched at all (the first hop or any redirect target).
    static func mayFollow(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "https", url.port == nil || url.port == 443, url.user == nil, url.password == nil,
              let host = url.host?.lowercased(), !host.isEmpty, !isIPLiteral(host) else { return false }
        return MapLinkParser.isShortLinkHost(host) || MapLinkParser.isGoogleHost(host)
            || MapLinkParser.isAppleMapsHost(host)
    }

    static func isIPLiteral(_ host: String) -> Bool {
        host.contains(":") || host.wholeMatch(of: /[0-9.]+/) != nil
    }

    static func expand(_ url: URL) async -> URL? {
        guard mayFollow(url) else { return nil }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpCookieStorage = nil
        configuration.httpShouldSetCookies = false
        configuration.timeoutIntervalForResource = 2 * timeout
        let session = URLSession(configuration: configuration, delegate: RedirectGuard(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: url, timeoutInterval: timeout)
        request.httpMethod = "HEAD"
        guard let response = try? await session.bytes(for: request).1 as? HTTPURLResponse else { return nil }
        guard response.statusCode == 405 else { return end(of: response) }
        guard let target = response.url, mayFollow(target), !Task.isCancelled else { return nil }
        request.url = target
        request.httpMethod = "GET"
        return (try? await session.bytes(for: request).1).flatMap(end)
    }

    /// Where the redirects led. Nil when one was refused: the answer is then that redirect itself.
    static func end(of response: URLResponse) -> URL? {
        guard let response = response as? HTTPURLResponse, !(300..<400).contains(response.statusCode),
              let final = response.url, mayFollow(final) else { return nil }
        var target = final
        for _ in 0..<maxRedirects where isConsentPage(target) {
            let items = URLComponents(url: target, resolvingAgainstBaseURL: false)?.queryItems
            guard let value = items?.first(where: { $0.name == "continue" })?.value,
                  let next = URL(string: value), mayFollow(next) else { return nil }
            target = next
        }
        return isConsentPage(target) ? nil : target
    }

    private static func isConsentPage(_ url: URL) -> Bool { url.host?.lowercased().hasPrefix("consent.") == true }
}

private final class RedirectGuard: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private let lock = NSLock()
    private var redirects = 0

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? {
        let count = lock.withLock {
            redirects += 1
            return redirects
        }
        guard count <= LinkExpander.maxRedirects, let url = request.url, LinkExpander.mayFollow(url) else { return nil }
        var request = request
        request.httpMethod = task.originalRequest?.httpMethod ?? "HEAD"
        return request
    }
}
