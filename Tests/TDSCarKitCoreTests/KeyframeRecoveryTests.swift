import XCTest
@testable import TDSCarKitCore

final class KeyframeRecoveryTests: XCTestCase {
    func testPostArrivalRecoveryWithin250msSchedulesDeferredRequestInsteadOfDeadlocking() {
        var schedule = KeyframeRequestSchedule()

        // t = 0 ms: iPhone locks, VideoToolbox invalidates session (-12903), output requests IDR #1.
        XCTAssertEqual(schedule.request(reason: "摩托车仪表解码恢复", nowNanoseconds: 0), .sendNow)
        let firstAttempt = schedule.beginAttempt(nowNanoseconds: 0)
        XCTAssertEqual(firstAttempt?.number, 1)

        // t = 77 ms: Loopback CarPlay delivers IDR #1; NativeReceiver marks keyframe arrived.
        let firstArrival = schedule.arrived(nowNanoseconds: 77_000_000)
        XCTAssertEqual(firstArrival, .init(elapsedMilliseconds: 77, attempts: 1))
        XCTAssertFalse(schedule.isWanted)

        // t = 78 ms: Output drops IDR #1 during 0.5 s codec cooldown and immediately requests IDR #2.
        // Previously this hit the 250 ms throttle with attempts == 0 and returned early with no timer,
        // leaving wantedSince stuck forever until unlock (209,769 ms in field diagnostics).
        let secondDecision = schedule.request(reason: "摩托车仪表解码恢复", nowNanoseconds: 78_000_000)
        guard case let .sendAfter(nanoseconds: delay, requestID: requestID) = secondDecision else {
            return XCTFail("Expected deferred send after remaining throttle window, got \(secondDecision)")
        }
        XCTAssertEqual(delay, 172_000_000)

        // Concurrent duplicate request during the same deferred window is coalesced.
        XCTAssertEqual(schedule.request(reason: "本机显示积压", nowNanoseconds: 120_000_000), .coalesced)

        // t = 250 ms: Deferred throttle timer fires and sends IDR #2.
        XCTAssertTrue(schedule.consumeScheduledThrottle(requestID: requestID))
        XCTAssertFalse(schedule.consumeScheduledThrottle(requestID: requestID))
        let secondAttempt = schedule.beginAttempt(nowNanoseconds: 250_000_000)
        XCTAssertEqual(secondAttempt?.number, 1)

        let secondArrival = schedule.arrived(nowNanoseconds: 325_000_000)
        XCTAssertEqual(secondArrival, .init(elapsedMilliseconds: 247, attempts: 1))
    }

    func testConcurrentViewersWithin250msShareInFlightAttemptAndNaturalKeyframeCancelsDeferredSend() {
        var schedule = KeyframeRequestSchedule()

        XCTAssertEqual(schedule.request(reason: "viewer-1", nowNanoseconds: 1_000_000_000), .sendNow)
        let attempt = schedule.beginAttempt(nowNanoseconds: 1_000_000_000)
        XCTAssertNotNil(attempt)
        // Second viewer requesting 40 ms later shares the in-flight attempt (attempts == 1).
        XCTAssertEqual(schedule.request(reason: "viewer-2", nowNanoseconds: 1_040_000_000), .coalesced)

        _ = schedule.arrived(nowNanoseconds: 1_070_000_000)

        // New recovery cycle within 250 ms schedules a deferred send...
        guard case let .sendAfter(_, requestID) = schedule.request(reason: "viewer-1", nowNanoseconds: 1_100_000_000) else {
            return XCTFail("Expected deferred send")
        }
        // ...but if a natural keyframe arrives at 1_180_000_000 before 1_250_000_000, the timer is cancelled.
        XCTAssertEqual(schedule.arrived(nowNanoseconds: 1_180_000_000), .init(elapsedMilliseconds: 80, attempts: 0))
        XCTAssertFalse(schedule.consumeScheduledThrottle(requestID: requestID))
    }

