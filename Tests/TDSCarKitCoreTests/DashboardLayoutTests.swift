import XCTest
@testable import TDSCarKitCore

final class DashboardLayoutTests: XCTestCase {
    func testCompatibilityDefaultsToGPSAndRespectsExplicitPattern() {
        for mode in [ProjectionStyle.carPlay, .hybrid, .speedometer, .testPattern] {
            XCTAssertEqual(mode.resolved(localCarPlayUnavailable: false), mode)
            XCTAssertEqual(mode.resolved(localCarPlayUnavailable: true), mode == .testPattern ? .testPattern : .speedometer)
        }
    }

    func testLandscapeCalibrationAndTouch() {
        let area = CGRect(x: 32, y: 24, width: 896, height: 368)
        let layout = DashboardLayout(area: area, style: .hybrid, divisor: 3)
        XCTAssertEqual(layout.carPlay, CGRect(x: 32, y: 24, width: 598, height: 368))
        XCTAssertEqual(layout.panel, CGRect(x: 630, y: 24, width: 298, height: 368))
        XCTAssertTrue(layout.acceptsTouch(x: 0.5, y: 0.5, width: 960, height: 416))
        XCTAssertFalse(layout.acceptsTouch(x: 0.8, y: 0.5, width: 960, height: 416))
        XCTAssertFalse(layout.acceptsTouch(x: 0, y: 0, width: 960, height: 416))
    }

    func testPortraitAndOtherModes() {
        let area = CGRect(x: 0, y: 0, width: 720, height: 792)
        let layout = DashboardLayout(area: area, style: .hybrid, divisor: 4)
        XCTAssertEqual(layout.panel, CGRect(x: 0, y: 594, width: 720, height: 198))
        XCTAssertEqual(layout.carPlay.height, 594)
        for style in [ProjectionStyle.speedometer, .testPattern] {
            let single = DashboardLayout(area: area, style: style, divisor: 3)
            XCTAssertEqual(single.panel, area)
            XCTAssertTrue(single.carPlay.isEmpty)
        }
        XCTAssertEqual(DashboardLayout(area: area, style: .carPlay, divisor: 3).carPlay, area)
    }

    func testSmallDisplay() {
        for width in stride(from: 320, through: 1280, by: 2) {
            let area = CGRect(x: 0, y: 0, width: width, height: 320)
            let layout = DashboardLayout(area: area, style: .hybrid, divisor: 3)
            XCTAssertEqual(layout.panel.width + layout.carPlay.width, area.width)
            XCTAssertGreaterThanOrEqual(layout.carPlay.width, 320)
            XCTAssertEqual(Int(layout.panel.width) % 2, 0)
            XCTAssertEqual(layout.panel.isEmpty, width < 400)
        }
    }

    func testSpeed() {
        let now = Date()
        let sample = DashboardSpeed(metersPerSecond: 12.5, accuracy: 1, timestamp: now)
        XCTAssertEqual(sample?.value(at: now), 45)
        XCTAssertNil(sample?.value(at: now.addingTimeInterval(6)))
        XCTAssertNil(sample?.value(at: now.addingTimeInterval(-2)))
        XCTAssertNil(DashboardSpeed(metersPerSecond: -1, accuracy: 1, timestamp: now))
        XCTAssertNil(DashboardSpeed(metersPerSecond: 10, accuracy: -1, timestamp: now))
        XCTAssertEqual(DashboardSpeed(metersPerSecond: 0, accuracy: 1, timestamp: now)?.kmh, 0)
    }
}
