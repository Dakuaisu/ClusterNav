import Foundation

/// Why the routing engine on the phone gave no answer. Its own message isn't kept: it can hold part of the request.
enum OnDeviceEngineFailure: Error, Equatable, Sendable {
    /// Nothing is installed, or what is installed failed its check.
    case notReady
    case engine(code: Int)
}
