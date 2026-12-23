import SwiftUI

extension SpokenVoice {
    static func load() async -> [SpokenVoice] {
        await Task.detached(priority: .userInitiated) { installed() }.value
    }
}

struct VoicePickerView: View {
    @Environment(AppModel.self) private var model
    @State private var voices: [SpokenVoice] = []

    static let sample = "In 300 metres, turn left onto MG Road."

    var body: some View {
        List {
            Group {
                Section {
                    row("Automatic", detail: SpokenVoice.best(of: voices).map { "The best one installed: \($0.name)" }, id: nil)
                    Button("Test voice", systemImage: "speaker.wave.2.fill") { model.testVoice(Self.sample) }
                        .accessibilityIdentifier("testVoiceButton")
                } footer: {
                    if !voices.isEmpty, !voices.contains(where: { $0.quality > .standard }) {
                        Text("For a more natural voice, download an Enhanced or Premium English voice in the iPhone's Settings, under Accessibility > Spoken Content > Voices.")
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
        .task { voices = await SpokenVoice.load() }
    }

    private static func place(_ language: String) -> String {
        Locale.current.localizedString(forIdentifier: language) ?? language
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
        .accessibilityIdentifier("voice-\(name)")
    }
}
