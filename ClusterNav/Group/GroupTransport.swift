import Foundation

/// One WebSocket to the relay. Reports only about the latest `connect`.
@MainActor
protocol GroupTransport: AnyObject {
    var onOpen: (() -> Void)? { get set }
    var onText: ((String) -> Void)? { get set }
    /// The other end answered the ping with this number.
    var onAlive: ((Int) -> Void)? { get set }
    /// With the relay's close code, when it gave one.
    var onClose: ((Int?) -> Void)? { get set }
    func connect(to url: URL)
    func send(_ text: String)
    func ping(_ number: Int)
    /// Sends `last` first, if given. Nothing is reported afterwards.
    func close(after last: String?)
}

#if DEBUG
@MainActor
final class LoopbackGroupTransport: GroupTransport {
    var onOpen: (() -> Void)?
    var onText: ((String) -> Void)?
    var onAlive: ((Int) -> Void)?
    var onClose: ((Int?) -> Void)?
    private var connected = false

    func connect(to url: URL) {
        connected = true
        onOpen?()
        onText?("relay 2")
    }

    func send(_ text: String) {
        guard connected else { return }
        let message = text.hasPrefix("keep ") ? String(text.dropFirst(5)) : text
        onText?("got \(message.prefix(16))")
    }

    func ping(_ number: Int) { if connected { onAlive?(number) } }
    func close(after last: String?) { connected = false }
}
#endif

@MainActor
final class WebSocketGroupTransport: NSObject, GroupTransport, URLSessionWebSocketDelegate {
    var onOpen: (() -> Void)?
    var onText: ((String) -> Void)?
    var onAlive: ((Int) -> Void)?
    var onClose: ((Int?) -> Void)?
    private(set) var session: URLSession?
    private var task: URLSessionWebSocketTask?
    private let goodbyeLimit: Duration

    static let tooLarge = 8_192

    init(goodbyeLimit: Duration = .seconds(5)) { self.goodbyeLimit = goodbyeLimit }

    func connect(to url: URL) {
        close(after: nil)
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 60
        let session = URLSession(configuration: configuration, delegate: self, delegateQueue: .main)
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

    func ping(_ number: Int) {
        guard let task else { return }
        task.sendPing { [weak self] error in
            guard error == nil else { return }
            Task { @MainActor in if self?.task === task { self?.onAlive?(number) } }
        }
    }

    func close(after last: String?) {
        guard let task else { return }
        self.task = nil
        session?.finishTasksAndInvalidate()
        guard let last else { return task.cancel(with: .normalClosure, reason: nil) }
        task.send(.string(last)) { _ in task.cancel(with: .normalClosure, reason: nil) }
        // Without signal it is never sent, and the connection would stay for good.
        Task { [goodbyeLimit] in
            try? await Task.sleep(for: goodbyeLimit)
            task.cancel()
        }
    }

    private func receive(on task: URLSessionWebSocketTask) {
        task.receive { [weak self] result in
            MainActor.assumeIsolated {
                guard let self, self.task === task else { return }
                guard case .success(let message) = result else {
                    let code = task.closeCode.rawValue
                    self.ended(task, code: code == 0 ? nil : code)
                    return
                }
                if case .string(let text) = message { self.onText?(text) }
                self.receive(on: task)
            }
        }
    }

    private func ended(_ task: URLSessionTask, code: Int?) {
        guard self.task === task else { return }
        self.task = nil
        session?.invalidateAndCancel()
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
