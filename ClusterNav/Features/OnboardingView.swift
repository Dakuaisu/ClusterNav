import SwiftUI

/// Two screens before the first ride: what the app does, and why it asks for what it asks.
struct OnboardingView: View {
    let finish: () -> Void
    @State private var explainsPermissions = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @AccessibilityFocusState private var isAtTitle: Bool

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 28) {
                if explainsPermissions { permissions } else { welcome }
            }
            .frame(maxWidth: 520, alignment: .leading)
            .padding(.horizontal, 24)
            .padding(.top, 56)
            .padding(.bottom, 24)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        // Each page begins at its top, for the eye and for VoiceOver.
        .id(explainsPermissions)
        .onChange(of: explainsPermissions) { _, _ in isAtTitle = true }
        .safeAreaInset(edge: .bottom) {
            Button {
                if explainsPermissions { return finish() }
                withAnimation(reduceMotion ? nil : RideTheme.motion) { explainsPermissions = true }
            } label: {
                Text("Continue")
            }
            .buttonStyle(PrimaryButtonStyle())
            .accessibilityIdentifier("onboardingContinue")
            .frame(maxWidth: 520)
            .padding(.horizontal, 24)
            .padding(.vertical, 12)
            .background(.bar)
        }
        .interactiveDismissDisabled()
    }

    @ViewBuilder private var welcome: some View {
        title("Directions made for riding")
        card("arrow.triangle.turn.up.right.diamond.fill", "Works with just your iPhone",
             "Turn-by-turn directions on the screen, on the Lock Screen and through your helmet headset.")
        card("gauge.with.dots.needle.67percent", "And on your bike's dashboard",
             "Turn arrows and distances can show there too on a Pulsar N250 or a bike with the same dashboard, and as an experiment on some Suzuki, TVS, Royal Enfield, Kawasaki, Honda, Hero and MV Agusta dashboards. It's optional.")
        card("person.2.fill", "Alone or with friends",
             "Follow GPX routes, record rides if you want to, and see each other on the map in a group ride.")
    }

    @ViewBuilder private var permissions: some View {
        title("What the app asks for")
        card("location.fill", "Location",
             "Finds routes and keeps directions going while you ride, with the phone locked too. It is also used to record rides if you turn that on, to share your position in a group ride you join, and to remember where you parked. iOS asks next.")
        card("antenna.radiowaves.left.and.right", "Bluetooth",
             "Only for sending turn arrows to your bike's dashboard. iOS asks when you first look for your bike on the Bike tab. Directions work without it.")
        Text("Recorded rides and saved places stay on this phone. Apple Maps gets your position to find routes. You can change both choices in the iPhone's Settings.")
            .font(.footnote)
            .foregroundStyle(.secondary)
    }

    private func title(_ text: String) -> some View {
        Text(text).font(.largeTitle.weight(.bold)).accessibilityAddTraits(.isHeader).accessibilityFocused($isAtTitle)
    }

    private func card(_ symbol: String, _ heading: String, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 16) {
            Image(systemName: symbol)
                .font(.title2)
                .foregroundStyle(RideTheme.cobalt)
                .frame(width: 36)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 4) {
                Text(heading).font(.headline)
                Text(text).foregroundStyle(.secondary)
            }
        }
        .fixedSize(horizontal: false, vertical: true)
        .accessibilityElement(children: .combine)
    }
}
