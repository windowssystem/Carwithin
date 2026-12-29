import Foundation
import XCTest
@testable import TDSCarKitCore

final class CarLinkBootstrapTests: XCTestCase {
    // 自拟参数只用于单元测试，不属于任何实际车辆或手机。
    private let reply = Data(#"{"name":"测试车机","ssid":"test-car","psk":"test-passphrase","mac":"02:11:22:33:44:55","freq":5180,"port":0,"type":1002}"#.utf8)

    func testEveryByteBoundaryIncludingUTF8Splits() throws {
        for split in 1..<reply.count {
            var collector = CarLinkBootstrapCollector()
            XCTAssertNil(try collector.feed(Data(reply.prefix(split))))
            let result = try XCTUnwrap(collector.feed(Data(reply.dropFirst(split))))
            XCTAssertEqual(result.ssid, "test-car")
            XCTAssertEqual(result.kind, 1002)
            XCTAssertEqual(result.frequencyMHz, 5180)
            XCTAssertEqual(result.port, 0)
            XCTAssertFalse(String(reflecting: result).contains("test-passphrase"))
        }
    }

    func testDuplicateAndEscapedDuplicateKeysAreRejected() {
        for suffix in [#", "ssid":"other"}"#, #", "\u0073sid":"other"}"#] {
            var collector = CarLinkBootstrapCollector()
            let duplicate = Data(reply.dropLast()) + Data(suffix.utf8)
            XCTAssertThrowsError(try collector.feed(duplicate))
        }
    }

    func testFrameLimitsAndTerminalState() throws {
        var collector = CarLinkBootstrapCollector()
        XCTAssertThrowsError(try collector.feed(Data(repeating: 32, count: 4097)))
        XCTAssertThrowsError(try collector.feed(reply))
        collector = CarLinkBootstrapCollector()
        for _ in 0..<128 { XCTAssertNil(try collector.feed(Data())) }
        XCTAssertThrowsError(try collector.feed(Data()))
        collector = CarLinkBootstrapCollector()
        XCTAssertThrowsError(try collector.feed(reply + reply))
        collector = CarLinkBootstrapCollector()
        XCTAssertNotNil(try collector.feed(reply))
        XCTAssertThrowsError(try collector.feed(Data()))
    }

    func testInvalidParametersAreRejectedWithoutLeakingReply() {
        let text = String(decoding: reply, as: UTF8.self)
        for replacement in [
            ("5180", "-1"), ("1002", "1003"),
            ("test-passphrase", "short"), ("02:11:22:33:44:55", "invalid")
        ] {
            var collector = CarLinkBootstrapCollector()
            let data = Data(text.replacingOccurrences(of: replacement.0, with: replacement.1).utf8)
            XCTAssertThrowsError(try collector.feed(data)) { error in
                XCTAssertFalse(String(describing: error).contains("test-passphrase"))
            }
        }
    }

    func testRequestOrderEscapingAndSizeLimits() throws {
        let phone = CarLinkPhoneIdentity(identifier: "test", name: "quote\"name", model: "iPhone", address: "02:AA:BB:CC:DD:EE")
        let request = try phone.request()
        let parsed = try XCTUnwrap(JSONSerialization.jsonObject(with: request) as? [String: Any])
        XCTAssertEqual(parsed["name"] as? String, "quote\"name")
        XCTAssertEqual(parsed["mac"] as? String, "02:aa:bb:cc:dd:ee")
        XCTAssertEqual(parsed["type"] as? Int, 1002)
        XCTAssertTrue(String(decoding: request, as: UTF8.self).hasPrefix("{\"id\":"))
        XCTAssertThrowsError(try phone.request(kind: 0))
        let tooLong = CarLinkPhoneIdentity(identifier: String(repeating: "x", count: 129), name: "n", model: "m", address: phone.address)
        XCTAssertThrowsError(try tooLong.request())
    }

    func testDirectRequestAndReturnedModeRemainDistinct() throws {
        let phone = CarLinkPhoneIdentity(identifier: "test", name: "QiYuan Link", model: "iPhone", address: "02:AA:BB:CC:DD:EE")
        let request = try phone.request(kind: 1001)
        let parsed = try XCTUnwrap(JSONSerialization.jsonObject(with: request) as? [String: Any])
        XCTAssertEqual(parsed["type"] as? Int, 1001)
        var collector = CarLinkBootstrapCollector()
        let response = try XCTUnwrap(collector.feed(reply))
        XCTAssertEqual(response.kind, 1002)
        XCTAssertEqual(response.pairingPort, 57209)
    }

    // 非默认端口必须传给连接层；未知或 6 GHz 频率不能误算为 5 GHz 信道。
    func testNegotiatedPortAndUnsupportedFrequencies() throws {
        let source = String(decoding: reply, as: UTF8.self)
        for (frequency, channel) in [(2412, 1), (2484, 14), (5180, 36), (5181, 0), (5955, 0), (0, 0)] {
            var collector = CarLinkBootstrapCollector()
            let data = Data(source.replacingOccurrences(of: "5180", with: String(frequency))
                .replacingOccurrences(of: "\"port\":0", with: "\"port\":48000").utf8)
            let network = try XCTUnwrap(collector.feed(data))
            XCTAssertEqual(network.pairingPort, 48000)
            XCTAssertEqual(network.compatibleWiFiChannel.map(Int.init) ?? 0, channel)
        }
        var collector = CarLinkBootstrapCollector()
        XCTAssertEqual(try XCTUnwrap(collector.feed(reply)).pairingPort, 57209)
    }
}
