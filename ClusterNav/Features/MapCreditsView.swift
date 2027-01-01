import SwiftUI

/// In sight for as long as the offline map is, as the licence of its data asks. It opens a page that works without a connection.
struct MapCredit: View {
    @Environment(AppModel.self) private var model
    @State private var showsCredits = false

    var body: some View {
        Button { showsCredits = true } label: {
            Text("Offline map · © OpenStreetMap")
                .font(.caption2.weight(.medium))
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .frame(minWidth: target, minHeight: target)
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .mapGlassSurface(Capsule())
        .accessibilityLabel("Offline map. Map data from OpenStreetMap. Credits")
        .accessibilityIdentifier("mapCreditButton")
        .sheet(isPresented: $showsCredits) {
            NavigationStack {
                MapCreditsView()
                    .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { showsCredits = false } } }
            }
        }
    }

    private var target: CGFloat {
        model.isRiding || model.freeRide != nil ? RideTheme.ridingTarget : RideTheme.parkedTarget
    }
}

struct MapCreditsView: View {
    var body: some View {
        LicenceView(title: "Map credits", file: .offline)
            .safeAreaInset(edge: .bottom) {
                Link("openstreetmap.org/copyright", destination: URL(string: "https://www.openstreetmap.org/copyright")!)
                    .font(.footnote)
                    .padding(.vertical, 10)
                    .frame(maxWidth: .infinity)
                    .background(.bar)
            }
    }
}
