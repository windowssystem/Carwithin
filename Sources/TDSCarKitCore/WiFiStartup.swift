// Main-actor owner creates one instance per wait or pre-video recovery attempt.
// A cancelled or completed attempt can never deliver another startup signal.
final class WiFiStartup {
    enum Step: Equatable { case wait, ready, expired, finished }
    private var candidate: String?
    private var samples = 0
    private var remaining: Int
    private let started: Double
    private let initialAddress: String?
    private var lostAddress = false
    private var finished = false

    init(now: Double, vehicle: Bool, monitoring initialAddress: String? = nil) {
        started = now
        self.initialAddress = initialAddress
        remaining = initialAddress == nil ? (vehicle ? 120 : 60) : 90
    }

    func cancel() { finished = true }

    // The app may be suspended before the next polling tick.
    func pause() {
        candidate = nil
        samples = 0
    }

    func sample(now: Double, active: Bool, address: String?) -> Step {
        guard !finished else { return .finished }
        guard now - started < 300 else { finished = true; return .expired }
        if !Self.usable(address) { lostAddress = true }
        guard active else { pause(); return .wait }
        if let address, Self.usable(address), address != initialAddress || lostAddress {
            if candidate != address { pause(); candidate = address }
            samples += 1
            if samples >= (initialAddress == nil ? 2 : 3) {
                finished = true
                return .ready
            }
        } else {
            pause()
        }
        remaining -= 1
        if remaining == 0 { finished = true; return .expired }
        return .wait
    }

    private static func usable(_ address: String?) -> Bool {
        guard let address else { return false }
        let parts = address.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4, let first = UInt8(parts[0]), first > 0, first < 224, first != 127,
              parts.allSatisfy({ part in UInt8(part).map { String($0) == part } == true }) else { return false }
        return first != 169 || UInt8(parts[1]) != 254
    }
}

// On cancellation DHCP may not yet have assigned an endpoint to suppress.
// Transfer the stop to the first endpoint on this output, then let normal
// per-endpoint suppression handle future ticks.
struct WiFiPendingStop {
    private var output: Int?

    mutating func cancelWait(on output: Int) { self.output = output }
    mutating func reset() { output = nil }
    mutating func consume(on current: Int, hasEndpoint: Bool) -> Bool {
        guard let output else { return false }
        guard output == current else { reset(); return false }
        guard hasEndpoint else { return false }
        reset()
        return true
    }
}



// Track the usable address separately from the startup attempt. A first DHCP
// address can be followed by a different address on the same subnet.
struct WiFiStartupStability {
    private var address: String?
    private var since: Double?
    private(set) var lastChange: Double?

    // An address already present at launch needs no transition delay.
    // A missing initial address, loss or path change still requires settling.
    private var launchAddress: String?
    mutating func beginObserving(_ initial: String?) {
        launchAddress = initial
        address = initial
    }

    mutating func invalidate() {
        launchAddress = nil
        address = nil
        since = nil
    }

    mutating func stableAddress(_ address: String?, now: Double) -> String? {
        if let launchAddress, launchAddress == address { return address }
        launchAddress = nil
        if self.address != address || since == nil {
            self.address = address
            since = now
            lastChange = now
        }
        guard let address, let since, now - since >= 3 else { return nil }
        return address
    }
}

/// Keep the configured port for the next launch. Never change TLS or AirPlay.
enum BrowserHTTP {
    static func alternate(port: UInt16, https: UInt16?, secure: Bool, airPlay: Bool) -> UInt16? {
        guard port == 80, !secure, !airPlay else { return nil }
        return https == 9888 ? 9887 : 9888
    }

    static func address(host: String, port: UInt16) -> String {
        port == 80 ? "http://\(host)/" : "http://\(host):\(port)/"
    }
}
