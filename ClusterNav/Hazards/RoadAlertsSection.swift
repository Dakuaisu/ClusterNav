import SwiftUI

struct RoadAlertsSection: View {
    @Environment(AppModel.self) private var model
    @State private var packCount: Int?

    var body: some View {
        @Bindable var alerts = model.roadAlerts
        Section {
            Toggle("Speed breakers", isOn: $alerts.speedBreakers)
                .accessibilityIdentifier("speedBreakersToggle")
            Toggle("Speed cameras", isOn: $alerts.speedCameras)
                .accessibilityIdentifier("speedCamerasToggle")
            NavigationLink {
                HazardPacksView(store: model.hazardPacks) {
                    model.roadAlerts.invalidate()
                    Task { await refreshCount() }
                }
            } label: {
                LabeledContent("Road alert data", value: packCount.map { "\($0) installed" } ?? "")
            }
            .accessibilityIdentifier("hazardDataLink")
        } header: {
            Text("Road alerts")
        } footer: {
            Text("Road alert data is separate from offline map regions. Not every hazard is mapped; no warning doesn't mean the road is clear. Check that camera warnings are allowed where you ride."
                 + (packCount == 0 ? " No hazard data is installed, so no road alerts are available." : ""))
        }
        .task { await refreshCount() }
    }

    private func refreshCount() async {
        packCount = try? await model.hazardPacks.installedPacks().count
    }
}

struct RoadAlertBanner: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if let warning = model.roadAlerts.current {
            Label(warning.text, systemImage: warning.kind == .speedCamera ? "camera.fill" : "exclamationmark.triangle.fill")
                .font(.subheadline.weight(.semibold))
                .fixedSize(horizontal: false, vertical: true)
                .foregroundStyle(.black)
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(.yellow, in: Capsule())
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("roadAlertBanner")
        }
    }
}