    func testCodecCooldownDefersKeyframeRequestUntilVideoToolboxCanRebuild() {
        var cooldown = CodecCooldownRecovery()

        // Normal runtime (no recent failure): requests immediately.
        XCTAssertTrue(cooldown.canRebuild(at: 10.0))
        XCTAssertEqual(cooldown.keyframeAction(at: 10.0), .requestNow)

        // t = 20.000 s: Lock-screen decode failure (-12903) starts 0.5 s cooldown.
        XCTAssertTrue(cooldown.recordFailure(at: 20.0))
        XCTAssertFalse(cooldown.canRebuild(at: 20.0))
        XCTAssertFalse(cooldown.canRebuild(at: 20.078))

        // Requesting recovery at t = 20.000 schedules a post-cooldown retry at ~20.520 s.
        guard case let .scheduleAfter(delay: initialDelay, token: token) = cooldown.keyframeAction(at: 20.0) else {
            return XCTFail("Expected post-cooldown schedule")
        }
        XCTAssertEqual(initialDelay, 0.52, accuracy: 0.0001)

        // Early IDR arriving at t = 20.078 is still within cooldown and coalesces onto the scheduled timer.
        XCTAssertEqual(cooldown.keyframeAction(at: 20.078), .coalesced)

        // If timer wakes slightly early at t = 20.495 (< 20.500), it re-arms for the remaining cooldown.
        guard case let .scheduleAfter(delay: remainingDelay, token: token2) =
                cooldown.fireScheduledKeyframe(token: token, at: 20.495, stillNeeded: true) else {
            return XCTFail("Expected reschedule when waking before 0.5 s cooldown completes")
        }
        XCTAssertEqual(remainingDelay, 0.025, accuracy: 0.0001)

        // At t = 20.520 (>= 20.500), cooldown has elapsed and the scheduled retry requests a fresh IDR now.
        XCTAssertTrue(cooldown.canRebuild(at: 20.52))
        XCTAssertEqual(cooldown.fireScheduledKeyframe(token: token2, at: 20.52, stillNeeded: true), .requestNow)
    }

    func testBackgroundTransitionWaitsForNewIDRAndCoalescesWithCodecFailure() throws {
        var recovery = CodecCooldownRecovery()
        guard case let .scheduleAfter(delay, token) = recovery.beginBackgroundTransition(at: 5) else {
            return XCTFail("No post-transition keyframe scheduled")
        }
        XCTAssertEqual(delay, 0.52, accuracy: 0.001)
        XCTAssertFalse(recovery.canRebuild(at: 5.4))
        XCTAssertEqual(recovery.keyframeAction(at: 5.1), .coalesced)
        XCTAssertTrue(recovery.recordFailure(at: 5.2))
        guard case let .scheduleAfter(_, replacement) = recovery.keyframeAction(at: 5.2) else {
            return XCTFail("A later codec failure should postpone recovery")
        }
        XCTAssertNil(recovery.fireScheduledKeyframe(token: token, at: 5.52, stillNeeded: true))
        XCTAssertEqual(recovery.fireScheduledKeyframe(token: replacement, at: 5.73, stillNeeded: true), .requestNow)
        XCTAssertNil(recovery.fireScheduledKeyframe(token: replacement, at: 5.8, stillNeeded: true))
        guard case let .scheduleAfter(_, next) = recovery.beginBackgroundTransition(at: 10) else {
            return XCTFail("Missing second transition")
        }
        XCTAssertTrue(recovery.canRebuild(at: 10.5))
        recovery.markRecovered()
        XCTAssertNil(recovery.fireScheduledKeyframe(token: next, at: 10.52, stillNeeded: true))
    }

    func testOpeningFrameKeepsSplitParameterSetsAndWaitsForIDR() {
        var opening = H264OpeningFrame()
        let sps = Data([0, 0, 0, 1, 0x67, 0x64, 0x00, 0x1f])
        let pps = Data([0, 0, 0, 1, 0x68, 0xee, 0x20])
        let idr = Data([0, 0, 0, 1, 0x65, 0x88])
        XCTAssertNil(opening.accept(idr))
        XCTAssertNil(opening.accept(sps))
        XCTAssertNil(opening.accept(pps))
        XCTAssertNil(opening.accept(Data([0, 0, 1, 0x41, 0x81])))
        XCTAssertEqual(opening.accept(idr), sps + pps + idr)
        XCTAssertEqual(opening.accept(sps + pps + idr), sps + pps + idr)
        opening = H264OpeningFrame()
        XCTAssertNil(opening.accept(sps + idr))
    }

