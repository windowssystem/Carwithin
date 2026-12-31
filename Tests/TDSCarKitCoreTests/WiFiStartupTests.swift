import XCTest
@testable import TDSCarKitCore

final class WiFiStartupTests: XCTestCase {
    func testColdStartAndSubsequentNetworkChanges() {
        var state = WiFiStartupStability()
        let ip = "192.168.1.21"
        state.beginObserving(ip)
        XCTAssertEqual(state.stableAddress(ip, now: 0), ip)
        XCTAssertNil(state.lastChange)
        XCTAssertNil(state.stableAddress("192.168.1.22", now: 1))
        XCTAssertNil(state.stableAddress(ip, now: 2))
        XCTAssertEqual(state.stableAddress(ip, now: 5), ip)
        state.invalidate()
        XCTAssertNil(state.stableAddress(ip, now: 6))
        XCTAssertEqual(state.stableAddress(ip, now: 9), ip)
        var offline = WiFiStartupStability()
        offline.beginObserving(nil)
        XCTAssertNil(offline.stableAddress(ip, now: 1))
        XCTAssertEqual(offline.stableAddress(ip, now: 4), ip)
    }

    func testBrowserWaitsForStableAddressAcrossWiFiTransitions() {
        var stability = WiFiStartupStability()
        XCTAssertNil(stability.stableAddress("192.168.1.2", now: 0))
        XCTAssertNil(stability.stableAddress("192.168.1.2", now: 2))
        XCTAssertNil(stability.stableAddress("192.168.1.162", now: 2.5))
        XCTAssertNil(stability.stableAddress("192.168.1.162", now: 5))
        XCTAssertEqual(stability.stableAddress("192.168.1.162", now: 5.5), "192.168.1.162")
        XCTAssertEqual(stability.lastChange, 2.5)
        stability.invalidate()
        XCTAssertNil(stability.stableAddress("192.168.1.162", now: 10))
        XCTAssertNil(stability.stableAddress(nil, now: 20))
        XCTAssertNil(stability.stableAddress("192.168.1.162", now: 21))
        XCTAssertEqual(stability.stableAddress("192.168.1.162", now: 24), "192.168.1.162")
    }

    func testDHCPAndReturnFromSettings() {
        let gate = WiFiStartup(now: 0, vehicle: false)
        for i in 0..<40 {
            XCTAssertEqual(gate.sample(now: Double(i)/2, active: true, address: "169.254.3.231"), .wait)
        }
        XCTAssertEqual(gate.sample(now: 21, active: true, address: "192.168.1.2"), .wait)
        XCTAssertEqual(gate.sample(now: 100, active: false, address: "192.168.1.2"), .wait)
        XCTAssertEqual(gate.sample(now: 101, active: true, address: "192.168.1.2"), .wait)
        XCTAssertEqual(gate.sample(now: 102, active: true, address: "192.168.1.3"), .wait)
        XCTAssertEqual(gate.sample(now: 103, active: true, address: "192.168.1.3"), .ready)
    }
    func testNoLateStartOrEndlessWait() {
        for vehicle in [true, false] {
            let gate = WiFiStartup(now: 0, vehicle: vehicle)
            let count = vehicle ? 120 : 60
            for i in 1...count {
                XCTAssertEqual(gate.sample(now: Double(i)/2, active: true, address: nil), i == count ? .expired : .wait)
            }
        }
        let expired = WiFiStartup(now: 1, vehicle: false)
        XCTAssertEqual(expired.sample(now: 302, active: true, address: "10.0.0.5"), .expired)
    }

    func testCancellationAndReplacement() {
        for initial in [nil, "10.0.0.1"] {
            let stale = WiFiStartup(now: 0, vehicle: false, monitoring: initial)
            XCTAssertEqual(stale.sample(now: 1, active: true, address: "10.0.0.2"), .wait)
            stale.cancel()
            let current = WiFiStartup(now: 2, vehicle: false)
            for t in 3...6 {
                XCTAssertEqual(stale.sample(now: Double(t), active: true, address: "10.0.0.2"), .finished)
            }
            XCTAssertEqual(current.sample(now: 3, active: true, address: "10.0.0.2"), .wait)
            XCTAssertEqual(current.sample(now: 4, active: true, address: "10.0.0.2"), .ready)
            XCTAssertEqual(current.sample(now: 5, active: true, address: "10.0.0.2"), .finished)
        }
    }

