import Foundation
import XCTest
@testable import TDSCarKitCore

final class CarLinkPairingStoreTests: XCTestCase {
    func testStableVehicleDirectoryMigratesUniqueHistoryAndKeepsVehiclesSeparate() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let identity = Data("synthetic-identity".utf8), peer = Data(repeating: 7, count: 64)
        try identity.write(to: root.appendingPathComponent("identity.bin"))
        try peer.write(to: root.appendingPathComponent("peer-192.168.1.1.bin"))
        try peer.write(to: root.appendingPathComponent("peer-192.168.8.1.bin"))
        let id = UUID()
        let first = try CarLinkPairingStore.directory(root: root, vehicleID: id)
        XCTAssertEqual(first, try CarLinkPairingStore.directory(root: root, vehicleID: id))
        XCTAssertEqual(try Data(contentsOf: first.appendingPathComponent("identity.bin")), identity)
        XCTAssertEqual(try Data(contentsOf: first.appendingPathComponent("peer.bin")), peer)
        XCTAssertTrue(CarLinkPairingStore.hasStoredPeer(root: root, vehicleID: id))
        XCTAssertNotEqual(first, try CarLinkPairingStore.directory(root: root, vehicleID: UUID()))
    }
    func testAmbiguousHistoryIsNotSelectedAndLegacyRemainsAvailable() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        for value in 1...2 { try Data(repeating: UInt8(value), count: 64).write(to: root.appendingPathComponent("peer-192.168.\(value).1.bin")) }
        let result = try CarLinkPairingStore.directory(root: root, vehicleID: UUID())
        XCTAssertFalse(FileManager.default.fileExists(atPath: result.appendingPathComponent("peer.bin").path))
        XCTAssertFalse(CarLinkPairingStore.hasStoredPeer(root: root, vehicleID: UUID()))
        XCTAssertEqual(root, try CarLinkPairingStore.directory(root: root, vehicleID: nil))
    }
}
