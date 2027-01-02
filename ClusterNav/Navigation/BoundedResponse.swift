import Foundation

// One request per session. Only its serial delegate queue touches the buffer and continuation after resume.
final class BoundedResponse: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    typealias Reply = (data: Data, status: Int)
    private let limit: Int
    private var data = Data()
    private var tooLarge = false
    private var reply: CheckedContinuation<Reply, Error>?

    private init(limit: Int) { self.limit = limit }

    static func read(_ request: URLRequest, configuration: URLSessionConfiguration, limit: Int) async throws -> Reply {
        let delegate = BoundedResponse(limit: limit)
        let session = URLSession(configuration: configuration, delegate: delegate, delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                delegate.reply = continuation
                let task = session.dataTask(with: request)
                task.resume()
                if Task.isCancelled { task.cancel() }
            }
        } onCancel: { session.getAllTasks { $0.forEach { $0.cancel() } } }
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping @Sendable (URLSession.ResponseDisposition) -> Void) {
        tooLarge = response.expectedContentLength > Int64(limit)
        completionHandler(tooLarge ? .cancel : .allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive chunk: Data) {
        guard chunk.count <= limit - data.count else {
            tooLarge = true
            return dataTask.cancel()
        }
        data.append(chunk)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        defer { reply = nil }
        if tooLarge { reply?.resume(throwing: URLError(.dataLengthExceedsMaximum)) }
        else if let error { reply?.resume(throwing: error) }
        else if let response = task.response as? HTTPURLResponse { reply?.resume(returning: (data, response.statusCode)) }
        else { reply?.resume(throwing: URLError(.badServerResponse)) }
    }
}
