import SwiftUI

enum RidePanelSize: Int, CaseIterable {
    case compact, medium, expanded

    var label: String {
        switch self {
        case .compact: "Compact"
        case .medium: "Medium"
        case .expanded: "Expanded"
        }
    }

    var fraction: CGFloat {
        switch self {
        case .compact: 0.26
        case .medium: 0.52
        case .expanded: 0.82
        }
    }

    func adjusted(by amount: Int) -> Self {
        Self(rawValue: min(max(rawValue + amount, 0), Self.allCases.count - 1)) ?? self
    }
}

struct RidePanel<Content: View, Footer: View>: View {
    @Binding private var size: RidePanelSize
    let availableHeight: CGFloat
    /// What is really left beside the controls around it, which grow with text size and group news.
    let limit: CGFloat
    private let onSettle: (CGFloat) -> Void
    private let content: Content
    private let footer: Footer
    /// Springs back together with the size change, so letting go never jumps.
    @GestureState(resetTransaction: Transaction(animation: RideTheme.motion)) private var dragTranslation: CGFloat = 0
    @State private var footerHeight: CGFloat = 0
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    init(size: Binding<RidePanelSize>, availableHeight: CGFloat, limit: CGFloat, onSettle: @escaping (CGFloat) -> Void,
         @ViewBuilder content: () -> Content, @ViewBuilder footer: () -> Footer) {
        _size = size
        self.availableHeight = availableHeight
        self.limit = limit
        self.onSettle = onSettle
        self.content = content()
        self.footer = footer()
    }

    var body: some View {
        VStack(spacing: 0) {
            Button {
                setSize(size == .expanded ? .compact : size.adjusted(by: 1))
            } label: {
                Capsule()
                    .fill(.secondary.opacity(0.45))
                    .frame(width: 40, height: 5)
                    .padding(.top, 11)
                    .frame(maxWidth: .infinity, minHeight: Self.handleHeight, alignment: .top)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Resize ride planning panel")
            .accessibilityValue(size.label)
            .accessibilityHint("Swipe up or down to adjust. Double-tap to cycle through sizes.")
            .accessibilityAdjustableAction { direction in
                switch direction {
                case .increment: setSize(size.adjusted(by: 1))
                case .decrement: setSize(size.adjusted(by: -1))
                @unknown default: break
                }
            }
            .gesture(DragGesture(minimumDistance: 8, coordinateSpace: .global)
                .updating($dragTranslation) { value, state, _ in state = value.translation.height }
                .onEnded { value in
                    let target = height(for: size) - value.predictedEndTranslation.height
                    let nearest = RidePanelSize.allCases.min {
                        abs(height(for: $0) - target) < abs(height(for: $1) - target)
                    } ?? size
                    setSize(nearest)
                })

            content.frame(maxWidth: .infinity, maxHeight: .infinity)
            footer.layoutPriority(1)
                .background {
                    GeometryReader { geometry in
                        Color.clear.preference(key: RidePanelFooterHeight.self, value: geometry.size.height)
                    }
                }
        }
        .frame(height: displayedHeight)
        // Glass alone takes on the colour of the map, most of all over the sea.
        .background(Color(.systemGroupedBackground).opacity(0.8))
        .clipShape(shape)
        .glassSurface(shape, tint: Color(.systemGroupedBackground).opacity(0.8))
        .onChange(of: height(for: size), initial: true) { _, height in onSettle(height) }
        .onPreferenceChange(RidePanelFooterHeight.self) { footerHeight = $0 }
    }

    private var shape: RoundedRectangle { RoundedRectangle(cornerRadius: 30, style: .continuous) }

    private var displayedHeight: CGFloat {
        min(max(height(for: size) - dragTranslation, minimumHeight), maximumHeight)
    }

    private var maximumHeight: CGFloat {
        let preferredMapSpace = min(120, availableHeight * 0.18)
        let minimumMapSpace = min(80, availableHeight * 0.15)
        let spaceForControls = min(availableHeight - minimumMapSpace, Self.handleHeight + footerHeight + 72)
        return max(0, min(max(availableHeight - preferredMapSpace, spaceForControls), limit))
    }

    private var minimumHeight: CGFloat {
        min(max(168, Self.handleHeight + footerHeight + 72), maximumHeight)
    }

    private static var handleHeight: CGFloat { 44 }

    private func height(for size: RidePanelSize) -> CGFloat {
        min(max(minimumHeight, availableHeight * size.fraction), maximumHeight)
    }

    private func setSize(_ newSize: RidePanelSize) {
        withAnimation(reduceMotion ? nil : RideTheme.motion) { size = newSize }
    }
}

private struct RidePanelFooterHeight: PreferenceKey {
    static let defaultValue: CGFloat = 0

    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = max(value, nextValue())
    }
}
