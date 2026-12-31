import XCTest
@testable import TDSCarKitCore

final class ProjectionHealthTests: XCTestCase {
    func testFullscreenOnceAcrossReconnectAndForeground() {
        var request = ProjectionFullscreenRequest()
        func take() -> Bool { request.takeIfReady(foreground: true, unobstructed: true) }
        request.start(enabled: false, reconnecting: false)
        XCTAssertFalse(take())
        request.start(enabled: true, reconnecting: false)
        XCTAssertFalse(request.takeIfReady(foreground: false, unobstructed: true))
        request.start(enabled: true, reconnecting: true)
        XCTAssertTrue(take())
        request.start(enabled: true, reconnecting: true)
        XCTAssertFalse(take())
        request.start(enabled: true, reconnecting: false)
        request.cancel()
        XCTAssertFalse(take())
        request.start(enabled: true, reconnecting: false)
        XCTAssertFalse(request.takeIfReady(foreground: true, unobstructed: false))
        XCTAssertFalse(take())
    }

    func testCallAndInterruptionMustBothEnd() {
        for endCallFirst in [false, true] {
            var gate = ProjectionAudioGate()
            XCTAssertFalse(gate.accept(.call(true)))
            XCTAssertFalse(gate.accept(.interruption(true)))
            XCTAssertFalse(gate.accept(endCallFirst ? .call(false) : .interruption(false)))
            XCTAssertTrue(gate.busy)
            XCTAssertTrue(gate.accept(endCallFirst ? .interruption(false) : .call(false)))
            XCTAssertFalse(gate.busy)
            XCTAssertFalse(gate.accept(.interruption(false)))
        }
    }

    func testSpeechInterruptionWithoutCall() {
        var gate = ProjectionAudioGate()
        XCTAssertFalse(gate.accept(.interruption(true)))
        XCTAssertFalse(gate.accept(.interruption(true)))
        XCTAssertTrue(gate.busy)
        XCTAssertTrue(gate.accept(.interruption(false)))
        XCTAssertFalse(gate.busy)
    }

    func testVersionBoundary() {
        func policy(_ major: Int, _ minor: Int, _ patch: Int = 0) -> LocalProjectionCompatibility {
            LocalProjectionCompatibility.policy(.init(majorVersion: major, minorVersion: minor, patchVersion: patch))
        }
        XCTAssertEqual(policy(26, 4), .warnBeforeUpgrade)
        XCTAssertEqual(policy(27, 3, 9), .warnBeforeUpgrade)
        XCTAssertEqual(policy(27, 4), .unsupported)
        XCTAssertEqual(policy(27, 4, 1), .unsupported)
        XCTAssertEqual(policy(27, 5), .unverified)
        XCTAssertEqual(policy(28, 0), .unverified)
    }

    func testSilenceRequiresPriorVideoAndUnansweredProbe() {
        var monitor = InstrumentLinkMonitor(address: "a")
        XCTAssertEqual(monitor.check(address: "a", now: 50, lastPicture: nil, checkSilence: true), .none)
        XCTAssertEqual(monitor.check(address: "a", now: 61, lastPicture: 50, checkSilence: true), .none)
        XCTAssertEqual(monitor.check(address: "a", now: 62, lastPicture: 50, checkSilence: true), .requestPicture)
        XCTAssertEqual(monitor.check(address: "a", now: 67, lastPicture: 50, checkSilence: true), .none)
        XCTAssertEqual(monitor.check(address: "a", now: 68, lastPicture: 50, checkSilence: true), .restart)
        XCTAssertEqual(monitor.check(address: "a", now: 70, lastPicture: 50, checkSilence: true), .none)
    }

    func testFreshPictureCancelsSilenceProbeAndNetworkReturnOverridesCooldown() {
        var monitor = InstrumentLinkMonitor(address: "a")
        XCTAssertEqual(monitor.check(address: "a", now: 13, lastPicture: 1, checkSilence: true), .requestPicture)
        XCTAssertEqual(monitor.check(address: "a", now: 19, lastPicture: 17, checkSilence: true), .none)
        XCTAssertEqual(monitor.check(address: nil, now: 25, lastPicture: 17), .none)
        XCTAssertEqual(monitor.check(address: "b", now: 40, lastPicture: 17), .requestPicture)
        XCTAssertEqual(monitor.check(address: "b", now: 43, lastPicture: 17), .restart)
    }

