import Foundation
import XCTest
@testable import TDSCarKitCore

final class CarLinkStartupPreparationTests: XCTestCase {
    func testPINCanBePreparedBeforeBLEAndConsumedOnlyOnceAfterManualWiFi() {
        let vehicle = UUID()
        let input = CarLinkPendingPIN("123456", vehicleID: vehicle, now: 100)!
        XCTAssertEqual(input.take(for: vehicle, now: 118), "123456")
        XCTAssertNil(input.take(for: vehicle, now: 119))
        XCTAssertFalse(String(reflecting: input).contains("123456"))
    }

    func testCancelledExpiredOrDifferentVehicleNeverReceivesOldPIN() {
        let vehicle = UUID()
        let cancelled = CarLinkPendingPIN("123456", vehicleID: vehicle, now: 100)!
        cancelled.clear()
        XCTAssertNil(cancelled.take(for: vehicle, now: 101))
        let expired = CarLinkPendingPIN("123456", vehicleID: vehicle, now: 100)!
        XCTAssertNil(expired.take(for: vehicle, now: 190))
        let different = CarLinkPendingPIN("123456", vehicleID: vehicle, now: 100)!
        XCTAssertNil(different.take(for: UUID(), now: 101))
        XCTAssertNil(different.take(for: vehicle, now: 102))
        XCTAssertNil(CarLinkPendingPIN("１２３４５６", vehicleID: vehicle, now: 100))
        XCTAssertNil(CarLinkPendingPIN("12345", vehicleID: vehicle, now: 100))
    }

    func testLocalCarPlayWaitsForRealAuthenticationAndStartsOnceInEitherOrder() {
        var listenerFirst = CarLinkSourceStartupGate(requiresAuthentication: true)
        XCTAssertNil(listenerFirst.listenerReady(7000))
        // 代表人工 Wi-Fi／连接码处理尚未结束，重复监听回调不能启动本机 CarPlay。
        XCTAssertNil(listenerFirst.listenerReady(7000))
        XCTAssertEqual(listenerFirst.authenticationSucceeded(), 7000)
        XCTAssertNil(listenerFirst.authenticationSucceeded())
        XCTAssertNil(listenerFirst.listenerReady(7000))
        var authFirst = CarLinkSourceStartupGate(requiresAuthentication: true)
        XCTAssertNil(authFirst.authenticationSucceeded())
        XCTAssertEqual(authFirst.listenerReady(7001), 7001)
        XCTAssertNil(authFirst.listenerReady(7001))
        // 新会话不能继承上一轮的认证状态。
        var nextAttempt = CarLinkSourceStartupGate(requiresAuthentication: true)
        XCTAssertNil(nextAttempt.listenerReady(7002))
    }

    func testOtherOutputsStillStartWhenListenerIsReady() {
        var gate = CarLinkSourceStartupGate(requiresAuthentication: false)
        XCTAssertNil(gate.listenerReady(0))
        XCTAssertEqual(gate.listenerReady(7000), 7000)
    }
}
