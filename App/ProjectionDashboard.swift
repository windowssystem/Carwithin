import CoreImage
import CoreText
import CoreLocation
import AVFoundation

/// Runs on the main thread. Never pass a position or a route to the video pipeline.
final class DashboardLocation: NSObject, CLLocationManagerDelegate {
    private let manager = CLLocationManager()
    private var receive: ((DashboardSpeed?, Bool) -> Void)?

    func start(background: Bool, receive: @escaping (DashboardSpeed?, Bool) -> Void) {
        self.receive = receive
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.activityType = .automotiveNavigation
        setBackground(background)
        if manager.authorizationStatus == .notDetermined { manager.requestWhenInUseAuthorization() }
        locationManagerDidChangeAuthorization(manager)
    }

    func setBackground(_ enabled: Bool) {
        #if os(iOS) && !targetEnvironment(macCatalyst)
        guard receive != nil else { return }
        manager.allowsBackgroundLocationUpdates = enabled
        manager.showsBackgroundLocationIndicator = enabled
        #endif
    }

    func stop() {
        receive = nil
        manager.stopUpdatingLocation()
        manager.delegate = nil
        #if os(iOS) && !targetEnvironment(macCatalyst)
        manager.allowsBackgroundLocationUpdates = false
        #endif
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        guard let receive else { return }
        switch manager.authorizationStatus {
        case .authorizedAlways, .authorizedWhenInUse: manager.startUpdatingLocation()
        case .denied, .restricted: manager.stopUpdatingLocation(); receive(nil, true)
        default: break
        }
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let fix = locations.last else { return }
        let speed = fix.horizontalAccuracy >= 0
            ? DashboardSpeed(metersPerSecond: fix.speed, accuracy: fix.speedAccuracy, timestamp: fix.timestamp) : nil
        receive?(speed, false)
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        receive?(nil, (error as? CLError)?.code == .denied)
    }
}

