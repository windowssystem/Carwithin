import Foundation

/// Coordinates throttled CarPlay RTSP `forceKeyFrame` requests across local and external decoders.
///
/// Multiple outputs recovering together within `throttleNanoseconds` share one in-flight request.
/// If an early keyframe arrives and clears `wantedSince`, a new recovery request arriving before
/// `throttleNanoseconds` elapses (for example, when an instrument decoder drops that IDR during its
/// post-lock VideoToolbox cooldown) is deferred to the end of the throttle window instead of being
/// dropped with zero attempts scheduled.
struct KeyframeRequestSchedule {
    static let throttleNanoseconds: UInt64 = 250_000_000
    static let maximumAttempts = 8

    enum Decision: Equatable {
        case coalesced
        case sendNow
        case sendAfter(nanoseconds: UInt64, requestID: UInt64)
    }

    struct Attempt: Equatable {
        let number: Int
        let requestID: UInt64
        let sendToken: UInt64
    }

    struct Arrival: Equatable {
        let elapsedMilliseconds: UInt64
        let attempts: Int
    }

    private(set) var wantedSince: UInt64?
    private var lastSent: UInt64?
    private(set) var attempts = 0
    private(set) var reason = ""
    private var activeRequestID: UInt64 = 0
    private var nextRequestID: UInt64 = 1
    private var scheduledThrottleRequestID: UInt64?
    private var nextSendToken: UInt64 = 1

    var isWanted: Bool { wantedSince != nil }

    mutating func reset() {
        wantedSince = nil
        lastSent = nil
        attempts = 0
        scheduledThrottleRequestID = nil
    }

    mutating func request(reason: String, nowNanoseconds now: UInt64) -> Decision {
        if wantedSince == nil {
            wantedSince = now
            attempts = 0
            self.reason = reason
            activeRequestID = nextRequestID
            nextRequestID &+= 1
            scheduledThrottleRequestID = nil
        }
        if let last = lastSent, now < last || now - last < Self.throttleNanoseconds {
            guard attempts == 0 else { return .coalesced }
            guard scheduledThrottleRequestID != activeRequestID else { return .coalesced }
            let elapsed = now >= last ? now - last : 0
            let remaining = Self.throttleNanoseconds - elapsed
            scheduledThrottleRequestID = activeRequestID
            return .sendAfter(nanoseconds: remaining, requestID: activeRequestID)
        }
        return .sendNow
    }

    mutating func consumeScheduledThrottle(requestID: UInt64) -> Bool {
        guard wantedSince != nil, activeRequestID == requestID,
              attempts == 0, scheduledThrottleRequestID == requestID else {
            return false
        }
        scheduledThrottleRequestID = nil
        return true
    }

    mutating func beginAttempt(nowNanoseconds now: UInt64) -> Attempt? {
        guard wantedSince != nil else { return nil }
        scheduledThrottleRequestID = nil
        attempts += 1
        lastSent = now
        let token = nextSendToken
        nextSendToken &+= 1
        return Attempt(number: attempts, requestID: activeRequestID, sendToken: token)
    }

    func canRetry(requestID: UInt64, sendToken: UInt64? = nil) -> Bool {
        guard wantedSince != nil, activeRequestID == requestID else { return false }
        if let sendToken {
            return sendToken + 1 == nextSendToken
        }
        return true
    }

    mutating func abandonAfterMaximumAttempts() {
        wantedSince = nil
        scheduledThrottleRequestID = nil
    }

    mutating func arrived(nowNanoseconds now: UInt64) -> Arrival? {
        guard let since = wantedSince else { return nil }
        wantedSince = nil
        scheduledThrottleRequestID = nil
        let ms = now >= since ? (now - since) / 1_000_000 : 0
        return Arrival(elapsedMilliseconds: ms, attempts: attempts)
    }
}

/// Manages VideoToolbox 0.5 s failure cooldown and post-cooldown keyframe retry scheduling.
struct CodecCooldownRecovery {
    static let cooldownSeconds: TimeInterval = 0.5
    static let timerMarginSeconds: TimeInterval = 0.02

    enum KeyframeAction: Equatable {
        case requestNow
        case coalesced
        case scheduleAfter(delay: TimeInterval, token: UInt64)
    }

    private(set) var lastFailure: TimeInterval = -.infinity
    private var transitionUntil: TimeInterval = -.infinity
    private var scheduledDeadline: TimeInterval?
    private var retryToken: UInt64 = 0

    // An anticipated background transition is not a codec failure. Use the same
    // retry timer so a later real failure can postpone the single pending IDR.
    mutating func beginBackgroundTransition(at now: TimeInterval) -> KeyframeAction {
        transitionUntil = now + Self.cooldownSeconds
        return keyframeAction(at: now)
    }

    private var rebuildAt: TimeInterval { max(transitionUntil, lastFailure + Self.cooldownSeconds) }

    func canRebuild(at now: TimeInterval) -> Bool {
        now >= rebuildAt
    }

    @discardableResult
    mutating func recordFailure(at now: TimeInterval) -> Bool {
        let shouldLog = now - lastFailure > 4
        lastFailure = now
        return shouldLog
    }

    mutating func keyframeAction(at now: TimeInterval) -> KeyframeAction {
        if canRebuild(at: now) {
            scheduledDeadline = nil
            return .requestNow
        }
        let readyAt = rebuildAt
        if let existing = scheduledDeadline, existing >= readyAt {
            return .coalesced
        }
        retryToken &+= 1
        scheduledDeadline = readyAt
        let delay = max(Self.timerMarginSeconds, (readyAt - now) + Self.timerMarginSeconds)
        return .scheduleAfter(delay: delay, token: retryToken)
    }