    func testMissingFirstPictureUsesBoundedRefreshEvenBeforeFirstDecode() {
        var watchdog = PullStallWatchdog()
        func ask(_ t: Double, _ allowed: Bool = true) -> Bool {
            watchdog.evaluatePull(at: t, waitingForIDR: true, canRebuildCodec: allowed).requestKeyframe
        }
        XCTAssertFalse(ask(0))
        XCTAssertFalse(ask(1, false))
        XCTAssertTrue(ask(1))
        XCTAssertFalse(ask(2))
        XCTAssertTrue(ask(3))
        XCTAssertTrue(ask(8))
        XCTAssertTrue(ask(13))
        XCTAssertTrue(ask(18))
        XCTAssertFalse(ask(30))
        watchdog.recordDecodedFrame(at: 31)
        XCTAssertTrue(ask(32))
    }

    func testPullStallWatchdogRecoversWaitingForIDRAfterCooldownAndRebuildsStuckEncoder() {
        var watchdog = PullStallWatchdog()
        watchdog.recordDecodedFrame(at: 100.0)

        // While waitingForIDR is true and cooldown has passed, active dashboard pulls request an IDR after 1 s
        // instead of waiting 5 s (or forever when lastDecodedAt was nil).
        XCTAssertEqual(
            watchdog.evaluatePull(at: 100.6, waitingForIDR: true, canRebuildCodec: true),
            .init(rebuildEncoder: false, requestKeyframe: true)
        )
        // Throttled to 1 s while still waitingForIDR.
        XCTAssertEqual(
            watchdog.evaluatePull(at: 101.2, waitingForIDR: true, canRebuildCodec: true),
            .init(rebuildEncoder: false, requestKeyframe: false)
        )
        XCTAssertEqual(
            watchdog.evaluatePull(at: 101.6, waitingForIDR: true, canRebuildCodec: true),
            .init(rebuildEncoder: false, requestKeyframe: true)
        )

        // Encoder dropping frames for >= 2 s triggers encoder rebuild.
        watchdog.recordEncodeOutcome(succeeded: false, at: 102.0)
        XCTAssertEqual(
            watchdog.evaluatePull(at: 103.5, waitingForIDR: false, canRebuildCodec: true),
            .init(rebuildEncoder: false, requestKeyframe: false)
        )
        XCTAssertEqual(
            watchdog.evaluatePull(at: 104.0, waitingForIDR: false, canRebuildCodec: true),
            .init(rebuildEncoder: true, requestKeyframe: false)
        )
    }
}

final class InstrumentLinkMonitorTests: XCTestCase {
    func testSameAddressReturnWithDeadSourceRestartsOnlyOnce() {
        var link = InstrumentLinkMonitor(address: "A")
        XCTAssertEqual(link.check(address: nil, now: 2, lastPicture: 1), .none)
        XCTAssertEqual(link.check(address: nil, now: 34, lastPicture: 1), .none)
        XCTAssertEqual(link.check(address: "A", now: 35, lastPicture: 1), .requestPicture)
        XCTAssertEqual(link.check(address: "A", now: 37, lastPicture: 1, handshake: true), .none)
        XCTAssertEqual(link.check(address: "A", now: 38, lastPicture: 1), .restart)
        XCTAssertEqual(link.check(address: "A", now: 41, lastPicture: 1), .none)
    }

    func testLiveStaticScreenAndInitialConnectionAreNotRestarted() {
        var link = InstrumentLinkMonitor(address: "A")
        XCTAssertEqual(link.check(address: "A", now: 1, lastPicture: nil, handshake: true), .none)
        XCTAssertEqual(link.check(address: "A", now: 50, lastPicture: 2), .none)
        XCTAssertEqual(link.check(address: "B", now: 51, lastPicture: 2), .requestPicture)
        XCTAssertEqual(link.check(address: "B", now: 54, lastPicture: 52), .none)
        XCTAssertEqual(link.check(address: "B", now: 101, lastPicture: 52), .none)
    }

    func testNewLossInvalidatesProbeAndExpiryPreventsLateRestart() {
        var link = InstrumentLinkMonitor(address: "A")
        XCTAssertEqual(link.check(address: "A", now: 3, lastPicture: 2, handshake: true), .requestPicture)
        XCTAssertEqual(link.check(address: nil, now: 4, lastPicture: 2), .none)
        XCTAssertEqual(link.check(address: "A", now: 8, lastPicture: 2), .requestPicture)
        XCTAssertEqual(link.check(address: nil, now: 9, lastPicture: 2), .none)
        XCTAssertEqual(link.check(address: "A", now: 189, lastPicture: 2), .none)
        XCTAssertEqual(link.check(address: "A", now: 192, lastPicture: 2, handshake: true), .none)
    }
}
