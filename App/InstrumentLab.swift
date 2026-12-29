#if DEBUG
import Foundation
import UIKit
import Network

/// Debug only. Source comparison is opt-in and streams to the same instrument host.
private struct PixelProbe {
    var frames = 0
    var changes = 0
    private var previous = [UInt8]()
    private var sampled = -Double.infinity

    mutating func sample(_ buffer: CVPixelBuffer) {
        frames += 1
        let now = ProcessInfo.processInfo.systemUptime
        guard now - sampled >= 0.10, CVPixelBufferGetPixelFormatType(buffer) == kCVPixelFormatType_32BGRA,
              CVPixelBufferLockBaseAddress(buffer, .readOnly) == kCVReturnSuccess else { return }
        defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(buffer) else { return }
        sampled = now
        let w = CVPixelBufferGetWidth(buffer), h = CVPixelBufferGetHeight(buffer)
        let stride = CVPixelBufferGetBytesPerRow(buffer)
        var pixels = [UInt8]()
        pixels.reserveCapacity(160 * 90)
        for y in 0..<90 {
            let row = base.advanced(by: (y*h/90)*stride).assumingMemoryBound(to: UInt8.self)
            for x in 0..<160 { pixels.append(row[(x*w/160)*4+1]) }
        }
        if !previous.isEmpty {
            var count = 0
            for i in pixels.indices where abs(Int(previous[i]) - Int(pixels[i])) >= 16 {
                count += 1
                if count >= 12 { break }
            }
            guard count >= 12 else { return }
            changes += 1
        }
        previous = pixels
    }
}

final class InstrumentLab {
    static let current = InstrumentLab()
    let host: String
    let preset: Int
    let duration: Int
    let startedAt = ProcessInfo.processInfo.systemUptime
    let defunctListener = ProcessInfo.processInfo.arguments.contains("--lab-defunct-listener")
    let stallOnly = ProcessInfo.processInfo.arguments.contains("--lab-stall-only")
    let stallSource = ProcessInfo.processInfo.arguments.contains("--lab-stall-source")
    private let ticket: String
    let mockPeripheralID = UUID()
    private let trace = ProcessInfo.processInfo.arguments.contains("--lab-trace-source")
    private var input = PixelProbe(), fitted = PixelProbe()
    private var inputErrors = 0
    private var mirror: NWConnection?
    private var outstanding = 0
    private var mirrorFailed = false

    func decoded(_ image: CVPixelBuffer) {
        if trace { lock.withLock { input.sample(image) } }
    }

    func scaled(_ image: CVPixelBuffer) {
        if trace { lock.withLock { fitted.sample(image) } }
    }

    func decoderFailed() {
        if trace { lock.withLock { inputErrors += 1 } }
    }

    func copySource(_ data: Data) {
        guard trace, !data.isEmpty else { return }
        lock.withLock {
            guard let mirror, !mirrorFailed else { return }
            guard data.count <= 8 << 20, outstanding < 32 else {
                mirrorFailed = true
                mirror.cancel()
                return
            }
            outstanding += 1
            var length = UInt32(data.count).bigEndian
            var packet = Data(bytes: &length, count: 4)
            packet.append(data)
            mirror.send(content: packet, completion: .contentProcessed { [weak self] error in
                guard let self else { return }
                self.lock.withLock {
                    self.outstanding -= 1
                    if error != nil { self.mirrorFailed = true }
                }
            })
        }
    }
    private let lock = NSLock()
    private var frames = 0, keys = 0, omitted = 0
    private let omitFirstIDR = ProcessInfo.processInfo.arguments.contains("--lab-omit-first-idr")
    private var lastFrame: TimeInterval?
    private var socket: NinebotUDPSocket?
    private var local = ""
    private var wifiMissingSince: TimeInterval?
    private var wifiMissingInBackground = false
    private var wifiReturns = 0
    private var sequence = 0
    private var description: [String: Any] = [:]
    private var timer: Timer?

    private init?() {
        let a = ProcessInfo.processInfo.arguments
        guard let i = a.firstIndex(of: "--instrument-lab"), a.indices.contains(i + 4),
              let mode = Int(a[i + 2]), let seconds = Int(a[i + 3]), (5...14400).contains(seconds),
              UUID(uuidString: a[i + 4]) != nil else { return nil }
        let ip = a[i + 1], bytes = ip.split(separator: ".").compactMap { UInt8($0) }
        guard bytes.count == 4, bytes.map(String.init).joined(separator: ".") == ip,
              bytes[0] == 10 || (bytes[0] == 172 && (16...31).contains(bytes[1])) ||
                (bytes[0] == 192 && bytes[1] == 168), bytes[3] != 0, bytes[3] != 255 else { return nil }
        host = ip
        preset = mode
        duration = seconds
        ticket = a[i + 4]
    }

