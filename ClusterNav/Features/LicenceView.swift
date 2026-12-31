import SwiftUI

/// One of the repository's licence files, which come with the app.
struct LicenceView: View {
    enum File: String, Sendable { case own = "LICENSE", others = "THIRD_PARTY_NOTICES", offline = "OFFLINE_NOTICES" }

    let title: String
    let file: File
    @State private var displayed: [(text: String, isHeading: Bool)] = []
    @State private var loaded = false

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 12) {
                if !loaded {
                    ProgressView("Loading notice…")
                } else if displayed.isEmpty {
                    Text("This notice couldn't be read.")
                }
                ForEach(Array(displayed.enumerated()), id: \.offset) { _, paragraph in
                    Text(paragraph.text)
                        .font(paragraph.isHeading ? .headline : .footnote)
                        .accessibilityAddTraits(paragraph.isHeading ? .isHeader : [])
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .textSelection(.enabled)
            .padding()
        }
        .background(RideBackdrop())
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .task {
            guard !loaded else { return }
            let paragraphs = await Self.load(file)
            guard !Task.isCancelled else { return }
            displayed = paragraphs
            loaded = true
        }
    }

    nonisolated static func load(_ file: File, using read: @escaping @Sendable (File) -> [(text: String, isHeading: Bool)] = { paragraphs(of: $0) })
        async -> [(text: String, isHeading: Bool)] {
        await Task.detached(priority: .utility) { read(file) }.value
    }

    /// The file's paragraphs without its Markdown signs and line breaks.
    nonisolated static func paragraphs(of file: File) -> [(text: String, isHeading: Bool)] {
        guard let url = Bundle.main.url(forResource: file.rawValue, withExtension: "md"),
              let text = try? String(contentsOf: url, encoding: .utf8) else { return [] }
        return text.replacing(/\[([^\]]+)\]\([^)]*\)/) { $0.1 }.replacing(/<(https?:[^>]+)>/) { $0.1 }.replacing(/[*`]+/, with: "")
            .split(separator: /\n\s*\n/)
            .map { paragraph in
                let line = paragraph.split(whereSeparator: \.isWhitespace).joined(separator: " ")
                return (String(line.trimmingPrefix(/[#>]+\s/)), line.hasPrefix("#"))
            }
            .filter { !$0.text.isEmpty }
    }
}
