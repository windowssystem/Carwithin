import XCTest
@testable import TDSCarKitCore

final class InstrumentTouchTests: XCTestCase {
    /// 18 字节触控帧：action@0 x@2 y@4 pointerId@6 ts@8 + 6 unknown。
    private func frame(action: UInt16, x: UInt16, y: UInt16, pointer: UInt16 = 0, tail: Bool = true) -> Data {
        var d = Data()
        func u16(_ v: UInt16) { d.append(UInt8(truncatingIfNeeded: v)); d.append(UInt8(truncatingIfNeeded: v >> 8)) }
        u16(action); u16(x); u16(y); u16(pointer)
        if tail { d.append(contentsOf: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0]) }
        return d
    }

    func testDecodeActionsAndWireFormat() {
        let down = InstrumentTouchDecoder.decodeAction(frame(action: 2, x: 400, y: 200, pointer: 1))!
        XCTAssertEqual(down.action, .down); XCTAssertEqual(down.x, 400)
        XCTAssertEqual(down.y, 200); XCTAssertEqual(down.pointerId, 1)
        XCTAssertEqual(InstrumentTouchDecoder.decodeAction(frame(action: 3, x: 1, y: 2))!.action, .move)
        XCTAssertEqual(InstrumentTouchDecoder.decodeAction(frame(action: 1, x: 1, y: 2))!.action, .up)
        XCTAssertEqual(InstrumentTouchDecoder.decodeAction(frame(action: 99, x: 1, y: 2))!.action, .unknown(99))
        XCTAssertNil(InstrumentTouchDecoder.decodeAction(Data([2, 0, 1, 0, 2]))) // 短于 8 字节
    }

    func testNormalizesCoordinatesAndClamps() {
        var decoder = InstrumentTouchDecoder(canvasWidth: 800, canvasHeight: 400)
        let down = decoder.consume(frame(action: 2, x: 400, y: 200, pointer: 3))
        XCTAssertEqual(down.count, 1)
        XCTAssertEqual(down[0].x, 0.5); XCTAssertEqual(down[0].y, 0.5)
        XCTAssertTrue(down[0].down); XCTAssertEqual(down[0].id, 3)
        // 越界坐标被夹到 0…1
        let over = decoder.consume(frame(action: 3, x: 5000, y: 0, pointer: 3))
        XCTAssertEqual(over[0].x, 1); XCTAssertEqual(over[0].y, 0)
    }

    func testUpUsesLastKnownPositionAndReleasesSlot() {
        var decoder = InstrumentTouchDecoder(canvasWidth: 800, canvasHeight: 400)
        _ = decoder.consume(frame(action: 2, x: 600, y: 100, pointer: 7))
        let up = decoder.consume(frame(action: 1, x: 0, y: 0, pointer: 7)) // 抬起点报 0,0
        XCTAssertEqual(up.count, 1)
        XCTAssertFalse(up[0].down)
        XCTAssertEqual(up[0].x, 0.75) // 用最后位置，不把手指拖到左上角
        XCTAssertEqual(up[0].y, 0.25)
        XCTAssertTrue(decoder.heldPoints.isEmpty)
    }

    func testMultiTouchKeepsSeparateSlots() {
        var decoder = InstrumentTouchDecoder(canvasWidth: 1000, canvasHeight: 500)
        _ = decoder.consume(frame(action: 2, x: 100, y: 100, pointer: 11))
        _ = decoder.consume(frame(action: 2, x: 900, y: 400, pointer: 12))
        let held = decoder.heldPoints
        XCTAssertEqual(held.count, 2)
        XCTAssertEqual(held[0].id, 11); XCTAssertEqual(held[1].id, 12)
        decoder.reset()
        XCTAssertTrue(decoder.heldPoints.isEmpty)
    }

    func testLimitsContactsAndDropsStaleEvents() {
        var decoder = InstrumentTouchDecoder(canvasWidth: 1024, canvasHeight: 600)
        for id in 1...10 { decoder.consume(frame(action: 2, x: 512, y: 300, pointer: UInt16(id))) }
        XCTAssertEqual(decoder.heldPoints.map(\.id), [1, 2])
        decoder.reset()
        XCTAssertTrue(decoder.consume(frame(action: 3, x: 1, y: 1, pointer: 2)).isEmpty)
        XCTAssertTrue(decoder.consume(frame(action: 1, x: 0, y: 0, pointer: 1)).isEmpty)
        XCTAssertTrue(decoder.heldPoints.isEmpty)
    }

    func testUnknownActionIgnored() {
        var decoder = InstrumentTouchDecoder(canvasWidth: 800, canvasHeight: 400)
        XCTAssertTrue(decoder.consume(frame(action: 77, x: 1, y: 1)).isEmpty)
        XCTAssertTrue(decoder.heldPoints.isEmpty)
    }
}
