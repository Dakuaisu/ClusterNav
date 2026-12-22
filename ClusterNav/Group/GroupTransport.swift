import Foundation

/// One WebSocket to the relay. Reports only about the latest `connect`.
@MainActor
protocol GroupTransport: AnyObject {
    var onOpen: (() -> Void)? { get set }
    var onText: ((String) -> Void)? { get set }
    /// The other end answered a ping.
    var onAlive: (() -> Void)? { get set }
    /// With the relay's close code, when it gave one.
    var onClose: ((Int?) -> Void)? { get set }
    func connect(to url: URL)
    func send(_ text: String)
    func ping()
    /// Sends `last` first, if given. Nothing is reported afterwards.
    func close(after last: String?)
}

@MainActor
final class WebSocketGroupTransport: NSObject, GroupTransport, URLSessionWebSocketDelegate {
    var onOpen: (() -> Void)?
    var onText: ((String) -> Void)?
    var onAlive: (() -> Void)?
    var onClose: ((Int?) -> Void)?
    private var session: URLSession?
    private var task: URLSessionWebSocketTask?

    static let tooLarge = 8_192

    func connect(to url: URL) {
        close(after: nil)
        let session = self.session ?? {
            let configuration = URLSessionConfiguration.ephemeral
            configuration.timeoutIntervalForRequest = 60
            return URLSession(configuration: configuration, delegate: self, delegateQueue: .main)
        }()
        self.session = session
        let task = session.webSocketTask(with: url)
        task.maximumMessageSize = Self.tooLarge
        self.task = task
        task.resume()
        receive(on: task)
    }

    func send(_ text: String) {
        task?.send(.string(text)) { _ in }
    }

    func ping() {
        guard let task else { return }
        task.sendPing { [weak self] error in
            guard error == nil else { return }
            Task { @MainActor in if self?.task === task { self?.onAlive?() } }
        }
    }

    func close(after last: String?) {
        guard let task else { return }
        self.task = nil
        guard let last else { return task.cancel(with: .normalClosure, reason: nil) }
        task.send(.string(last)) { _ in task.cancel(with: .normalClosure, reason: nil) }
    }

    /// Ends the session, which otherwise keeps its delegate alive.
    func invalidate() {
        session?.finishTasksAndInvalidate()
        session = nil
    }

    private func receive(on task: URLSessionWebSocketTask) {
        task.receive { [weak self] result in
            Task { @MainActor in
                guard let self, self.task === task, case .success(let message) = result else { return }
                if case .string(let text) = message { self.onText?(text) }
                self.receive(on: task)
            }
        }
    }

    private func ended(_ task: URLSessionTask, code: Int?) {
        guard self.task === task else { return }
        self.task = nil
        onClose?(code)
    }

    nonisolated func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask,
                                didOpenWithProtocol protocol: String?) {
        MainActor.assumeIsolated { if task === webSocketTask { onOpen?() } }
    }

    nonisolated func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask,
                                didCloseWith closeCode: URLSessionWebSocketTask.CloseCode, reason: Data?) {
        MainActor.assumeIsolated { ended(webSocketTask, code: closeCode.rawValue) }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let code = (task as? URLSessionWebSocketTask)?.closeCode.rawValue
        MainActor.assumeIsolated { ended(task, code: code == 0 ? nil : code) }
    }
}
