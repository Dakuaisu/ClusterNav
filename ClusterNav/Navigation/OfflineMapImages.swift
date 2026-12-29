import UIKit

/// What the offline map draws that isn't in its icon sheet. The pins look as they do on Apple's map.
@MainActor
enum OfflineMapImages {
    /// A chevron that points up; the map turns it.
    static let riderArrow = draw(28) { context, size in
        let arrow = UIBezierPath()
        arrow.move(to: CGPoint(x: size / 2, y: 2))
        arrow.addLine(to: CGPoint(x: size - 4, y: size - 3))
        arrow.addLine(to: CGPoint(x: size / 2, y: size - 9))
        arrow.addLine(to: CGPoint(x: 4, y: size - 3))
        arrow.close()
        arrow.lineJoinStyle = .round
        arrow.lineWidth = 3
        UIColor.white.setStroke()
        arrow.stroke()
        UIColor.systemBlue.setFill()
        arrow.fill()
    }

    static let riderDot = draw(16) { _, size in
        UIColor.white.setFill()
        UIBezierPath(ovalIn: CGRect(x: 0, y: 0, width: size, height: size)).fill()
        UIColor.systemBlue.setFill()
        UIBezierPath(ovalIn: CGRect(x: 2.5, y: 2.5, width: size - 5, height: size - 5)).fill()
    }

    static func pin(symbol: String) -> UIImage {
        draw(26) { _, size in
            UIColor.white.setFill()
            UIBezierPath(ovalIn: CGRect(x: 0, y: 0, width: size, height: size)).fill()
            UIColor.systemIndigo.setFill()
            UIBezierPath(ovalIn: CGRect(x: 1.5, y: 1.5, width: size - 3, height: size - 3)).fill()
            let icon = UIImage(systemName: symbol, withConfiguration: UIImage.SymbolConfiguration(pointSize: 11, weight: .bold))?.withTintColor(.white, renderingMode: .alwaysOriginal)
            if let icon { icon.draw(at: CGPoint(x: (size - icon.size.width) / 2, y: (size - icon.size.height) / 2)) }
        }
    }

    private static func draw(_ size: CGFloat, _ drawing: (CGContext, CGFloat) -> Void) -> UIImage {
        UIGraphicsImageRenderer(size: CGSize(width: size, height: size)).image { drawing($0.cgContext, size) }
    }
}
