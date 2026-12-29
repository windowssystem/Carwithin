import Foundation
import XCTest
@testable import TDSCarKitCore

final class CarLinkBootstrapGateTests: XCTestCase {
    private func reply() throws -> CarLinkNetworkBootstrap {
        // 自拟参数，不属于任何实车；复用真实解码器，避免半包或非法参数进入门控测试。
        let bytes = Data(#"{"name":"test","ssid":"test-car","psk":"test-passphrase","mac":"02:11:22:33:44:55","freq":5180,"port":0,"type":1002}"#.utf8)
        return try JSONDecoder().decode(CarLinkNetworkBootstrap.self, from: bytes)
    }

    func testRequestFirstDeliversWithoutSubscriptionCallback() throws {
        var gate = CarLinkBootstrapGate(allowsReplyEvidence: true)
        XCTAssertNil(gate.confirmWrite())
        XCTAssertNotNil(gate.receive(try reply()))
        XCTAssertFalse(gate.subscriptionAcknowledged)
        XCTAssertNil(gate.confirmSubscription())
        XCTAssertNil(gate.receive(try reply()))
    }

    func testReplyBeforeWriteAcknowledgementIsRetained() throws {
        var gate = CarLinkBootstrapGate(allowsReplyEvidence: true)
        XCTAssertNil(gate.receive(try reply()))
        XCTAssertNotNil(gate.confirmWrite())
        XCTAssertNil(gate.confirmWrite())
    }

    func testStandardOrderStillRequiresSubscription() throws {
        var gate = CarLinkBootstrapGate(allowsReplyEvidence: false)
        XCTAssertNil(gate.confirmWrite())
        XCTAssertNil(gate.receive(try reply()))
        XCTAssertNotNil(gate.confirmSubscription())
    }

    func testCancellationRejectsLateCallbacks() throws {
        var gate = CarLinkBootstrapGate(allowsReplyEvidence: true)
        XCTAssertNil(gate.receive(try reply()))
        gate.cancel()
        XCTAssertNil(gate.confirmWrite())
        XCTAssertNil(gate.confirmSubscription())
        XCTAssertNil(gate.receive(try reply()))
    }

    func testWriteAndSubscriptionWithoutReplyNeverDeliver() {
        for compatibility in [false, true] {
            var gate = CarLinkBootstrapGate(allowsReplyEvidence: compatibility)
            XCTAssertNil(gate.confirmWrite())
            XCTAssertNil(gate.confirmSubscription())
            XCTAssertFalse(gate.hasCompleteReply)
        }
    }
}