    func testSuspensionWithoutBackgroundTick() {
        let gate = WiFiStartup(now: 0, vehicle: false)
        XCTAssertEqual(gate.sample(now: 1, active: true, address: "10.0.0.2"), .wait)
        gate.pause()
        XCTAssertEqual(gate.sample(now: 55, active: true, address: "10.0.0.2"), .wait)
        XCTAssertEqual(gate.sample(now: 56, active: true, address: "10.0.0.2"), .ready)
    }

    func testRejectUnusableAddresses() {
        let gate = WiFiStartup(now: 0, vehicle: false)
        for ip in ["", "0.0.0.0", "169.254.3.231", "127.0.0.1", "224.0.0.1", "10.1.2", "10.1.1.256", "::1"] {
            for _ in 0..<3 { XCTAssertEqual(gate.sample(now: 1, active: true, address: ip), .wait) }
        }
    }

    func testRecoveryAfterLossOrSwitch() {
        for ip in ["10.0.0.2", "10.0.0.3"] {
            let gate = WiFiStartup(now: 0, vehicle: false, monitoring: "10.0.0.2")
            for t in 1...4 { XCTAssertEqual(gate.sample(now: Double(t), active: true, address: "10.0.0.2"), .wait) }
            if ip == "10.0.0.2" {
                XCTAssertEqual(gate.sample(now: 5, active: true, address: nil), .wait)
            }
            XCTAssertEqual(gate.sample(now: 6, active: true, address: ip), .wait)
            XCTAssertEqual(gate.sample(now: 7, active: false, address: ip), .wait)
            XCTAssertEqual(gate.sample(now: 8, active: true, address: ip), .wait)
            XCTAssertEqual(gate.sample(now: 9, active: true, address: ip), .wait)
            XCTAssertEqual(gate.sample(now: 10, active: true, address: ip), .ready)
            XCTAssertEqual(gate.sample(now: 11, active: true, address: ip), .finished)
        }
    }

    func testExpiredAttemptCannotRestart() {
        let gate = WiFiStartup(now: 0, vehicle: false)
        XCTAssertEqual(gate.sample(now: 299, active: true, address: "10.0.0.2"), .wait)
        XCTAssertEqual(gate.sample(now: 300, active: true, address: "10.0.0.2"), .expired)
        XCTAssertEqual(gate.sample(now: 301, active: true, address: "10.0.0.2"), .finished)
    }

    func testCancelledWaitSuppressesFirstDelayedEndpointOnly() {
        var stop = WiFiPendingStop()
        stop.cancelWait(on: 1)
        XCTAssertFalse(stop.consume(on: 1, hasEndpoint: false))
        XCTAssertTrue(stop.consume(on: 1, hasEndpoint: true))
        XCTAssertFalse(stop.consume(on: 1, hasEndpoint: true))
        stop.cancelWait(on: 1)
        XCTAssertFalse(stop.consume(on: 2, hasEndpoint: true))
        XCTAssertFalse(stop.consume(on: 1, hasEndpoint: true))
        stop.cancelWait(on: 1)
        stop.reset()
        XCTAssertFalse(stop.consume(on: 1, hasEndpoint: true))
    }
}

final class BrowserHTTPTests: XCTestCase {
    func testOnlyDefaultBrowserHTTPFallsBackOnce() {
        XCTAssertEqual(BrowserHTTP.alternate(port: 80, https: 9889, secure: false, airPlay: false), 9888)
        XCTAssertEqual(BrowserHTTP.alternate(port: 80, https: 9888, secure: false, airPlay: false), 9887)
        XCTAssertNil(BrowserHTTP.alternate(port: 9888, https: nil, secure: false, airPlay: false))
        XCTAssertNil(BrowserHTTP.alternate(port: 8080, https: nil, secure: false, airPlay: false))
        XCTAssertNil(BrowserHTTP.alternate(port: 80, https: nil, secure: false, airPlay: true))
        XCTAssertNil(BrowserHTTP.alternate(port: 80, https: nil, secure: true, airPlay: false))
        XCTAssertEqual(BrowserHTTP.address(host: "c.local", port: 80), "http://c.local/")
        XCTAssertEqual(BrowserHTTP.address(host: "127.0.0.1", port: 9888), "http://127.0.0.1:9888/")
    }
}
