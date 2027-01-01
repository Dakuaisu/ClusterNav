import SwiftUI

struct DiagnosticLogView: View {
    @Environment(AppModel.self) private var model
    let done: () -> Void
    @State private var log: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("This preview is the file you can share. A shared copy remains where you send it.")
                    .font(.footnote).foregroundStyle(.secondary)
                if let log {
                    Text(log).font(.system(.footnote, design: .monospaced)).textSelection(.enabled)
                        .accessibilityIdentifier("diagnosticLogPreview")
                    ShareLink(item: DiagnosticFile { log }, preview: SharePreview("ClusterNav log")) {
                        Label("Share diagnostic log", systemImage: "square.and.arrow.up")
                    }
                    .buttonStyle(PrimaryButtonStyle())
                    .accessibilityIdentifier("sharePreparedLogButton")
                } else {
                    ProgressView("Preparing diagnostic log…")
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding()
        }
        .background(RideBackdrop())
        .navigationTitle("Diagnostic log")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done", action: done) } }
        .task { log = model.diagnosticsExport() }
    }
}
