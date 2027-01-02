import SwiftUI

extension View {
    /// Liquid Glass where the system has it, a frosted material before iOS 26, and a solid surface
    /// for riders who asked for less transparency or more contrast.
    func glassSurface(_ shape: some InsettableShape, tint: Color? = nil, interactive: Bool = false) -> some View {
        modifier(GlassSurface(shape: shape, tint: tint, interactive: interactive))
    }

    /// For what floats over the map. While riding it is always light on dark, also over a bright map by day.
    func mapGlassSurface(_ shape: some InsettableShape, interactive: Bool = false) -> some View {
        modifier(MapGlass(shape: shape, interactive: interactive))
    }

    /// Bike and History: a calm backdrop with translucent cards on it.
    func rideListStyle() -> some View {
        scrollContentBackground(.hidden).background(RideBackdrop())
    }
}

private struct GlassSurface<S: InsettableShape>: ViewModifier {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast
    let shape: S
    let tint: Color?
    let interactive: Bool

    @ViewBuilder
    func body(content: Content) -> some View {
        if reduceTransparency || contrast == .increased {
            content
                .background(colorScheme == .dark ? Color.black : Color(.systemBackground), in: shape)
                .overlay(shape.strokeBorder(Color.primary.opacity(0.5), lineWidth: 1))
        } else if #available(iOS 26.0, *) {
            content.glassEffect(.regular.tint(tint).interactive(interactive), in: shape)
        } else {
            content.background {
                ZStack {
                    shape.fill(.regularMaterial)
                    if let tint { shape.fill(tint) }
                }
                .compositingGroup()
                .shadow(color: .black.opacity(0.18), radius: 16, y: 6)
            }
            .overlay(shape.strokeBorder(.white.opacity(0.22), lineWidth: 0.7))
        }
    }
}

private struct MapGlass<S: InsettableShape>: ViewModifier {
    @Environment(\.colorScheme) private var colorScheme
    let shape: S
    let interactive: Bool

    func body(content: Content) -> some View {
        content.glassSurface(shape, tint: colorScheme == .dark ? RideTheme.overMap : nil, interactive: interactive)
    }
}

/// Neighbouring glass shapes must share one container to blend and render cheaply.
struct GlassGroup<Content: View>: View {
    var spacing: CGFloat = 12
    @ViewBuilder let content: Content

    var body: some View {
        if #available(iOS 26.0, *) {
            GlassEffectContainer(spacing: spacing) { content }
        } else {
            content
        }
    }
}

struct RideBackdrop: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast

    var body: some View {
        let glow = reduceTransparency || contrast == .increased ? 0 : colorScheme == .dark ? 0.34 : 0.20
        ZStack {
            Color(.systemGroupedBackground)
            RadialGradient(colors: [RideTheme.cobalt.opacity(glow), .clear], center: .topLeading,
                           startRadius: 0, endRadius: 460)
            RadialGradient(colors: [Color.cyan.opacity(glow * 0.55), .clear], center: .bottomTrailing,
                           startRadius: 0, endRadius: 420)
        }
        .ignoresSafeArea()
    }
}

/// Round glass control floating over the map.
struct GlassCircleButton: View {
    @Environment(AppModel.self) private var model
    let systemImage: String
    let action: () -> Void

    /// Larger during a ride, a simulated one too.
    private var size: CGFloat { model.isRiding || model.freeRide != nil ? RideTheme.ridingTarget : 48 }

    var body: some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.title3.weight(.semibold))
                .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                .foregroundStyle(.primary)
                .frame(width: size, height: size)
                .contentShape(Circle())
        }
        .buttonStyle(PressStyle())
        .mapGlassSurface(Circle(), interactive: true)
    }
}

/// Gives every custom control the same soft press response.
struct PressStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .opacity(isEnabled ? (configuration.isPressed ? 0.75 : 1) : 0.45)
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.96 : 1)
            .animation(reduceMotion ? nil : .spring(response: 0.25, dampingFraction: 0.7), value: configuration.isPressed)
    }
}

/// Quick-action pill used inside a glass panel, where nested glass would turn muddy.
struct PillStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.subheadline.weight(.semibold))
            .lineLimit(2)
            .multilineTextAlignment(.center)
            .padding(.horizontal, 14)
            .padding(.vertical, 4)
            .frame(maxWidth: .infinity, minHeight: RideTheme.parkedTarget)
            .background(Color.primary.opacity(configuration.isPressed ? 0.16 : 0.08), in: Capsule())
            .contentShape(Capsule())
            .opacity(isEnabled ? 1 : 0.45)
            .animation(reduceMotion ? nil : .easeOut(duration: 0.15), value: configuration.isPressed)
    }
}

extension View {
    /// Keeps a screen's main action in thumb reach, in the same place however long the screen is.
    func bottomActions(isShown: Bool = true, @ViewBuilder _ actions: () -> some View) -> some View {
        safeAreaInset(edge: .bottom, spacing: 0) {
            if isShown {
                actions()
                    .frame(maxWidth: 520)
                    .padding(.horizontal, 20)
                    .padding(.vertical, 10)
                    .frame(maxWidth: .infinity)
                    .background(.bar)
            }
        }
    }

    /// On a button with the system's prominent style, which turns grey while it can't be used.
    func prominentLabel() -> some View { modifier(ProminentLabel()) }
}

private struct ProminentLabel: ViewModifier {
    @Environment(\.isEnabled) private var isEnabled

    func body(content: Content) -> some View {
        content.foregroundStyle(isEnabled ? AnyShapeStyle(RideTheme.onCobalt) : AnyShapeStyle(.secondary))
    }
}

/// The one main action on a screen.
struct PrimaryButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.title3.weight(.bold))
            .foregroundStyle(RideTheme.onCobalt)
            .frame(maxWidth: .infinity, minHeight: RideTheme.ridingTarget)
            .background(RideTheme.cobalt.gradient, in: Capsule())
            .contentShape(Capsule())
            .opacity(isEnabled ? (configuration.isPressed ? 0.75 : 1) : 0.45)
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.97 : 1)
            .animation(reduceMotion ? nil : .spring(response: 0.25, dampingFraction: 0.7), value: configuration.isPressed)
    }
}

/// The visible way to change or remove a saved row; swiping alone is easy to miss.
struct RowMenu<Items: View>: View {
    let name: String
    @ViewBuilder let items: Items

    var body: some View {
        Menu {
            items
        } label: {
            Image(systemName: "ellipsis.circle")
                .font(.title3)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .accessibilityLabel("Options for \(name)")
        .accessibilityIdentifier("options-\(name)")
    }
}
