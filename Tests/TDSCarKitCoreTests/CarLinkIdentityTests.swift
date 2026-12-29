import Foundation
import XCTest
@testable import TDSCarKitCore

final class CarLinkIdentityTests: XCTestCase {
    func testCompleteIdentityPreservesFieldBoundaries() throws {
        let result = try XCTUnwrap(CarLinkIdentity(advertisement: Data(0..<15)))
        XCTAssertEqual(result.major, 0)
        XCTAssertEqual(result.minor, 1)
        XCTAssertEqual(result.sequence, 2)
        XCTAssertEqual(result.vehicleID, Data(3..<9))
        XCTAssertEqual(result.modelID, Data(9..<13))
    }

    func testTruncatedAndOversizedFramesAreRejected() {
        // 所有短帧都必须失败，不能因读取固定字段而越界。
        for size in 0..<15 {
            XCTAssertNil(CarLinkIdentity(advertisement: Data(repeating: 0, count: size)))
        }
        XCTAssertNil(CarLinkIdentity(advertisement: Data(repeating: 0, count: 17)))
        XCTAssertNil(CarLinkIdentity(advertisement: Data(repeating: 0, count: 512)))
    }

    func testOnlyKnownExtendedLayoutIsAccepted() {
        var bytes = Data(repeating: 0, count: 16)
        XCTAssertNil(CarLinkIdentity(advertisement: bytes))
        bytes[0] = 1
        bytes[1] = 9
        XCTAssertNotNil(CarLinkIdentity(advertisement: bytes))
        bytes[1] = 10
        XCTAssertNil(CarLinkIdentity(advertisement: bytes))
    }

    func testDataSliceDoesNotRequireZeroBasedIndices() throws {
        // CoreBluetooth 的数据可经过切片；解析不依赖 Data.startIndex == 0。
        let backing = Data(0..<20)
        let result = try XCTUnwrap(CarLinkIdentity(advertisement: backing[5..<20]))
        XCTAssertEqual(result.major, 5)
        XCTAssertEqual(result.vehicleID, Data(8..<14))
    }
}
