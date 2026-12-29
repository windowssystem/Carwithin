import Foundation
import XCTest
@testable import TDSCarKitCore

final class CarLinkNetworkLeaseTests: XCTestCase {
    func testLongerHandoffGraceStillRejectsChangedAddressAndDoesNotReviveInvalidSession() {
        var lease = CarLinkNetworkLease(expectedAddress: "192.168.1.2", missingGraceSeconds: 12)
        XCTAssertEqual(lease.observe(currentAddress: nil, now: 0), .temporarilyMissing)
        XCTAssertEqual(lease.observe(currentAddress: nil, now: 8), .temporarilyMissing)
        XCTAssertEqual(lease.observe(currentAddress: "192.168.1.2", now: 9), .valid)
        XCTAssertEqual(lease.observe(currentAddress: "192.168.2.2", now: 10), .invalidated)
        XCTAssertEqual(lease.observe(currentAddress: "192.168.1.2", now: 11), .invalidated)
    }
    func testAddressChangeInvalidatesOldSessionImmediately() {
        var lease = CarLinkNetworkLease(expectedAddress: "192.168.1.2")
        XCTAssertEqual(lease.observe(currentAddress: "192.168.1.2", now: 10), .valid)
        XCTAssertEqual(lease.observe(currentAddress: "192.168.2.2", now: 11), .invalidated)
        XCTAssertEqual(lease.observe(currentAddress: "192.168.1.2", now: 12), .invalidated)
    }

    func testBriefLossCanRecoverAndResetsGrace() {
        var lease = CarLinkNetworkLease(expectedAddress: "192.168.1.2")
        XCTAssertEqual(lease.observe(currentAddress: nil, now: 10), .temporarilyMissing)
        XCTAssertEqual(lease.observe(currentAddress: "192.168.1.2", now: 12.9), .valid)
        XCTAssertEqual(lease.observe(currentAddress: nil, now: 14), .temporarilyMissing)
        XCTAssertEqual(lease.observe(currentAddress: nil, now: 16.9), .temporarilyMissing)
    }

    func testSustainedLossInvalidatesAtDeadline() {
        var lease = CarLinkNetworkLease(expectedAddress: "192.168.1.2")
        XCTAssertEqual(lease.observe(currentAddress: nil, now: 10), .temporarilyMissing)
        XCTAssertEqual(lease.observe(currentAddress: nil, now: 13), .invalidated)
        XCTAssertEqual(lease.observe(currentAddress: "192.168.1.2", now: 14), .invalidated)
    }

    func testProvisionedCapabilityPresentAndAbsent() throws {
        for allowed in [false, true] {
            let entries: [String: Any] = allowed ? ["com.apple.developer.networking.HotspotConfiguration": true] : [:]
            let xml = try PropertyListSerialization.data(fromPropertyList: ["Entitlements": entries], format: .xml, options: 0)
            // 模拟 CMS 前后封装，不包含任何真实描述文件或证书。
            let profile = Data([0x30, 0x82]) + xml + Data([0, 1])
            XCTAssertEqual(CarLinkWiFiProvisioning.allowsHotspotConfiguration(profile: profile), allowed)
        }
    }

    func testUnknownProfileDoesNotClaimCapability() {
        XCTAssertNil(CarLinkWiFiProvisioning.allowsHotspotConfiguration(profile: Data()))
        XCTAssertNil(CarLinkWiFiProvisioning.allowsHotspotConfiguration(profile: Data(repeating: 0, count: 2 * 1024 * 1024 + 1)))
    }
}
