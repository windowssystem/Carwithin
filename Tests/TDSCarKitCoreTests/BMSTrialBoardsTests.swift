import XCTest
@testable import TDSCarKitCore

final class BMSTrialBoardsTests: XCTestCase {
    typealias Session = BMSReadOnlyProtocol
    private let d2 = Data([0xd2, 3, 0, 0, 0, 62, 0xd7, 0xb9])
    private let x81 = Data([0x81, 3, 0, 0, 0, 64, 0x5b, 0xfa])
    private let classic = Data([0xa5, 0x80, 0x90, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0xbd])
    private let live = Data([0x55, 4, 0x83, 0xaa])
    private let capacity = Data([0x55, 4, 0x84, 0xaa])

    private func put(_ value: Int, at offset: Int, in frame: inout [UInt8]) {
        frame[offset] = UInt8(truncatingIfNeeded: value >> 8)
        frame[offset + 1] = UInt8(truncatingIfNeeded: value)
    }

    private func registerFrame(extended: Bool, count: Int = 16) -> Data {
        var frame = [UInt8](repeating: 0, count: extended ? 131 : 127)
        frame[0] = extended ? 0x51 : 0xd2
        frame[1] = 3
        frame[2] = UInt8(frame.count - 3)
        for i in 0..<16 where i != 1 { put(3400 + i, at: 3 + 2 * i, in: &frame) }
        let start = extended ? 115 : 83
        put(545, at: start, in: &frame)
        put(29980, at: start + 2, in: &frame)
        put(640, at: start + 4, in: &frame)
        put(count, at: extended ? 123 : 101, in: &frame)
        put(1, at: extended ? 125 : 103, in: &frame)
        put(63, at: extended ? 99 : 67, in: &frame)
        if !extended { put(128, at: 99, in: &frame) }
        return Data(Session.withCRC(frame))
    }

    func testExplicitFamiliesAndExactReadOnlyAllowLists() {
        XCTAssertEqual(BMSFamily.identify(name: "TP_123", services: ["FF00"]), .tianpower)
        XCTAssertEqual(BMSFamily.identify(name: "DALY123"), .daly)
        XCTAssertEqual(BMSFamily.identify(name: "BLE", services: ["FF00"]), .jbd)
        XCTAssertNotEqual(BMSFamily.identify(name: "DL-BMS", services: ["FFF0"]), .daly)
        XCTAssertEqual(BMSFamily.allCases.filter { $0.requiresTrial }, [.daly, .tianpower])
        for request in [d2, x81, classic, live, capacity] {
            let family: BMSFamily = request.first == 0x55 ? .tianpower : .daly
            XCTAssertTrue(Session.permits(request, family: family))
            XCTAssertFalse(Session.permits(request, family: family == .daly ? .tianpower : .daly))
            XCTAssertFalse(Session.permits(request + Data([0]), family: family))
            for index in request.indices {
                var changed = request
                changed[index] ^= 1
                XCTAssertFalse(Session.permits(changed, family: family))
            }
        }
    }

    func testDalyFragmentationNoiseBadCRCAndLock() throws {
        let session = Session(family: .daly)
        let valid = registerFrame(extended: false)
        var corrupt = valid
        corrupt[83] ^= 1
        XCTAssertTrue(session.append(valid, now: 0).isEmpty)
        XCTAssertEqual(session.nextRequest(now: 0), d2)
        XCTAssertTrue(session.append(Data([9, 0xd2]) + corrupt + registerFrame(extended: false, count: 33), now: 0.1).isEmpty)
        XCTAssertNil(session.dalyVariant)
        XCTAssertTrue(session.append(valid.prefix(80), now: 0.2).isEmpty)
        let output = session.append(valid.dropFirst(80) + valid, now: 0.3)
        XCTAssertEqual(output.count, 1)
        let sample = try XCTUnwrap(output.first)
        XCTAssertEqual(sample.voltage, 54.5)
        XCTAssertEqual(sample.current, -2)
        XCTAssertEqual(sample.power, -109)
        XCTAssertEqual(sample.stateOfCharge, 64)
        XCTAssertEqual(sample.remainingAh, 12.8)
        XCTAssertEqual(sample.cells.count, 16)
        XCTAssertNil(sample.cells[1])
        XCTAssertEqual(sample.temperatures, [23])
        XCTAssertEqual(session.nextRequest(now: 1), d2)
        XCTAssertEqual(session.nextRequest(now: 5), d2)
    }

