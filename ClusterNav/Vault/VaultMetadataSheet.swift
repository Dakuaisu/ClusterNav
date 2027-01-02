import SwiftUI

struct VaultMetadataSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    let imported: VaultPendingImport?
    let document: VaultDocument?
    @State private var kind: VaultDocument.Kind
    @State private var title: String
    @State private var hasExpiry: Bool
    @State private var expiry: Date
    @State private var problem: String?
    @State private var saving = false

    init(imported: VaultPendingImport? = nil, document: VaultDocument? = nil) {
        self.imported = imported
        self.document = document
        _kind = State(initialValue: document?.kind ?? .registration)
        _title = State(initialValue: document?.title ?? "")
        _hasExpiry = State(initialValue: document?.expiry != nil)
        _expiry = State(initialValue: document?.expiry ?? Date())
    }

    var body: some View {
        NavigationStack {
            if scenePhase != .active || model.vault.state != .unlocked {
                Color(uiColor: .systemBackground).ignoresSafeArea()
            } else {
                form
            }
        }
        .privacySensitive()
        .disabled(saving)
        .interactiveDismissDisabled(saving)
        .onAnyTouch { model.vault.touch() }
        .onChange(of: model.vault.state) { _, state in if state != .unlocked { dismiss() } }
        .onChange(of: scenePhase) { _, phase in if phase != .active { dismiss() } }
    }

    private var form: some View {
        Form {
            Picker("Kind", selection: $kind) {
                ForEach(VaultDocument.Kind.allCases, id: \.self) { Text($0.explanation).tag($0) }
            }
            .accessibilityIdentifier("vaultKindPicker")
            TextField("Title (optional)", text: $title).accessibilityIdentifier("vaultTitleField")
            Text("If you leave the title blank, the document kind is used.").font(.footnote).foregroundStyle(.secondary)
            Toggle("Has an expiry date", isOn: $hasExpiry).accessibilityIdentifier("vaultExpiryToggle")
            if hasExpiry { DatePicker("Expires", selection: $expiry, displayedComponents: .date).accessibilityIdentifier("vaultExpiryPicker") }
            if let problem { Text(problem).foregroundStyle(RideTheme.warning) }
            if imported != nil {
                Text("The original stays where it was. This copy stays only on this phone and is not in a backup. A new or reset phone won't have it, and turning off the phone's passcode makes it unreadable for good.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        }
        .navigationTitle(document == nil ? "Add document" : "Edit document")
        .toolbar {
            ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
            ToolbarItem(placement: .confirmationAction) {
                Button("Save") { Task { await save() } }.accessibilityIdentifier("saveVaultDocumentButton")
            }
        }
    }

    private func save() async {
        guard !saving else { return }
        saving = true
        defer { saving = false }
        do {
            if let document {
                try model.vault.update(document.id, kind: kind, title: title, expiry: hasExpiry ? expiry : nil)
            } else if let imported {
                _ = try await model.vault.add(imported.data, kind: kind, title: title, expiry: hasExpiry ? expiry : nil,
                                        contentType: imported.contentType, now: model.clock.wallNow)
            }
            dismiss()
        } catch VaultError.invalidImage {
            problem = "This image can't be read. Choose another photo or file."
        } catch VaultError.tooLarge {
            problem = "A document can be at most 15 MiB."
        } catch VaultError.tooMany {
            problem = "The vault holds at most 20 documents."
        } catch {
            problem = "Couldn't save the document. Unlock the vault and try again."
        }
    }
}
