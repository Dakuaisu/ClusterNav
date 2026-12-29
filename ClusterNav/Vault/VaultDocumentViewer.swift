import PDFKit
import SwiftUI
import UIKit

struct VaultDocumentViewer: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dismiss) private var dismiss
    let id: UUID
    @State private var preview: VaultPreview?
    @State private var problem: String?

    private var document: VaultDocument? {
        guard scenePhase == .active, model.vault.state == .unlocked else { return nil }
        return model.vault.documents.first { $0.id == id }
    }

    var body: some View {
        Group {
            if document == nil {
                Color(uiColor: .systemBackground).ignoresSafeArea()
            } else if let preview {
                switch preview {
                case .pdf(let pdf): VaultPDFView(document: pdf)
                case .image(let image): VaultZoomableImage(image: image)
                }
            } else if let problem {
                ContentUnavailableView("Can't show this document", systemImage: "doc.questionmark", description: Text(problem))
            } else {
                ProgressView()
            }
        }
        .navigationTitle(document?.title ?? "Documents")
        .navigationBarTitleDisplayMode(.inline)
        .simultaneousGesture(DragGesture(minimumDistance: 0).onChanged { _ in model.vault.touch() })
        .onAppear { show() }
        .onDisappear { clear() }
        .onChange(of: document == nil) { _, hidden in
            if hidden { clear(); dismiss() }
        }
    }

    private func show() {
        guard let document else { dismiss(); return }
        do {
            let data = try model.vault.open(document.id)
            guard let value = VaultPreview.make(data, contentType: document.contentType) else {
                problem = "The file is damaged or needs a separate password."
                return
            }
            preview = value
            model.viewingVaultDocument = true
        } catch {
            problem = "The document isn't available. Unlock the vault and try again."
        }
    }

    private func clear() {
        preview = nil
        model.viewingVaultDocument = false
    }
}

private struct VaultPDFView: UIViewRepresentable {
    let document: PDFDocument

    func makeUIView(context: Context) -> PDFView {
        let view = PDFView()
        view.autoScales = true
        return view
    }

    func updateUIView(_ view: PDFView, context: Context) {
        if view.document !== document { view.document = document }
    }

    static func dismantleUIView(_ view: PDFView, coordinator: ()) { view.document = nil }
}

private struct VaultZoomableImage: View {
    let image: UIImage
    @State private var zoom: CGFloat = 1
    @GestureState private var pinch: CGFloat = 1

    var body: some View {
        GeometryReader { geometry in
            let scale = min(max(zoom * pinch, 1), 5)
            ScrollView([.horizontal, .vertical]) {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFit()
                    .frame(width: geometry.size.width * scale, height: geometry.size.height * scale)
                    .gesture(MagnifyGesture().updating($pinch) { value, state, _ in state = value.magnification }
                        .onEnded { zoom = min(max(zoom * $0.magnification, 1), 5) })
            }
        }
    }
}