    func shouldOmitSourceFrame(key: Bool) -> Bool {
        lock.withLock {
            frames += 1
            if key { keys += 1 }
            lastFrame = ProcessInfo.processInfo.systemUptime
            if omitFirstIDR && key && keys == 1 {
                omitted += 1
                return true
            }
            return false
        }
    }

    func begin(title: String, transport: String, width: Int, height: Int, fps: Int,
               motion: @escaping (CarPlayControl) -> Void, state: @escaping () -> String, finish: @escaping () -> Void) {
        description = ["ticket": ticket, "preset": preset, "name": title, "wire": transport,
                       "width": width, "height": height, "fps": fps]
        let deadline = ProcessInfo.processInfo.systemUptime + Double(duration)
        let verify = ProcessInfo.processInfo.arguments.contains("--lab-page-check")
        let exercise = ProcessInfo.processInfo.arguments.contains("--lab-motion")
        if trace {
            let connection = NWConnection(host: NWEndpoint.Host(host), port: 24933, using: .tcp)
            lock.withLock { mirror = connection }
            connection.start(queue: DispatchQueue(label: "CarWithin.InstrumentLab.Source"))
            connection.send(content: Data(ticket.utf8), completion: .idempotent)
        }
        var tick = 0
        let timer = Timer(timeInterval: 1, repeats: true) { [weak self] timer in
            guard let self else { timer.invalidate(); return }
            if ProcessInfo.processInfo.systemUptime >= deadline {
                timer.invalidate()
                finish()
                self.send("end")
                self.lock.withLock { self.mirror?.cancel(); self.mirror = nil }
            } else {
                tick += 1
                self.description["pageCheck"] = nil
                if verify && (tick % 30 == 10 || tick % 30 == 14 || (self.stallSource && (tick == 21 || tick == 24))) {
                    self.description["wheel"] = nil
                    motion(.home)
                    self.description["pageCheck"] = tick
                } else if exercise && tick.isMultiple(of: 2) {
                    let next = !tick.isMultiple(of: 4)
                    motion(next ? .knobNext : .knobPrevious)
                    self.description["wheel"] = next ? 1 : -1
                } else { self.description["wheel"] = nil }
                self.send(state())
            }
        }
        self.timer = timer
        RunLoop.main.add(timer, forMode: .common)
        send("launch")
    }

    func send(_ event: String) {
        guard !description.isEmpty else { return }
        let now = ProcessInfo.processInfo.systemUptime
        let background = UIApplication.shared.applicationState == .background
        guard let ip = ReceiverConfiguration.wifiIPv4Address() else {
            if wifiMissingSince == nil {
                wifiMissingSince = now
                wifiMissingInBackground = background
            }
            wifiMissingInBackground = wifiMissingInBackground && background
            socket = nil
            return
        }
        if let since = wifiMissingSince {
            wifiReturns += 1
            description["wifiReturns"] = wifiReturns
            description["wifiAbsentMs"] = Int((now - since) * 1000)
            description["wifiBackground"] = wifiMissingInBackground && background
            description["wifiAddressChanged"] = local != ip
            wifiMissingSince = nil
        }
        if ip != local || socket == nil {
            local = ip
            socket = try? NinebotUDPSocket(localIP: ip, localPort: 0, remoteIP: host, remotePort: 24931)
        }
        let snapshot = lock.withLock { (frames, keys, lastFrame, omitted) }
        var report = description
        sequence += 1
        if trace {
            lock.withLock {
                report["decoded"] = input.frames
                report["decodedChanges"] = input.changes
                report["scaled"] = fitted.frames
                report["scaledChanges"] = fitted.changes
                report["decoderErrors"] = inputErrors
                report["traceFailed"] = mirrorFailed
            }
        }
        report["seq"] = sequence
        report["event"] = event
        report["source"] = snapshot.0
        report["idr"] = snapshot.1
        report["omitted"] = snapshot.3
        report["sourceAge"] = snapshot.2.map { Int((ProcessInfo.processInfo.systemUptime - $0) * 1000) } ?? -1
        report["phase"] = UIApplication.shared.applicationState == .background ? "background" :
            (UIApplication.shared.applicationState == .active ? "active" : "inactive")
        report["protected"] = !UIApplication.shared.isProtectedDataAvailable
        if let data = try? JSONSerialization.data(withJSONObject: report) {
            do { try socket?.send(data, retryOnBackpressure: false) } catch { socket = nil }
        }
    }
}
#endif
