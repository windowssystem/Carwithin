import Foundation

enum ProjectionStyle: Int {
    case carPlay, hybrid, speedometer, testPattern

    func resolved(localCarPlayUnavailable: Bool) -> Self {
        localCarPlayUnavailable && !standalone ? .speedometer : self
    }

    var standalone: Bool { self == .speedometer || self == .testPattern }
    var needsSpeed: Bool { self == .speedometer || self == .hybrid }
}

/// All rectangles use the final output's pixel coordinates, origin at top left.
struct DashboardLayout {
    let carPlay: CGRect
    let panel: CGRect

    init(area: CGRect, style: ProjectionStyle, divisor: Int) {
        if style == .hybrid {
            let wide = area.width >= area.height
            let length = Int(wide ? area.width : area.height)
            let strip = min(length / (divisor == 4 ? 4 : 3), length - 320) & ~1
            if strip >= 80 {
                (panel, carPlay) = area.divided(atDistance: CGFloat(strip), from: wide ? .maxXEdge : .maxYEdge)
                return
            }
        }
        carPlay = style.standalone ? .zero : area
        panel = style.standalone ? area : .zero
    }

    func acceptsTouch(x: Double, y: Double, width: Int, height: Int) -> Bool {
        carPlay.contains(CGPoint(x: (x * Double(width - 1)).rounded(), y: (y * Double(height - 1)).rounded()))
    }
}

struct DashboardSpeed {
    let kmh: Int
    let timestamp: Date

    init?(metersPerSecond: Double, accuracy: Double, timestamp: Date) {
        guard metersPerSecond.isFinite, (0...277.5).contains(metersPerSecond),
              accuracy.isFinite, accuracy >= 0 else { return nil }
        kmh = Int((metersPerSecond * 3.6).rounded())
        self.timestamp = timestamp
    }

    func value(at date: Date) -> Int? {
        (0...5).contains(date.timeIntervalSince(timestamp)) ? kmh : nil
    }
}
