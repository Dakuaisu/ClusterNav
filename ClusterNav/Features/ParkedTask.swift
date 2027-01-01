import SwiftUI

/// Settings, records and the like are for a rider who has stopped, or a passenger. The app can't know which,
/// so during a ride it asks once each time such a screen opens. The way back to the ride is the large button.
private struct ParkedTask: ViewModifier {
    @Environment(AppModel.self) private var model
    let title: String
    let leave: () -> Void
    @State private var confirmed = false

    func body(content: Content) -> some View {
        if model.mayBeMoving, !confirmed {
            PullOverView(title: title, leave: leave) { confirmed = true }
        } else {
            // Starting a ride from here doesn't take the screen away.
            content.onAppear { confirmed = true }.onDisappear { confirmed = false }
        }
    }
}

struct PullOverView: View {
    let title: String
    let leave: () -> Void
    let proceed: () -> Void
    @AccessibilityFocusState private var isAtTitle: Bool

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Image(systemName: "hand.raised.fill").font(.largeTitle).foregroundStyle(RideTheme.warning).accessibilityHidden(true)
                Text(title).font(.title2.weight(.bold)).accessibilityAddTraits(.isHeader).accessibilityFocused($isAtTitle)
                    .accessibilityIdentifier("pullOver")
                Text("Directions go on meanwhile.").foregroundStyle(.white.opacity(0.85))
            }
            .frame(maxWidth: 520, alignment: .leading)
            .padding(24)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .safeAreaInset(edge: .bottom) {
            VStack(spacing: 12) {
                Button("Return to ride", action: leave)
                    .buttonStyle(PrimaryButtonStyle())
                    .accessibilityIdentifier("returnToRideButton")
                Button(action: proceed) {
                    Text("I've stopped, or I'm a passenger")
                        .font(.headline)
                        .frame(maxWidth: .infinity, minHeight: RideTheme.ridingTarget)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressStyle())
                .accessibilityIdentifier("parkedConfirmButton")
            }
            .frame(maxWidth: 520)
            .padding(.horizontal, 24)
            .padding(.vertical, 12)
        }
        .foregroundStyle(.white)
        .background(Color.black.ignoresSafeArea())
        .environment(\.colorScheme, .dark)
        .onAppear { isAtTitle = true }
    }
}

/// From another tab the ride goes on unseen.
private struct ReturnToRide: ViewModifier {
    @Environment(AppModel.self) private var model

    func body(content: Content) -> some View {
        content.safeAreaInset(edge: .top, spacing: 0) {
            if model.isRiding || model.freeRide != nil {
                Button { model.selectedTab = .ride } label: {
                    Label("Ride in progress. Return to ride", systemImage: "location.north.line.fill")
                        .font(.headline)
                        .foregroundStyle(RideTheme.onCobalt)
                        .frame(maxWidth: .infinity, minHeight: RideTheme.ridingTarget)
                        .background(RideTheme.cobalt)
                        .contentShape(Rectangle())
                }
                .buttonStyle(PressStyle())
                .accessibilityIdentifier("rideInProgressButton")
            }
        }
    }
}

extension View {
    /// `leave` closes the screen or goes back to the ride.
    func parkedTask(_ title: String, leave: @escaping () -> Void) -> some View { modifier(ParkedTask(title: title, leave: leave)) }

    func returnsToRide() -> some View { modifier(ReturnToRide()) }
}