/// Owns a single encoder for the entire session, including map/main switches.
final class ProjectionDashboard {
    private let queue = DispatchQueue(label: "CarWithin.dashboard", qos: .userInitiated)
    private let capacity = DispatchSemaphore(value: 6)
    private let lock = NSLock()
    private var decoded: CVPixelBuffer?
    private var decodeError: Error?
    private var decoder: TailingH264Decoder?
    private lazy var context = CIContext(options: [.useSoftwareRenderer: true, .cacheIntermediates: false])
    private var parameters = VideoParameterSets(codec: .h264)
    private var latest: CVPixelBuffer?
    private var map: Bool?
    private var changed = false
    private var force = true
    private var lastFrame = 0.0
    private var frame = 0
    private var timer: DispatchSourceTimer?
    private var encoder: H264Encoder?
    private let fps: Int
    private let output: (H264EncodedFrame) -> Void
    private var encoded: Result<H264EncodedFrame, Error>?
    private var retryAt = 0.0
    private var dropped = 0
    private var software = false
    private var pool: CVPixelBufferPool?
    private let width: Int, height: Int
    let layout: DashboardLayout
    let style: ProjectionStyle
    private var speed: DashboardSpeed?
    private var denied = false
    private let request: () -> Void
    private let log: (String) -> Void
    private var lastError = -10.0
    private let clock: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "HH:mm:ss"
        return formatter
    }()

    init(width: Int, height: Int, layout: DashboardLayout, style: ProjectionStyle,
         request: @escaping () -> Void, log: @escaping (String) -> Void,
         output: @escaping (H264EncodedFrame) -> Void) throws {
        self.width = width
        self.height = height
        self.layout = layout
        self.style = style
        self.request = request
        self.log = log
        self.output = output
        fps = style == .hybrid ? 24 : style == .testPattern ? 15 : 4
        encoder = try makeEncoder()
        let attributes: [CFString: Any] = [kCVPixelBufferWidthKey: width, kCVPixelBufferHeightKey: height,
            kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA, kCVPixelBufferIOSurfacePropertiesKey: [:]]
        guard CVPixelBufferPoolCreate(nil, nil, attributes as CFDictionary, &pool) == kCVReturnSuccess else {
            throw NSError(domain: "Dashboard", code: 1)
        }
        let timer = DispatchSource.makeTimerSource(queue: queue)
        self.timer = timer
        timer.schedule(deadline: .now(), repeating: .nanoseconds(1_000_000_000 / fps), leeway: .milliseconds(3))
        timer.setEventHandler { [weak self] in autoreleasepool { self?.draw() } }
        timer.resume()
    }

    private func makeEncoder() throws -> H264Encoder {
        func create(_ softwareOnly: Bool) throws -> H264Encoder {
            try H264Encoder(width: width, height: height, fps: fps,
                bitrate: min(12_000_000, max(900_000, width * height * 5)), softwareOnly: softwareOnly) { [weak self] result in
                guard let self else { return }
                self.lock.withLock { self.encoded = result }
            }
        }
        if software, let fallback = try? create(true) { return fallback }
        return try create(false)
    }

    func stop() {
        queue.async {
            self.timer?.cancel()
            self.timer = nil
            self.decoder?.invalidate()
            self.encoder?.invalidate()
            self.encoder = nil
        }
    }

    func update(_ speed: DashboardSpeed?, denied: Bool) {
        queue.async { self.speed = speed; self.denied = denied; self.changed = true }
    }

    func keyframe() { queue.async { self.force = true } }

    // Drop the remainder of a broken GOP rather than queuing unbounded stale input.
    private var dropping = false // called only on the receiver queue
    func append(_ data: Data, keyframe: Bool, map: Bool) {
        guard !dropping || keyframe else { return }
        guard capacity.wait(timeout: .now()) == .success else {
            if !dropping || keyframe { request() }
            dropping = true
            return
        }
        dropping = false
        queue.async {
            defer { self.capacity.signal() }
            guard self.timer != nil else { return }
            if self.map != map {
                self.map = map
                self.latest = nil
                self.parameters = VideoParameterSets(codec: .h264)
                self.resetDecoder()
            }
            do {
                var picture: [Data] = []
                for unit in try AnnexB.units(in: data) {
                    if VideoCodec.h264.parameterSet(unit) != nil {
                        if self.parameters.absorb(unit) { self.resetDecoder() }
                    } else { picture.append(unit) }
                }
                guard !picture.isEmpty else { return }
                if self.decoder == nil {
                    guard keyframe, self.parameters.isComplete else { return }
                    self.decoder = try TailingH264Decoder(configuration: self.parameters.decoderConfigurationRecord(),
                        output: { [weak self] image in self?.lock.withLock { self?.decoded = image } },
                        failure: { [weak self] error in self?.lock.withLock { self?.decodeError = error } })
                }
                guard let decoder = self.decoder else { return }
                try decoder.decode(AnnexB.lengthPrefixed(picture),
                    presentationTimeMicroseconds: Int64(ProcessInfo.processInfo.systemUptime * 1e6), isKeyframe: keyframe)
                decoder.waitForFrames()
                try self.lock.withLock {
                    defer { self.decoded = nil; self.decodeError = nil }
                    if let error = self.decodeError { throw error }
                    if let image = self.decoded { self.latest = image; self.changed = true }
                }
            } catch {
                self.resetDecoder()
                self.report(error)
                self.request()
            }
        }
    }

    private func resetDecoder() {
        decoder?.invalidate()
        decoder = nil
        force = true
    }

    private func report(_ error: Error) {
        let now = ProcessInfo.processInfo.systemUptime
        if now - lastError > 3 { log("仪表视频异常 \(error)"); lastError = now }
    }

    private func draw() {
        let now = ProcessInfo.processInfo.systemUptime
        guard timer != nil, now >= retryAt else { return }
        if style == .hybrid && (latest == nil || (!changed && !force && now - lastFrame < 0.5)) { return }
        var buffer: CVPixelBuffer?
        guard let pool, CVPixelBufferPoolCreatePixelBuffer(nil, pool, &buffer) == kCVReturnSuccess, let buffer else { return }
        if let latest {
            let image = CIImage(cvPixelBuffer: latest)
            context.render(image.transformed(by: CGAffineTransform(scaleX: CGFloat(width) / image.extent.width,
                y: CGFloat(height) / image.extent.height)), to: buffer)
        }
        guard paint(buffer, now: now) else { return }
        do {
            if encoder == nil { encoder = try makeEncoder() }
            guard let encoder else { return }
            try encoder.encode(buffer, presentationTime: CMTime(seconds: now, preferredTimescale: 1_000_000),
                               forceKeyframe: force)
            encoder.complete()
            let result = lock.withLock {
                defer { encoded = nil }
                return encoded
            }
            guard let picture = try result?.get(), !force || picture.isKeyframe else {
                throw H264EncoderError.frameDropped
            }
            dropped = 0
            output(picture)
            frame += 1
            changed = false
            force = false
            lastFrame = now
        } catch {
            // iOS can invalidate the hardware session at the background transition.
            if case H264EncoderError.frameDropped = error, dropped < 4 { dropped += 1; return }
            encoder?.invalidate()
            encoder = nil
            lock.withLock { encoded = nil }
            dropped = 0
            software.toggle()
            force = true
            retryAt = now + 0.5
            report(error)
        }
    }

    private func paint(_ buffer: CVPixelBuffer, now: Double) -> Bool {
        guard CVPixelBufferLockBaseAddress(buffer, []) == kCVReturnSuccess else { return false }
        defer { CVPixelBufferUnlockBaseAddress(buffer, []) }
        guard let c = CGContext(data: CVPixelBufferGetBaseAddress(buffer), width: width, height: height,
            bitsPerComponent: 8, bytesPerRow: CVPixelBufferGetBytesPerRow(buffer), space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue) else { return false }
        if style.standalone {
            c.setFillColor(CGColor(gray: 0, alpha: 1))
            c.fill(CGRect(x: 0, y: 0, width: width, height: height))
        }
        let p = layout.panel, w = p.width, h = p.height, s = min(w,h)
        c.translateBy(x: p.minX, y: CGFloat(height) - p.maxY)
        let bounds = CGRect(origin: .zero, size: p.size)
        c.clip(to: bounds)
        let mint = CGColor(red: 0.23, green: 0.96, blue: 0.79, alpha: 1)
        let pale = CGColor(red: 0.68, green: 0.8, blue: 0.9, alpha: 1)
        let white = CGColor(gray: 1, alpha: 1)
        let dark = CGColor(red: 0.025, green: 0.065, blue: 0.12, alpha: 1)
        c.setFillColor(dark)
        c.fill(bounds)
        func label(_ text: String, _ x: CGFloat, _ y: CGFloat, _ size: CGFloat, _ color: CGColor) {
            let font = CTFontCreateWithName("Menlo-Bold" as CFString, size, nil)
            let line = CTLineCreateWithAttributedString(NSAttributedString(string: text, attributes: [
                NSAttributedString.Key(kCTFontAttributeName as String): font,
                NSAttributedString.Key(kCTForegroundColorAttributeName as String): color]))
            let length = CGFloat(CTLineGetTypographicBounds(line, nil, nil, nil))
            c.textPosition = CGPoint(x: w*x - length/2, y: h*y - CTFontGetCapHeight(font)/2)
            CTLineDraw(line, c)
        }
        let date = Date(), time = clock.string(from: date)
        if style == .testPattern {
            c.setStrokeColor(pale.copy(alpha: 0.25)!)
            c.setLineWidth(max(1, s/300))
            for i in 1..<10 {
                let t = CGFloat(i)/10
                c.move(to: CGPoint(x: w*t, y: 0)); c.addLine(to: CGPoint(x: w*t, y: h))
                c.move(to: CGPoint(x: 0, y: h*t)); c.addLine(to: CGPoint(x: w, y: h*t))
            }
            c.strokePath()
            c.setStrokeColor(mint)
            c.setLineWidth(s*0.01)
            c.stroke(bounds.insetBy(dx: s*0.01, dy: s*0.01))
            c.strokeEllipse(in: CGRect(x: w/2-s*0.33, y: h/2-s*0.33, width: s*0.66, height: s*0.66))
            c.setFillColor(mint)
            let travel = 0.5 + 0.45 * sin(now * 2)
            c.fillEllipse(in: CGRect(x: w*travel-s*0.024, y: h*0.09, width: s*0.048, height: s*0.048))
            label("\(width) x \(height)", 0.5, 0.90, 0.065*s, pale)
            label(time, 0.5, 0.55, 0.102*s, white)
            label(String(format: "#%06d", frame % 1_000_000), 0.5, 0.40, 0.067*s, mint)
        } else {
            let value = speed?.value(at: date)
            let status = denied ? "GPS OFF" : value == nil ? "GPS ..." : "GPS"
            let wide = w > h*2
            let center: CGFloat = wide ? 0.28 : 0.5
            let size = min(w*0.46, h*0.50)
            label(value.map(String.init) ?? "--", center, wide ? 0.5 : 0.55, size, white)
            label("km/h", wide ? 0.52 : 0.5, wide ? 0.42 : 0.55 - size/h*0.65, s*0.087, mint)
            label(status, wide ? 0.78 : 0.5, wide ? 0.66 : 0.87, s*0.077, value == nil ? pale : mint)
            label(time, wide ? 0.78 : 0.5, wide ? 0.33 : 0.125, s*0.087, pale)
            c.setFillColor(mint)
            c.fill(CGRect(x: w*0.35, y: h-s*0.017, width: w*0.30, height: s*0.017))
        }
        return true
    }
}
