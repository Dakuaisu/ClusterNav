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
    @State private var pdfView: PDFView?
    @State private var pdfPage = 1
    @State private var imageZoom: CGFloat = 1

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
                case .pdf(let pdf):
                    if let pdfView { VaultPDFView(document: pdf, view: pdfView) }
                case .image(let image): VaultZoomableImage(image: image, zoom: $imageZoom)
                }
            } else if let problem {
                ContentUnavailableView("Can't show this document", systemImage: "doc.questionmark", description: Text(problem))
            } else {
                ProgressView()
            }
        }
        .privacySensitive()
        .navigationTitle(document?.title ?? "Documents")
        .navigationBarTitleDisplayMode(.inline)
        .safeAreaInset(edge: .bottom) {
            if document != nil, let preview { controls(preview) }
        }
        .onAnyTouch { model.vault.touch() }
        .onReceive(NotificationCenter.default.publisher(for: .PDFViewPageChanged, object: pdfView)) { _ in
            if let pdfView, let document = pdfView.document, let page = pdfView.currentPage {
                pdfPage = document.index(for: page) + 1
            }
        }
        .task { await show() }
        .onDisappear { clear() }
        .onChange(of: document == nil) { _, hidden in
            if hidden { clear(); dismiss() }
        }
    }

    @ViewBuilder
    private func controls(_ preview: VaultPreview) -> some View {
        VStack(spacing: 8) {
            if case .pdf(let document) = preview {
                HStack {
                    Button("Previous page", systemImage: "chevron.left") {
                        model.vault.touch()
                        pdfView?.goToPreviousPage(nil)
                    }
                    .disabled(pdfPage <= 1)
                    .accessibilityIdentifier("vaultPreviousPage")
                    Spacer()
                    Text("Page \(pdfPage) of \(document.pageCount)").monospacedDigit()
                        .accessibilityIdentifier("vaultPageCount")
                    Spacer()
                    Button("Next page", systemImage: "chevron.right") {
                        model.vault.touch()
                        pdfView?.goToNextPage(nil)
                    }
                    .disabled(pdfPage >= document.pageCount)
                    .accessibilityIdentifier("vaultNextPage")
                }
                .labelStyle(.iconOnly)
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 16) { zoomControls(preview) }
                VStack(spacing: 4) { zoomControls(preview) }
            }
            Text("Adjust brightness in Control Center.").font(.footnote).foregroundStyle(.secondary)
        }
        .padding(12)
        .frame(maxWidth: .infinity)
        .background(.regularMaterial)
    }

    @ViewBuilder
    private func zoomControls(_ preview: VaultPreview) -> some View {
        Button("Zoom out", systemImage: "minus.magnifyingglass") {
            model.vault.touch()
            switch preview {
            case .pdf: pdfView?.zoomOut(nil)
            case .image: imageZoom = max(imageZoom / 1.4, 1)
            }
        }
        .frame(minHeight: RideTheme.parkedTarget)
        .accessibilityIdentifier("vaultZoomOut")
        Button("Fit", systemImage: "arrow.up.left.and.arrow.down.right") {
            model.vault.touch()
            switch preview {
            case .pdf:
                pdfView?.autoScales = true
            case .image: imageZoom = 1
            }
        }
        .frame(minHeight: RideTheme.parkedTarget)
        .accessibilityIdentifier("vaultZoomFit")
        Button("Zoom in", systemImage: "plus.magnifyingglass") {
            model.vault.touch()
            switch preview {
            case .pdf: pdfView?.zoomIn(nil)
            case .image: imageZoom = min(imageZoom * 1.4, 5)
            }
        }
        .frame(minHeight: RideTheme.parkedTarget)
        .accessibilityIdentifier("vaultZoomIn")
    }

    private func show() async {
        guard let document else { dismiss(); return }
        do {
            let data = try await model.vault.load(document.id)
            let value = await VaultPreview.prepare(data, contentType: document.contentType)
            guard !Task.isCancelled, model.vault.state == .unlocked else { return }
            guard let value else {
                problem = "The file is damaged or needs a separate password."
                return
            }
            if case .pdf = value { pdfView = PDFView() }
            preview = value
            model.viewingVaultDocument = true
        } catch {
            guard !Task.isCancelled else { return }
            problem = "The document isn't available. Unlock the vault and try again."
        }
    }

    private func clear() {
        pdfView?.document = nil
        pdfView = nil
        pdfPage = 1
        imageZoom = 1
        preview = nil
        model.viewingVaultDocument = false
    }
}

private struct VaultPDFView: UIViewRepresentable {
    let document: PDFDocument
    let view: PDFView

    func makeUIView(context: Context) -> PDFView {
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
    @Binding var zoom: CGFloat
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