    func testBlankMapRejectsTextureAndRequiresFreshConsecutiveSamples() {
        let stride = 64 * 4 + 16
        var pixels = [UInt8](repeating: 128, count: stride * 64)
        func blank() -> Bool {
            pixels.withUnsafeBufferPointer {
                BlankMapMonitor.looksBlank(width: 64, height: 64, stride: stride, bgra: $0.baseAddress!)
            }
        }
        XCTAssertTrue(blank())
        pixels[32 * stride + 32 * 4] = 210
        XCTAssertFalse(blank())
        var monitor = BlankMapMonitor()
        for t in [0.0, 0.1, 1, 6, 7] { XCTAssertEqual(monitor.sample(at: t) { true }, .none) }
        XCTAssertEqual(monitor.sample(at: 8) { true }, .refresh)
        XCTAssertEqual(monitor.sample(at: 9) { false }, .none)
        for t in 10...16 {
            XCTAssertEqual(monitor.sample(at: Double(t)) { true }, t == 12 ? .refresh : t == 16 ? .recover : .none)
        }
        XCTAssertEqual(monitor.sample(at: 17) { true }, .none)
    }

    func testInterruptedAndCompletedRuns() throws {
        let name = "ProjectionHealthTests." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let first = ProjectionJournal(defaults: defaults)
        first.begin(output: 38, build: "31", system: "27.2")
        first.sample(background: false, memory: 162, warning: true)
        first.mark(.encoded)
        first.sample(background: true, memory: 110)
        let second = ProjectionJournal(defaults: defaults)
        let previous = try XCTUnwrap(second.previous)
        XCTAssertEqual(previous.output, 38)
        XCTAssertEqual(previous.last, "encoded")
        XCTAssertEqual(previous.lastMiB, 110)
        XCTAssertEqual(previous.peakMiB, 162)
        XCTAssertEqual(previous.warnings, 1)
        XCTAssertTrue(previous.background)
        second.begin(output: 6, build: "31", system: "27.2")
        second.mark(.sent)
        XCTAssertTrue(try XCTUnwrap(second.end()).contains("last=sent"))
        let third = ProjectionJournal(defaults: defaults)
        XCTAssertEqual(third.previous?.output, 38)
        third.clearPrevious()
        XCTAssertNil(ProjectionJournal(defaults: defaults).previous)
    }

    func testInstrumentPowerRequiresChargingAndUsesOriginalDisconnect() {
        var power = InstrumentPowerPolicy()
        XCTAssertNil(power.remaining(powered: false, delay: 5, now: 0))
        XCTAssertNil(power.remaining(powered: true, delay: 5, now: 1))
        XCTAssertEqual(power.remaining(powered: false, delay: 5, now: 2), 5)
        XCTAssertEqual(power.remaining(powered: false, delay: 5, now: 6), 1)
        XCTAssertEqual(power.remaining(powered: false, delay: 10, now: 6), 6)
        XCTAssertNil(power.remaining(powered: true, delay: 10, now: 7))
        XCTAssertEqual(power.remaining(powered: false, delay: 0, now: 20), 5)
        XCTAssertEqual(power.remaining(powered: false, delay: 5, now: 26), 0)
        XCTAssertNil(power.remaining(powered: nil, delay: 5, now: 27))
        XCTAssertEqual(power.remaining(powered: false, delay: 60, now: 31), 60)
    }

    func testAutoLockRequiresOptInVideoAndBackgroundPlayback() {
        for enabled in [true, false] {
            for ready in [true, false] {
                for first in [nil, 1.0, 2.0] as [Double?] {
                    XCTAssertEqual(InstrumentPowerPolicy.permitsLock(enabled: enabled, backgroundReady: ready,
                        firstVideo: first, now: 31), enabled && ready && first == 1)
                }
            }
        }
    }

    func testProjectionReportCountsOverlappingAudioOnceAndSurvivesStop() throws {
        let name = "ProjectionReport." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let journal = ProjectionJournal(defaults: defaults)
        func report() -> String { ProjectionJournal.exportSummary(defaults: defaults) }
        XCTAssertTrue(report().isEmpty)
        journal.begin(output: 25, build: "32", system: "test", mode: "hybrid", video: "960×416")
        var gate = ProjectionAudioGate()
        func apply(_ event: ProjectionAudioGate.Event, _ time: Double) {
            let prior = gate
            _ = gate.accept(event)
            journal.audioChanged(from: prior, to: gate, now: time)
        }
        apply(.interruption(true), 1)
        apply(.interruption(true), 2)
        apply(.call(true), 3)
        apply(.interruption(false), 4)
        apply(.call(false), 6)
        journal.routeChanged()
        journal.mark(.disconnected)
        journal.mark(.sent)
        XCTAssertTrue(report().contains("进行中"))
        _ = journal.end()
        for item in ["已结束", "hybrid", "960×416", "中断开始 1 次", "通话开始 1 次", "5000 ms",
                     "输出类型变化 1 次", "最后阶段 sent", "最近异常 disconnected"] {
            XCTAssertTrue(report().contains(item), item)
        }
        journal.begin(output: 1, build: "32", system: "test")
        XCTAssertFalse(report().contains("hybrid"))
        let recovered = ProjectionJournal(defaults: defaults)
        XCTAssertTrue(report().contains("未记录正常结束"))
        recovered.clearPrevious()
        XCTAssertTrue(report().isEmpty)
    }
}
