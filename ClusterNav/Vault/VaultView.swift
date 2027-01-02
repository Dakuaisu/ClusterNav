import PhotosUI
import SwiftUI
import UIKit
import UniformTypeIdentifiers

struct VaultView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @State private var photo: PhotosPickerItem?
    @State private var importing = false
    @State private var pending: VaultPendingImport?
    @State private var editing: VaultDocument?
    @State private var deleting: VaultDocument?
    @State private var confirmingDeleteAll = false
    @State private var showingRebind = false
    @State private var rebindSucceeded = false
    @State private var message: String?
    @State private var importGeneration = 0
    @AccessibilityFocusState private var unlockFocused: Bool

    var body: some View {
        Group {
            if model.vault.captured {
                Text("Stop screen recording or mirroring to open your documents.")
            } else if scenePhase == .active || (scenePhase == .inactive && model.vault.state == .unlocked) {
                documentList
            } else { Color(uiColor: .systemBackground).ignoresSafeArea() }
        }
        .privacySensitive()
        .navigationTitle("Documents")
        .fileImporter(isPresented: $importing, allowedContentTypes: [.pdf, .image]) { result in importFile(result) }
        .sheet(item: $pending) { VaultMetadataSheet(imported: $0) }
        .sheet(item: $editing) { VaultMetadataSheet(document: $0) }
        .alert("Delete this copy?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }),
               presenting: deleting) { document in
            Button("Delete copy", role: .destructive) {
                do { try model.vault.delete(document.id) }
                catch { message = "Couldn't delete the document." }
                deleting = nil
            }
            Button("Cancel", role: .cancel) { deleting = nil }
        } message: { document in
            Text("Delete \(document.title) from this phone? The original in Photos or Files is not deleted.")
        }
        .alert("Delete all documents?", isPresented: $confirmingDeleteAll) {
            Button("Delete all", role: .destructive) {
                message = nil
                rebindSucceeded = false
                Task {
                    do { try await model.vault.deleteAll() }
                    catch { message = "Couldn't remove all documents and their key. Try again." }
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This removes the sealed files and their key from this phone.")
        }
        .alert("Biometric settings may have changed", isPresented: $showingRebind) {
            Button("Try to rebind") {
                Task {
                    let succeeded = await model.vault.rebind(reason: "Rebind your documents to the current biometric settings")
                    rebindSucceeded = succeeded
                    message = succeeded ? nil : "Unlock the documents again to continue."
                }
            }
            Button("Not now", role: .cancel) {}
        } message: {
            Text("You can try to bind the documents to the current Face ID or Touch ID. You may need the device passcode after a change.")
        }
        .task(id: photo) { await importPhoto() }
        .onChange(of: scenePhase) { previous, phase in
            if phase != .active { clearImport() }
            if phase == .background || (previous == .active && phase == .inactive && model.vault.state == .unlocked) {
                model.vault.lock()
            }
        }
        .onChange(of: model.vault.state) { previous, state in
            if state != .unlocked {
                clearImport()
                if previous == .unlocked, state == .locked || state == .empty {
                    unlockFocused = true
                    UIAccessibility.post(notification: .announcement, argument: "Documents locked")
                }
            }
        }
        .onDisappear { clearImport() }
    }

    private var documentList: some View {
        List {
            Group {
                if let problem = message ?? model.vault.problem {
                    Section { Label(problem, systemImage: "exclamationmark.triangle").foregroundStyle(RideTheme.warning) }
                }
                if rebindSucceeded {
                    Section {
                        Label(model.vault.state == .unlocked ? "The document key was rebound."
                              : "The document key was rebound. Unlock the documents again.",
                              systemImage: "checkmark.circle")
                    }
                }
                switch model.vault.state {
                case .empty, .locked:
                    Section {
                        if !model.vault.deletionNeedsRetry {
                            Button("Unlock documents", systemImage: "lock.open") { unlock() }
                                .disabled(model.vault.unlocking)
                                .accessibilityFocused($unlockFocused)
                                .accessibilityIdentifier("vaultUnlockButton")
                        }
                        Text("Documents stay only on this phone and are not in a backup. A new or reset phone won't have them.")
                        Text("Locks after 2 minutes without interaction and when the app becomes inactive. Removing the phone's passcode makes copies unreadable.")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                case .keyLost:
                    Section {
                        Text("These documents can no longer be opened on this phone.")
                            .accessibilityIdentifier("vaultKeyLost")
                    }
                case .unlocked:
                    unlockedSections
                }
                if model.vault.canDeleteAll {
                    Section {
                        Button("Delete all documents", role: .destructive) { confirmingDeleteAll = true }
                            .accessibilityIdentifier("deleteAllVaultDocumentsButton")
                    }
                }
            }
            .listRowBackground(RideTheme.card)
        }
        .rideListStyle()
        .onAnyTouch { model.vault.touch() }
    }

    @ViewBuilder private var unlockedSections: some View {
        if model.vault.documents.isEmpty {
            Section {
                Text("No documents on this phone yet.").foregroundStyle(.secondary)
                    .accessibilityIdentifier("vaultEmptyState")
            }
        } else {
            Section("Documents") {
                ForEach(model.vault.documents) { document in
                    let id = document.id
                    HStack {
                        NavigationLink {
                            VaultDocumentViewer(id: id)
                        } label: {
                            VStack(alignment: .leading) {
                                Text(document.title)
                                Text(document.kind.explanation).font(.caption).foregroundStyle(.secondary)
                                Text(document.expiryDescription(now: model.clock.wallNow)).font(.caption).foregroundStyle(.secondary)
                                if model.vault.missingDocuments.contains(document.id) {
                                    Text("File missing").font(.caption).foregroundStyle(RideTheme.warning)
                                }
                            }
                        }
                        .disabled(model.vault.missingDocuments.contains(document.id))
                        RowMenu(name: document.title) {
                            Button("Edit", systemImage: "pencil") { editing = document }
                            Button("Delete", systemImage: "trash", role: .destructive) { deleting = document }
                        }
                    }
                }
            }
        }
        Section {
            PhotosPicker("Choose a photo", selection: $photo, matching: .images)
                .disabled(model.vault.documents.count >= DocumentVault.maxDocuments)
                .accessibilityIdentifier("vaultPhotoPicker")
            Button("Choose a PDF or image", systemImage: "folder") { importing = true }
                .disabled(model.vault.documents.count >= DocumentVault.maxDocuments)
                .accessibilityIdentifier("vaultFileImportButton")
            Button("Lock documents", systemImage: "lock") { model.vault.lock() }
                .accessibilityIdentifier("vaultLockButton")
        } footer: {
            Text("Up to 20 documents, 15 MiB each. Images are resized and compressed. The original stays where it was. Copies stay only on this phone, are not backed up and won't be on a new or reset phone. Turning off the phone's passcode makes them unreadable for good. Locks after 2 minutes without interaction and when the app becomes inactive.")
        }
        if let reminders = model.vault.reminders {
            Section {
                Toggle("Expiry reminders", isOn: Binding(get: { reminders.enabled }, set: { on in
                    Task { await model.vault.setExpiryReminders(on) }
                }))
                .accessibilityIdentifier("vaultExpiryRemindersToggle")
                if let problem = reminders.problem { Text(problem).foregroundStyle(RideTheme.warning) }
            } footer: {
                Text("Local notifications may appear on the Lock Screen and show the document kind, not its title. Delivery may be delayed or suppressed.")
            }
        }
    }

    private func unlock() {
        message = nil
        rebindSucceeded = false
        Task {
            guard await model.vault.unlock(reason: "Open the documents on this phone") else { return }
            if await model.vault.takeBiometricRebindOffer(), scenePhase == .active { showingRebind = true }
        }
    }

    private func importPhoto() async {
        guard let photo, model.vault.state == .unlocked else { return }
        let attempt = importGeneration
        message = nil
        defer { if self.photo == photo, attempt == importGeneration, !Task.isCancelled { self.photo = nil } }
        do {
            guard let item = try await photo.loadTransferable(type: VaultPendingImport.self) else { throw VaultError.invalidImage }
            guard !Task.isCancelled, attempt == importGeneration, scenePhase == .active, model.vault.state == .unlocked else { return }
            pending = item
        } catch {
            guard !Task.isCancelled, attempt == importGeneration else { return }
            message = "Couldn't read the photo. Choose an image of at most 15 MiB."
        }
    }

    private func importFile(_ result: Result<URL, Error>) {
        guard model.vault.state == .unlocked else { return }
        message = nil
        let attempt = importGeneration
        Task {
            do {
                let url = try result.get()
                let imported = try await Task.detached { try VaultFileReader.read(url) }.value
                guard attempt == importGeneration, scenePhase == .active, model.vault.state == .unlocked else { return }
                pending = imported
            } catch {
                guard attempt == importGeneration else { return }
                switch error {
                case VaultError.tooLarge: message = "A document can be at most 15 MiB."
                case VaultError.corrupt: message = "This PDF can't be read. If it has a password, remove that first."
                default: message = "Couldn't read that file. Try again."
                }
            }
        }
    }

    private func clearImport() {
        importGeneration += 1
        message = nil
        importing = false
        photo = nil
        pending = nil
        editing = nil
        deleting = nil
        showingRebind = false
        confirmingDeleteAll = false
    }
}
