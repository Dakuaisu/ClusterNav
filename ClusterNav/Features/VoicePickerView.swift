import AVFoundation
import RideCore
import SwiftUI

extension SpokenVoice {
    static func load() async -> [SpokenVoice] {
        await Task.detached(priority: .userInitiated) { installed() }.value
    }
}

struct VoicePickerView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @State private var revision = 0
    @State private var voices: [SpokenVoice] = []
    @State private var loaded = false

    static let sample = SpokenLine("In 300 metres, turn left onto MG Road.", "En 300 metros, gira a la izquierda por Calle Mayor.")

    var body: some View {
        List {
            Group {
                Section {
                    row("Automatic", detail: SpokenVoice.best(of: voices).map { "The best one installed: \($0.name)" }, id: nil)
                    Button("Test voice", systemImage: "speaker.wave.2.fill") { model.testVoice(Self.sample) }
                        .accessibilityIdentifier("testVoiceButton")
                    if let reason = model.voice.holdReason {
                        Label(reason, systemImage: "speaker.slash").foregroundStyle(RideTheme.warning)
                    }
                } footer: {
                    let better = voices.isEmpty || voices.contains { $0.quality > .standard } ? ""
                        : " For a more natural one, download an Enhanced or Premium voice in the iPhone's Settings, under Accessibility > Spoken Content > Voices."
                    Text("Directions are spoken in the voice's own language, English or Spanish." + better)
                }
                Section("Helmet headsets") {
                    Text("Keep your headset firmware current. Check Audio Multitasking in the Sena app or Parallel Audio Streaming in the Cardo app. Cardo says Parallel Audio Streaming may not work properly with some iOS devices.")
                }
                if !loaded {
                    Section { ProgressView("Finding installed voices…") }
                } else if voices.isEmpty {
                    Section { Text("No compatible voices found.") }
                }
                if loaded, let identifier = model.voiceIdentifier, !voices.contains(where: { $0.id == identifier }) {
                    Section {
                        Text("Your selected voice is no longer installed. Another voice is used if available.")
                    }
                }
                ForEach(SpokenVoice.Quality.allCases.reversed(), id: \.self) { quality in
                    let found = voices.filter { $0.quality == quality }.sorted { ($0.language, $0.name) < ($1.language, $1.name) }
                    if !found.isEmpty {
                        Section(quality.title) {
                            ForEach(found) { row($0.name, detail: Self.place($0.language), id: $0.id) }
                        }
                    }
                }
            }
            .listRowBackground(RideTheme.card)
        }
        .rideListStyle()
        .navigationTitle("Voice")
        .navigationBarTitleDisplayMode(.inline)
        .onReceive(NotificationCenter.default.publisher(for: AVSpeechSynthesizer.availableVoicesDidChangeNotification)) { _ in revision += 1 }
        .onChange(of: scenePhase) { if scenePhase == .active { revision += 1 } }
        .task(id: revision) {
            loaded = false
            let installed = await SpokenVoice.load()
            guard !Task.isCancelled else { return }
            voices = installed
            loaded = true
        }
        .onDisappear { model.voice.stopSample() }
    }

    private static func place(_ language: String) -> String {
        Locale.current.localizedString(forIdentifier: language) ?? language
    }

    static func selectionSummary(_ identifier: String?, voices: [SpokenVoice]?) -> String {
        guard let identifier else { return "Automatic" }
        guard let voices else { return "Finding voice…" }
        return voices.first { $0.id == identifier }?.name ?? "Selected voice no longer installed"
    }

    private func row(_ name: String, detail: String?, id: String?) -> some View {
        Button {
            model.voiceIdentifier = id
            model.testVoice(Self.sample)
        } label: {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(name).foregroundStyle(Color.primary)
                    if let detail { Text(detail).font(.caption).foregroundStyle(Color.secondary) }
                }
                Spacer(minLength: 0)
                if model.voiceIdentifier == id { Image(systemName: "checkmark").foregroundStyle(.tint) }
            }
            .contentShape(Rectangle())
        }
        .accessibilityAddTraits(model.voiceIdentifier == id ? .isSelected : [])
        .accessibilityIdentifier("voice-\(id ?? "automatic")")
    }
}
