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

/// Downloads through the system's own background session, so a pack goes on arriving with the phone locked or the app gone.
/// Nothing of it exists until the first download: a launch without one wakes nobody.
@MainActor
final class PackDownloader: NSObject, PackTransfers, URLSessionDownloadDelegate {
    var onProgress: ((String, Int64, Int64) -> Void)?
    var onFinished: ((String, URL) -> Void)?
    var onFailed: ((String, PackTransferFailure, Data?) -> Void)?

    static let identifier = "\(Bundle.main.bundleIdentifier ?? "ClusterNav").packs"

    private let configuration: URLSessionConfiguration?
    private lazy var session: URLSession = {
        let configuration = self.configuration ?? {
            let background = URLSessionConfiguration.background(withIdentifier: Self.identifier)
            background.isDiscretionary = false
            background.sessionSendsLaunchEvents = true
            return background
        }()
        return URLSession(configuration: configuration, delegate: self, delegateQueue: .main)
    }()
    private var tasks: [String: URLSessionDownloadTask] = [:]
    /// Their end is no failure.
    private var stopping: Set<Int> = []
    private var stopped: Set<String> = []
    private var delivered: [@MainActor () -> Void] = []

    /// Nil for the background session. Tests and files on this Mac need another.
    init(configuration: URLSessionConfiguration? = nil) { self.configuration = configuration }

    /// The rule is fixed here for the whole download. Low Data Mode is never overridden: a pack is what it is there to hold back.
    static func request(_ address: URL, mobileData: Bool) -> URLRequest {
        var request = URLRequest(url: address)
        request.allowsExpensiveNetworkAccess = mobileData
        request.allowsCellularAccess = mobileData
        request.allowsConstrainedNetworkAccess = false
        return request
    }

    func start(_ file: String, from address: URL, bytes: Int64, mobileData: Bool, resumeData: Data?) {
        stopped.remove(file)
        if let old = tasks[file] { discard(old) }
        let task = resumeData.map { session.downloadTask(withResumeData: $0) } ?? session.downloadTask(with: Self.request(address, mobileData: mobileData))
        task.taskDescription = file
        task.countOfBytesClientExpectsToReceive = bytes
        tasks[file] = task
        task.resume()
    }

    func stop(_ file: String, _ kept: @escaping @MainActor (Data?) -> Void) {
        stopped.insert(file)
        guard let task = tasks.removeValue(forKey: file) else { return kept(nil) }
        stopping.insert(task.taskIdentifier)
        task.cancel { data in DispatchQueue.main.async { MainActor.assumeIsolated { kept(data) } } }
    }

    private func discard(_ task: URLSessionTask) {
        if stopping.insert(task.taskIdentifier).inserted { task.cancel() }
    }

    private func currentFile(_ task: URLSessionTask) -> String? {
        guard let file = task.taskDescription, !stopping.contains(task.taskIdentifier), !stopped.contains(file) else { return nil }
        // Background delivery may precede getAllTasks on a cold launch.
        if let active = tasks[file], active.taskIdentifier != task.taskIdentifier { return nil }
        return file
    }

    func running(_ found: @escaping @MainActor ([String]) -> Void) {
        session.getAllTasks { [weak self] all in
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    for task in all.compactMap({ $0 as? URLSessionDownloadTask }) where task.state == .running || task.state == .suspended {
                        guard let self else { continue }
                        guard let file = self.currentFile(task) else { self.discard(task); continue }
                        self.tasks[file] = task
                    }
                    found(self?.tasks.keys.sorted() ?? [])
                }
            }
        }
    }

    func handleEvents(for session: String, delivered: @escaping @MainActor () -> Void) {
        guard session == Self.identifier else { return delivered() }
        self.delivered.append(delivered)
        // Made if it wasn't yet, which is what has iOS hand over what has arrived.
        _ = self.session
    }

    // MARK: From the session, on the main queue

    nonisolated func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData bytes: Int64, totalBytesWritten received: Int64,
                                totalBytesExpectedToWrite expected: Int64) {
        MainActor.assumeIsolated {
            guard let file = currentFile(downloadTask) else { return }
            onProgress?(file, received, expected)
        }
    }

    nonisolated func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didResumeAtOffset offset: Int64, expectedTotalBytes expected: Int64) {
        MainActor.assumeIsolated {
            guard let file = currentFile(downloadTask) else { return }
            onProgress?(file, offset, expected)
        }
    }

    nonisolated func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        MainActor.assumeIsolated {
            guard let file = currentFile(downloadTask) else { return }
            tasks[file] = nil
            // The page that says "not found" is a finished download too.
            switch (downloadTask.response as? HTTPURLResponse)?.statusCode {
            case nil, 200, 206: onFinished?(file, location)
            case 404, 410: onFailed?(file, .gone, nil)
            case let code?: onFailed?(file, .refused(code), nil)
            }
        }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        MainActor.assumeIsolated {
            guard stopping.remove(task.taskIdentifier) == nil, let error, let file = currentFile(task) else { return }
            tasks[file] = nil
            onFailed?(file, Self.failure(error), (error as NSError).userInfo[NSURLSessionDownloadTaskResumeData] as? Data)
        }
    }

    nonisolated func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        MainActor.assumeIsolated {
            let waiting = delivered
            delivered = []
            waiting.forEach { $0() }
        }
    }

    static func failure(_ error: Error) -> PackTransferFailure {
        let error = error as NSError
        for cause in [error] + error.underlyingErrors.map({ $0 as NSError })
        where cause.domain == NSPOSIXErrorDomain && cause.code == Int(ENOSPC) || cause.domain == NSCocoaErrorDomain && cause.code == NSFileWriteOutOfSpaceError { return .noSpace }
        guard error.domain == NSURLErrorDomain else { return .other }
        return switch error.code {
        case NSURLErrorFileDoesNotExist: .gone
        // The phone couldn't write what came.
        case NSURLErrorCannotCreateFile, NSURLErrorCannotOpenFile, NSURLErrorCannotWriteToFile, NSURLErrorCannotMoveFile: .noSpace
        default: .connection
        }
    }
}