    mutating func fireScheduledKeyframe(token: UInt64, at now: TimeInterval, stillNeeded: Bool) -> KeyframeAction? {
        guard token == retryToken, scheduledDeadline != nil else { return nil }
        scheduledDeadline = nil
        guard stillNeeded else { return nil }
        return keyframeAction(at: now)
    }

    mutating func markRecovered() {
        scheduledDeadline = nil
        retryToken &+= 1
    }
}

/// Tracks stalled instrument frame pulls across iOS screen lock transitions.
struct PullStallWatchdog {
    private var firstWait: TimeInterval?
    private var openingRequests = 0
    private(set) var lastDecodedAt: TimeInterval?
    private(set) var lastPullRefresh: TimeInterval = -.infinity
    private(set) var missingEncodeSince: TimeInterval?

    struct Evaluation: Equatable {
        let rebuildEncoder: Bool
        let requestKeyframe: Bool
    }

    mutating func recordDecodedFrame(at now: TimeInterval) {
        firstWait = nil
        openingRequests = 0
        lastDecodedAt = now
    }

    mutating func recordEncodeOutcome(succeeded: Bool, at now: TimeInterval) {
        missingEncodeSince = succeeded ? nil : (missingEncodeSince ?? now)
    }

    mutating func evaluatePull(at now: TimeInterval, waitingForIDR: Bool, canRebuildCodec: Bool) -> Evaluation {
        var rebuildEncoder = false
        if let since = missingEncodeSince, now - since >= 2 {
            missingEncodeSince = nil
            rebuildEncoder = true
        }
        let shouldRefresh: Bool
        if let lastDecodedAt {
            if waitingForIDR {
                shouldRefresh = canRebuildCodec
                    && now - lastDecodedAt >= CodecCooldownRecovery.cooldownSeconds
                    && now - lastPullRefresh >= 1
            } else {
                shouldRefresh = now - lastDecodedAt >= 5 && now - lastPullRefresh >= 5
            }
        } else {
            // A lost first IDR has no lastDecodedAt. Start the clock only once
            // the dashboard is ready. Never spend the retry budget during cooldown.
            if firstWait == nil { firstWait = now }
            let delay: TimeInterval = openingRequests == 0 ? 1 : (openingRequests == 1 ? 2 : 5)
            shouldRefresh = canRebuildCodec && openingRequests < 5
                && now - max(firstWait ?? now, lastPullRefresh) >= delay
            if shouldRefresh { openingRequests += 1 }
        }
        if shouldRefresh {
            lastPullRefresh = now
        }
        return Evaluation(rebuildEncoder: rebuildEncoder, requestKeyframe: shouldRefresh)
    }
}

/// CarPlay can deliver the SPS and PPS separately before the first IDR.
/// An instrument joining later needs all three, even if it missed the setup packet.
struct H264OpeningFrame {
    private var parameters = VideoParameterSets(codec: .h264)

    mutating func accept(_ data: Data) -> Data? {
        guard let ranges = try? AnnexB.unitRanges(in: data) else { return nil }
        var hasIDR = false
        var picture = [Range<Int>]()
        for range in ranges {
            let byte = data[range.lowerBound]
            if VideoCodec.h264.parameterSet(firstByte: byte) != nil {
                guard range.count <= 65535 else { return nil }
                parameters.absorb(data.subdata(in: range))
            } else {
                if VideoCodec.h264.isRandomAccess(firstByte: byte) { hasIDR = true }
                picture.append(range)
            }
        }
        guard hasIDR, parameters.isComplete, let body = try? AnnexB.annexB(picture, in: data) else { return nil }
        var output = Data()
        for unit in parameters.ordered {
            output.append(contentsOf: [0, 0, 0, 1])
            output.append(unit)
        }
        output.append(body)
        return output
    }
}

/// Tracks a single local projection. An idle map is never evidence of a lost link.
/// A new dashboard handshake or a return to the original network starts a probe.
struct InstrumentLinkMonitor {
    enum Action: Equatable { case none, requestPicture, restart }
    private var address: String?
    private var lostAt: TimeInterval?
    private var probeAt: TimeInterval?
    private var expired = false
    private(set) var quietProbe = false
    private var lastQuietCheck = -Double.infinity

    init(address: String) { self.address = address }

    mutating func check(address current: String?, now: TimeInterval, lastPicture: TimeInterval?,
                        handshake: Bool = false, checkSilence: Bool = false) -> Action {
        guard !expired else { return .none }
        guard let current else {
            if lostAt == nil { lostAt = now }
            address = nil
            probeAt = nil
            return .none
        }
        if let lostAt, now - lostAt >= 180 {
            expired = true
            return .none
        }
        let returned = address != current
        address = current
        lostAt = nil
        // Never restart an initial connection that has not produced a picture.
        guard let lastPicture else { return .none }
        if let probeAt {
            if lastPicture > probeAt {
                self.probeAt = nil
            } else if !returned {
                // Duplicate socket notifications must not postpone the deadline.
                guard now - probeAt >= (quietProbe ? 6 : 3) else { return .none }
                self.probeAt = nil
                return .restart
            }
        }
        // Test missing source packets, never pixel equality. A paused picture can be legitimate.
        let quiet = checkSilence && now - lastPicture >= 12 && now - lastQuietCheck >= 120
        if handshake || returned || quiet {
            quietProbe = quiet && !handshake && !returned
            if quietProbe { lastQuietCheck = now }
            probeAt = now
            return .requestPicture
        }
        return .none
    }
}
