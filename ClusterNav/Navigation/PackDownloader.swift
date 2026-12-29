import Foundation

enum PackTransferFailure: Error, Equatable, Sendable {
    case connection
    /// The server no longer has it.
    case gone
    case refused(Int)
    case noSpace
    case other
}

/// Fetches files, each known by its name, and goes on while the app doesn't run. It never says that it is waiting for a
/// network: iOS doesn't tell.
@MainActor
protocol PackTransfers: AnyObject {
    var onProgress: ((_ file: String, _ received: Int64, _ expected: Int64) -> Void)? { get set }
    /// The file at this place is gone once the call returns.
    var onFinished: ((_ file: String, _ location: URL) -> Void)? { get set }
    var onFailed: ((_ file: String, PackTransferFailure, _ resumeData: Data?) -> Void)? { get set }
    func start(_ file: String, from address: URL, bytes: Int64, mobileData: Bool, resumeData: Data?)
    /// Gives what is needed to go on from there, if anything is.
    func stop(_ file: String, _ kept: @escaping @MainActor (Data?) -> Void)
    /// The files that are under way, those begun by an earlier launch included.
    func running(_ found: @escaping @MainActor ([String]) -> Void)
    /// iOS has started the app, or woken it, because transfers have ended. `delivered` once all of them have been passed on.
    func handleEvents(for session: String, delivered: @escaping @MainActor () -> Void)
}

/// For tests and for builds that offer no packs.
@MainActor
final class NoPackTransfers: PackTransfers {
    var onProgress: ((String, Int64, Int64) -> Void)?
    var onFinished: ((String, URL) -> Void)?
    var onFailed: ((String, PackTransferFailure, Data?) -> Void)?
    func start(_ file: String, from address: URL, bytes: Int64, mobileData: Bool, resumeData: Data?) {}
    func stop(_ file: String, _ kept: @escaping @MainActor (Data?) -> Void) { kept(nil) }
    func running(_ found: @escaping @MainActor ([String]) -> Void) { found([]) }
    func handleEvents(for session: String, delivered: @escaping @MainActor () -> Void) { delivered() }
}