    func testDalyFallbackAndClassicIntegrity() throws {
        let session = Session(family: .daly)
        XCTAssertEqual(session.nextRequest(now: 0), d2)
        XCTAssertEqual(session.nextRequest(now: 3), x81)
        XCTAssertTrue(session.append(registerFrame(extended: false), now: 3.1).isEmpty)
        let reply = registerFrame(extended: true)
        let sample = try XCTUnwrap(session.append(reply, now: 3.2).first)
        XCTAssertEqual(sample.voltage, 54.5)
        XCTAssertFalse(sample.available.contains("remaining"))
        XCTAssertEqual(session.nextRequest(now: 4), x81)
        XCTAssertEqual(session.nextRequest(now: 7), x81)

        let fallback = Session(family: .daly)
        for time in [0.0, 3.0] { _ = fallback.nextRequest(now: time) }
        XCTAssertEqual(fallback.nextRequest(now: 6), classic)
        let body: [UInt8] = [0xa5, 1, 0x90, 8, 2, 0x21, 0, 0, 0x75, 0x30, 2, 0x80]
        XCTAssertTrue(fallback.append(Data(body + [0]), now: 6.1).isEmpty)
        let basic = try XCTUnwrap(fallback.append(Data(body + [body.reduce(0, &+)]), now: 6.2).first)
        XCTAssertEqual(basic.stateOfCharge, 64)
        XCTAssertEqual(basic.current, 0)
        var fields = BMSFieldCapabilities(family: .daly)
        fields.observe(basic)
        XCTAssertEqual(fields.availability(of: .temperature, reading: basic), .notProvided)
        XCTAssertEqual(fallback.nextRequest(now: 7), classic)
    }

    func testTianPowerLiveAndCapacityDoNotRefreshEachOther() throws {
        let session = Session(family: .tianpower)
        let status = Data([0x55,20,0x83,0,70,0x14,0x50,0,0,0,200,0,240,0xff,0x38,0,0,0,99,0xaa])
        let info = Data([0x55,20,0x84,16,2,0x07,0xd0,0x05,0x78,0,5,0,0,0,0,0,0,0,0,0xaa])
        XCTAssertEqual(session.nextRequest(now: 0), live)
        var invalid = status
        invalid[4] = 101
        XCTAssertTrue(session.append(info + invalid + status.dropLast() + Data([0]), now: 0.05).isEmpty)
        XCTAssertTrue(session.append(status.prefix(10), now: 0.1).isEmpty)
        let first = try XCTUnwrap(session.append(status.dropFirst(10), now: 0.2).first)
        XCTAssertEqual(first.current, -2)
        XCTAssertEqual(first.voltage, 52)
        XCTAssertEqual(first.mosTemperature, 24)
        XCTAssertFalse(first.available.contains("capacity"))
        XCTAssertEqual(session.nextRequest(now: 0.6), capacity)
        XCTAssertTrue(session.append(status + info, now: 0.7).isEmpty)
        XCTAssertEqual(session.nextRequest(now: 1.1), live)
        let second = try XCTUnwrap(session.append(status, now: 1.2).first)
        XCTAssertEqual(second.capacityAh, 20)
        XCTAssertEqual(second.remainingAh, 14)
        XCTAssertEqual(session.nextRequest(now: 9), live)
        let stale = try XCTUnwrap(session.append(status, now: 9.1).first)
        XCTAssertFalse(stale.available.contains("remaining"))
        XCTAssertNil(stale.extraDetails["循环次数"])
        XCTAssertEqual(session.nextRequest(now: 10), live)
        _ = session.append(status, now: 10.1)
        XCTAssertEqual(session.nextRequest(now: 11), capacity)
        XCTAssertEqual(session.nextRequest(now: 14), live)
    }
}
