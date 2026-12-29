import Foundation
import Network
import CoreGraphics
#if SWIFT_PACKAGE
import TDSCarKitCore
#endif

/// All listener/session state is confined to queue. UI callbacks are always main-thread.
final class NativeReceiver {
    private let queue = DispatchQueue(label: "TDSCarKit.receiver")
    private var listener: NWListener?
    private var connections: [UUID: NWConnection] = [:]
    private var sessions: [UUID: SessionState] = [:]
    /// Access units handed to the main thread but not yet consumed. Over the limit, the local
    /// display skips to the next keyframe instead of dropping arbitrary (dependent) P-frames.
    private var localInFlight = 0
    private var localSkipping = false
    private let maximumLocalInFlight = 12
    private var localVideoEnabled = true
    private var backgroundVideoTimer: DispatchSourceTimer?

    func monitorBackgroundVideo(_ enabled: Bool) {
        queue.async { [weak self] in
            guard let self else { return }
            self.stopBackgroundVideoMonitor()
            guard enabled else { return }
            self.motorcyclePXC.enteringBackground()
            self.cfmoto5.enteringBackground()
            self.cfmoto62.enteringBackground()
            let timer = DispatchSource.makeTimerSource(queue: self.queue)
            timer.schedule(deadline: .now() + 5, repeating: 5, leeway: .seconds(1))
            weak var observed: CarPlayMediaSession?
            func begin(_ media: CarPlayMediaSession) {
                observed = media
                media.projectedVideo.begin(now: ProcessInfo.processInfo.systemUptime)
            }
            if let media = self.activeMedia { begin(media) }
            timer.setEventHandler { [weak self] in
                guard let self, let media = self.activeMedia else { return }
                guard observed === media else { begin(media); return }
                let map = media.browserScreens?.showingMap == true
                let now = ProcessInfo.processInfo.systemUptime
                guard media.hasEventChannel, media.hasProjectedVideoConnection,
                      media.projectedVideo.needsKeyFrame(map: map, now: now) else { return }
                let sent = map ? media.requestMapKeyFrame() : media.requestKeyFrame()
                let gap = Int(now - (media.projectedVideo.lastFrame ?? now))
                self.log("后台外接视频源 \(map ? 111 : 110) 已 \(gap) 秒无新帧，关键帧请求 \(media.projectedVideo.attempts)/3，发送\(sent ? "成功" : "未完成")")
                if media.projectedVideo.attempts >= 3 { self.backgroundVideoTimer?.cancel() }
            }
            self.backgroundVideoTimer = timer
            timer.resume()
        }
    }

    private func stopBackgroundVideoMonitor() {
        guard let timer = backgroundVideoTimer else { return }
        timer.cancel()
        backgroundVideoTimer = nil
        if let media = activeMedia {
            let progress = media.projectedVideo
            if let last = progress.lastFrame {
                let gap = Int(ProcessInfo.processInfo.systemUptime - last)
                log("结束后台监测，外接视频源 \(progress.map ? 111 : 110)，距上帧 \(gap) 秒，后台补帧请求 \(progress.attempts) 次，事件通道\(media.hasEventChannel ? "可用" : "不可用")")
            }
            media.projectedVideo.end()
        }
    }

    func kove24EnteringBackground() {
        queue.async { [weak self] in self?.kove24.enteringBackground() }
    }

    func setLocalVideoEnabled(_ enabled: Bool) {
        queue.async { [weak self] in
            self?.localVideoEnabled = enabled
            if !enabled { self?.localSkipping = false }
        }
    }
    #if DEBUG
    private var diagnosticStarted = ProcessInfo.processInfo.systemUptime
    private var diagnosticCPU = TailingPerformanceDiagnostics.cpuTime()
    private var diagnosticFrames = 0, diagnosticBytes = 0
    private var diagnosticPreviousArrival: Double?
    private var diagnosticGap = 0.0, diagnosticWork = 0.0, diagnosticMainDelay = 0.0, diagnosticMainWork = 0.0
    private func recordPerformance(arrival: Double, bytes: Int, work: Double) {
        diagnosticFrames += 1; diagnosticBytes += bytes
        if let previous = diagnosticPreviousArrival { diagnosticGap = max(diagnosticGap, arrival - previous) }
        diagnosticPreviousArrival = arrival; diagnosticWork = max(diagnosticWork, work)
        let elapsed = arrival - diagnosticStarted
        guard elapsed >= 5 else { return }
        let cpu = TailingPerformanceDiagnostics.cpuTime()
        log(String(format: CWL("接收性能：输入 %.1f FPS / %.0f KiB/s，最大帧间隔 %.0f ms，转发最大 %.1f ms，本机队列 %d，主线程排队/处理最大 %.1f/%.1f ms，CPU %.0f%%（单核100%%），热状态 %d，低电量模式 %d"),
            Double(diagnosticFrames) / elapsed, Double(diagnosticBytes) / elapsed / 1024,
            diagnosticGap * 1000, diagnosticWork * 1000, localInFlight,
            diagnosticMainDelay * 1000, diagnosticMainWork * 1000,
            (cpu - diagnosticCPU) / elapsed * 100, ProcessInfo.processInfo.thermalState.rawValue,
            ProcessInfo.processInfo.isLowPowerModeEnabled ? 1 : 0))
        diagnosticStarted = arrival; diagnosticCPU = cpu; diagnosticFrames = 0; diagnosticBytes = 0
        diagnosticGap = 0; diagnosticWork = 0; diagnosticMainDelay = 0; diagnosticMainWork = 0
    }
    #endif
    // forceKeyFrame state: throttled sends, resent every second until a keyframe arrives.
    private var keyframeSchedule = KeyframeRequestSchedule()
    private var touchSlots = TouchSlots(count: CarPlayInfo.touchContacts)
    private var displaySize: (width: Int, height: Int)?
    private var nightMode: Bool?
    private var generation = UUID()
    private var usesKoveVideoLifecycle = false
    private var airPlayIdentity: AirPlayCredentials?
    private let videoOutput = VideoOutputServer()
    private let carLife = CarLifeOutput()
    private let zeeho = ZeehoOutput()
    private lazy var zeeho62 = Zeeho62Legacy.ReconnectingOutput(queue: queue)
    var onZeehoState: ((String) -> Void)?
    private let ninebot = NinebotOutput()
    enum ReconnectingInstrument {
        case ninebot, zeeho62, zeeho, cfmoto, other

        var name: String {
            switch self {
            case .ninebot: return "九号"
            case .zeeho: return "极核"
            case .zeeho62: return "极核 6.2 寸"
            case .cfmoto: return "春风"
            case .other: return "外接"
            }
        }
    }
    var onStaleInstrumentSource: ((ReconnectingInstrument, UUID) -> Void)?
    var onOutputProgress: ((UUID, ProjectionJournal.Event) -> Void)?
    private func instrumentProgress() -> (ProjectionJournal.Event) -> Void {
        let startup = instrumentStartupID
        return { [weak self] event in
            guard let startup else { return }
            DispatchQueue.main.async { [weak self] in self?.onOutputProgress?(startup, event) }
        }
    }
    var onFirstInstrumentVideo: ((UUID) -> Void)?
    private var instrumentStartupID: UUID?
    private var lastInstrumentVideoAt: TimeInterval?
    private var quietRecoveryAfter: TimeInterval = 0
    private var instrumentMonitor: InstrumentLinkMonitor?
    private var instrumentTimer: DispatchSourceTimer?
    private var instrumentKind: ReconnectingInstrument?
    private var instrumentAddress = ""
    private var instrumentVideoStale = false
    var onNinebotState: ((String) -> Void)?
    var onMotorcycleState: ((String) -> Void)?
    private let motorcycle = MotorcycleOutput(name: "motorcycle")
    private let kove24 = KoveOutput()
    private let kove800XEY = Kove800XEYOutput()
    private let koveVideoSource = KoveVideoSourceLease()
    private let motorcyclePXC = CfmotoOutput(name: "motorcycle-pxc")
    private let cfmoto5 = CfmotoOutput(name: "cfmoto5")
    private let cfmoto62 = CfmotoOutput(name: "cfmoto62")
    var onCfmotoState: ((String) -> Void)?
    private let eylink = EylinkOutput()
    var onEylinkState: ((String) -> Void)?
    private let tailing = TailingOutput()
    private let tailingSeven = TailingSevenOutput()
    var onTailingState: ((String) -> Void)?
    private let yadea = YadeaOutput()
    var onYadeaState: ((String) -> Void)?
    var onYadeaDisplay: ((YadeaDisplay) -> Void)?
    private let zxmoto = ZxMotoOutput()
    var onZxMotoState: ((String) -> Void)?
    private lazy var carLinkVehicle = CarLinkVehicle(queue: queue)
    enum VehicleEvent {
        case authenticated, failure(String), status(String), pairing(CarLinkDirect.PairingRequest, UUID), endPairing
    }
    var onVehicleEvent: ((VehicleEvent) -> Void)?
    private var vehicleEvents: ((VehicleEvent) -> Void)?
    private lazy var carLinkDirect = CarLinkDirect(queue: queue)
    private lazy var carLink = CarLinkRelay(queue: queue)
    var onCarLifeState: ((String) -> Void)?
    var onCarLinkState: ((String) -> Void)?
    var onCarLinkPairing: ((CarLinkDirect.PairingRequest, UUID) -> Void)?
    var onCarLinkPairingEnded: (() -> Void)?
    /// Main thread: the primary browser's screen changed.
    var onBrowserDisplay: ((BrowserDisplay?, UUID?) -> Void)?
    /// Main thread: a browser keeps hitching.
    var onStaleBrowserSource: (() -> Void)?
    var onBrowserStruggling: ((String, String) -> Void)?
    /// Main thread: the CarPlay car button was tapped (requestUI).
    var onCarUIRequested: (() -> Void)?
    // NetService must be published/stopped on a thread with a run loop (main).
    private var discoveryService: NetService?
    var onLog: ((String) -> Void)?
    var onListening: ((UInt16, ReceiverConfiguration) -> Void)?
    var onStartupMilestone: ((CarPlayMediaSession.StartupMilestone) -> Void)?
    var onControlVerified: (() -> Void)?
    var onVideo: ((Data, VideoCodec) -> Void)?
    var onProjectionVideoReady: (() -> Void)?
    var onFirstBrowserVideo: (() -> Void)?
    private var receivedBrowserVideo = false
    var onAirPlayReady: ((UUID) -> Void)?
    var onHTTPPort: ((UInt16?) -> Void)?
    var onVideoOutputState: ((String) -> Void)?
    enum Failure { case defunctListener, other }
    var onFailure: ((Failure) -> Void)?
    var onInstrumentRecoveryExpired: ((ReconnectingInstrument) -> Void)?

    /// BMS updates are serialized with output startup; CoreGraphics images are
    /// immutable and reused by the instrument encoder until the next update.
    private let declaredJPEG = DeclaredJPEGOutput()

    func setBMSOverlay(_ image: CGImage?, configuration: ANTBMSCardConfiguration) {
        queue.async { [weak self] in
            guard let self else { return }
            self.videoOutput.updateMapCard(image, configuration: configuration)
            self.declaredJPEG.setBMSOverlay(image, configuration: configuration)
            self.ninebot.setBMSOverlay(image, configuration: configuration)
            self.zeeho.setBMSOverlay(image, configuration: configuration)
            self.zeeho62.setBMSOverlay(image, configuration: configuration)
            self.yadea.setBMSOverlay(image, configuration: configuration)
        }
    }

    func retryYadea() {
        queue.async { [weak self] in
            self?.yadea.retryNow()
        }
    }

    /// 手动重置 ZXMOTO EYLink 链路（设置页「重置 EYLink 连接」按钮）。
    func reconnectEylinkLink() {
        eylink.reconnectNow()
    }

    // All local instrument presets use the same source check. Sample en0 even
    // when the dashboard socket is gone and there is no media session to poll.
    private func monitorInstrument(_ kind: ReconnectingInstrument, address: String, waitForNavigation: Bool) {
        instrumentKind = kind
        instrumentAddress = address
        instrumentMonitor = InstrumentLinkMonitor(address: address)
        let run = generation
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + 1, repeating: 1, leeway: .milliseconds(100))
        timer.setEventHandler { [weak self] in
            guard let self, self.generation == run, self.lastInstrumentVideoAt != nil else { return }
            // BLE-controlled Ninebot sessions must first receive navigation confirmation and RTCP.
            if waitForNavigation && !self.navigationTransportReady { return }
            self.checkInstrumentSource()
        }
        instrumentTimer = timer
        timer.resume()
    }

    #if DEBUG
    private var droppedSourceRun: UUID?
    private var simulatedWiFiUntil: TimeInterval?
    #endif
    private var navigationTransportReady = false

    private func watchVideoAfterReconnect(_ instrument: ReconnectingInstrument, address: String, run: UUID) {
        queue.async { [weak self] in
            guard let self, self.generation == run, self.instrumentKind == instrument,
                  ReceiverConfiguration.wifiIPv4Address() == address else { return }
            self.navigationTransportReady = true
            self.checkInstrumentSource(handshake: true)
        }
    }

    private func checkInstrumentSource(handshake: Bool = false) {
        guard let kind = instrumentKind, let startup = instrumentStartupID, !instrumentVideoStale else { return }
        let now = ProcessInfo.processInfo.systemUptime
        var address = ReceiverConfiguration.wifiIPv4Address()
        #if DEBUG
        // The lab only masks the monitor input. The actual network and receiver
        // remain up, so a failed source restart stays visible to the Mac.
        if let lab = InstrumentLab.current, lab.defunctListener, droppedSourceRun == nil,
           lastInstrumentVideoAt != nil, now - lab.startedAt >= 8 {
            droppedSourceRun = generation
            DispatchQueue.main.async { lab.send("listenerDefunct") }
            fail("模拟监听器失效 -65569", reason: .defunctListener)
            return
        }
        if let lab = InstrumentLab.current, lab.stallSource || lab.stallOnly, droppedSourceRun == nil,
           lastInstrumentVideoAt != nil, now - lab.startedAt >= 8 {
            droppedSourceRun = generation
            simulatedWiFiUntil = lab.stallOnly ? nil : now + 2
            log(lab.stallOnly ? "局域网仪表测试 · 仅停视频，保持网络" : "局域网仪表测试 · 暂停当前会话的视频输入，模拟 Wi-Fi 地址短暂消失")
            DispatchQueue.main.async { lab.send("sourceStall") }
        }
        if droppedSourceRun == generation, let until = simulatedWiFiUntil, now < until { address = nil }
        #endif
        if let current = address, current != instrumentAddress,
           !TailingDiscovery.isOnSameSubnet(localIP: current, peerIP: instrumentAddress) {
            address = nil
        }
        if address == nil { navigationTransportReady = false }
        switch instrumentMonitor?.check(address: address, now: now, lastPicture: lastInstrumentVideoAt,
                                        handshake: handshake, checkSilence: now >= quietRecoveryAfter) {
        case .requestPicture:
            log("\(kind.name)仪表链路检查，请求本机 CarPlay 新画面")
            requestKeyFrameOnQueue(reason: "\(kind.name)回连")
        case .restart:
            if instrumentMonitor?.quietProbe == true { quietRecoveryAfter = now + 120 }
            instrumentVideoStale = true
            log("\(kind.name)仪表请求后本机 CarPlay 仍无新帧")
            let notify = onStaleInstrumentSource
            DispatchQueue.main.async { notify?(kind, startup) }
        default: break
        }
    }

    func discardZeehoRenderCaches() {
        queue.async { [weak self] in self?.zeeho.discardRenderCaches() }
    }

    func requestHondaMirrorPage(completion: @escaping (Bool) -> Void) {
        queue.async { [weak self] in
            self?.motorcyclePXC.requestMirrorPage { sent in
                DispatchQueue.main.async { completion(sent) }
            }
        }
    }

    func ninebotNavigationConfirmed() {
        queue.async { [weak self] in self?.ninebot.navigationConfirmed() }
    }

    func start(configuration: ReceiverConfiguration, identity: AccessoryIdentity?, advertise: Bool = true,
               preferredViewer: UUID? = nil, requestNinebotNavigation: (() -> Void)? = nil,
               instrument: ReconnectingInstrument? = nil, instrumentStartupID: UUID? = nil) {
        let listening = onListening
        let events = onVehicleEvent
        queue.async { [weak self] in
            guard let self else { return }
            self.stopOnQueue()
            if let instrument, let instrumentStartupID {
                self.instrumentStartupID = instrumentStartupID
                self.monitorInstrument(instrument, address: configuration.address,
                                       waitForNavigation: instrument == .ninebot && requestNinebotNavigation != nil)
            }
            self.vehicleEvents = events
            let run = self.generation
            let begin: (ReceiverConfiguration) -> Void = { [weak self] configuration in
                guard let self, self.generation == run else { return }
                self.startPrepared(configuration: configuration, identity: identity, advertise: advertise,
                                   preferredViewer: preferredViewer, requestNinebotNavigation: requestNinebotNavigation,
                                   listening: { listening?($0, configuration) })
            }
            if let preset = configuration.declaredProtocolOutput, preset.engine == .declaredJPEGV1 {
                // Reuse this connection for video. A second handshake can evict the first session.
                let resolved: (DeclaredJPEGProtocol.Display?) -> Void = { [weak self] display in
                    self?.queue.async { [weak self] in
                        guard let self, self.generation == run else { return }
                        let canvas = preset.resolveCanvas(display)
                        var live = configuration
                        live.width = canvas.width
                        live.height = canvas.height
                        self.log("预设画布 · \(display == nil ? "握手失败，回退" : "已协商") · \(canvas.width)×\(canvas.height)")
                        begin(live)
                    }
                }
                self.declaredJPEG.start(local: configuration.address, preset: preset,
                    state: { [weak self] message in
                        self?.log(message)
                        self?.onTailingState?(message)
                    },
                    keyframe: { [weak self] in self?.requestKeyFrame(reason: CWL("自定义仪表协议")) },
                    negotiated: preset.negotiatesCanvas ? resolved : nil)
                if preset.negotiatesCanvas { return }
            }
            begin(configuration)
        }
    }

    private var dashboard: ProjectionDashboard?

    func updateDashboardSpeed(_ speed: DashboardSpeed?, denied: Bool) {
        queue.async { [weak self] in self?.dashboard?.update(speed, denied: denied) }
    }

    private func noteInstrumentFrame(_ keyframe: Bool) {
        if let startup = self.instrumentStartupID {
            if self.lastInstrumentVideoAt != nil || keyframe {
                if self.lastInstrumentVideoAt == nil || self.instrumentVideoStale {
                    self.instrumentVideoStale = false
                    DispatchQueue.main.async { [weak self] in self?.onFirstInstrumentVideo?(startup) }
                }
                self.lastInstrumentVideoAt = ProcessInfo.processInfo.systemUptime
            }
        }
    }

    private func forwardFrame(_ configuration: ReceiverConfiguration, _ data: Data,
                              _ codec: VideoCodec, _ keyframe: Bool, allowKove: Bool) {
        if configuration.zeehoAddress != nil {
            if configuration.zeehoProfile == .zeeho62 { self.zeeho62.append(data, codec: codec, keyframe: keyframe) }
            else { self.zeeho.append(data, codec: codec, keyframe: keyframe) }
        }
        if configuration.ninebotAddress != nil { self.ninebot.append(data, codec: codec, keyframe: keyframe) }
        if let profile = configuration.motorcycleProfile {
            if profile.transport == .kove800XEY { self.kove800XEY.append(data, codec: codec, keyframe: keyframe) }
            else if profile.transport == .kove24 { self.kove24.append(data, codec: codec, keyframe: keyframe) }
            else if profile.transport == .easyConn { self.motorcyclePXC.append(data, codec: codec, keyframe: keyframe) }
            else if profile.transport != .kove450RRH264 || allowKove {
                self.motorcycle.append(data, codec: codec, keyframe: keyframe)
            }
        }
        if let cfmoto = configuration.cfmotoProfile {
            let output = cfmoto == .sixInch ? self.cfmoto62 : self.cfmoto5
            output.append(data, codec: codec, keyframe: keyframe)
        }
        if configuration.eylinkProfile != nil {
            self.eylink.append(data, codec: codec, keyframe: keyframe)
        }
        if configuration.tailingAddress != nil { self.tailing.append(data, codec: codec) }
        if configuration.yadeaAddress != nil { self.yadea.append(data, codec: codec, keyframe: keyframe) }
        if configuration.declaredProtocolOutput?.engine == .declaredJPEGV1 {
            self.declaredJPEG.append(data, codec: codec, keyframe: keyframe)
        }
        if configuration.tailingSevenAddress != nil { self.tailingSeven.append(data, codec: codec) }
        if configuration.zxmotoAddress != nil { self.zxmoto.append(data, codec: codec, keyframe: keyframe) }
        if configuration.carLifeEnabled { self.carLife.append(data, codec: codec) }
        if configuration.carLinkVehiclePort != nil { self.carLinkVehicle.append(data, codec: codec) }
        else if configuration.carLinkHeadUnitAddress != nil { self.carLinkDirect.append(data, codec: codec) }
        if configuration.carLinkRelayAddress != nil { self.carLink.append(data, codec: codec) }
    }

    private func startDashboard(_ config: ReceiverConfiguration) throws {
        let run = generation
        let layout = config.dashboardLayout
        guard !layout.panel.isEmpty else { throw ConfigurationError(CWL("可用区域太小，请减小边距或选择全屏模式。")) }
        log("投屏模式 \(config.projectionStyle) · CarPlay \(layout.carPlay) · 仪表 \(layout.panel)")
        let ready = onProjectionVideoReady
        var first = true
        dashboard = try ProjectionDashboard(width: config.width, height: config.height, layout: layout,
            style: config.projectionStyle, request: { [weak self] in self?.requestKeyFrame(reason: "仪表解码") },
            log: { [weak self] message in self?.queue.async { [weak self] in self?.log(message) } }) { [weak self] frame in
            self?.queue.async { [weak self] in
                guard let self, self.generation == run else { return }
                if config.projectionStyle.standalone {
                    self.noteInstrumentFrame(frame.isKeyframe)
                    if first && frame.isKeyframe {
                        first = false
                        DispatchQueue.main.async { ready?() }
                    }
                }
                #if DEBUG
                if config.projectionStyle.standalone {
                    InstrumentLab.current?.copySource(frame.data)
                    if InstrumentLab.current?.shouldOmitSourceFrame(key: frame.isKeyframe) == true { return }
                }
                #endif
                self.forwardFrame(config, frame.data, .h264, frame.isKeyframe, allowKove: true)
                if config.videoOutputPort != nil {
                    self.videoOutput.append(frame.data, codec: .h264)
                    if frame.isKeyframe && !self.receivedBrowserVideo {
                        self.receivedBrowserVideo = true
                        DispatchQueue.main.async { [weak self] in self?.onFirstBrowserVideo?() }
                    }
                }
                // The map is output-only. Keep the phone on the touchable primary view.
                guard self.localVideoEnabled, !config.externalMapEnabled else { return }
                if self.localInFlight >= self.maximumLocalInFlight {
                    self.localSkipping = true
                    self.dashboard?.keyframe()
                    return
                }
                if self.localSkipping && !frame.isKeyframe { return }
                self.localSkipping = false
                self.localInFlight += 1
                DispatchQueue.main.async { [weak self] in
                    self?.onVideo?(frame.data, .h264)
                    self?.queue.async { [weak self] in
                        guard let self, self.generation == run else { return }
                        self.localInFlight = max(0, self.localInFlight - 1)
                    }
                }
            }
        }
    }

    private func startPrepared(configuration: ReceiverConfiguration, identity: AccessoryIdentity?,
                               advertise: Bool, preferredViewer: UUID?, requestNinebotNavigation: (() -> Void)?,
                               listening: @escaping (UInt16) -> Void) {
        do {
            self.usesKoveVideoLifecycle = configuration.motorcycleProfile?.transport == .kove450RRH264
            self.videoOutput.onLog = { [weak self] in self?.log($0) }
            self.videoOutput.onAirPlayReady = { [weak self] id in
                DispatchQueue.main.async { [weak self] in self?.onAirPlayReady?(id) }
            }
            self.videoOutput.onHTTPPort = self.onHTTPPort
            self.videoOutput.onState = { [weak self] in self?.onVideoOutputState?($0) }
            self.videoOutput.onKeyframeRequest = { [weak self] reason in
                self?.queue.async { [weak self] in
                    guard let self else { return }
                    if let media = self.activeMedia, media.browserScreens?.showingMap == true {
                        self.dashboard?.keyframe()
                        media.requestMapKeyFrame()
                    } else { self.requestKeyFrameOnQueue(reason: reason) }
                }
            }
            self.displaySize = (configuration.width, configuration.height)
            self.videoOutput.onTouches = { [weak self] source, points in
                if !configuration.externalMapEnabled { self?.touches(source: source, points) }
            }
            self.videoOutput.onControl = { [weak self] in self?.press($0) }
            self.videoOutput.onDisplay = { [weak self] display, viewerID in
                DispatchQueue.main.async { self?.onBrowserDisplay?(display, viewerID) }
            }
            let browserSourceRun = self.generation
            self.videoOutput.onStaleBrowserSource = { [weak self] in
                self?.queue.async { [weak self] in
                    guard let self, self.generation == browserSourceRun,
                          !self.sessions.values.contains(where: { $0.media?.hasEventChannel == true }) else { return }
                    DispatchQueue.main.async { self.onStaleBrowserSource?() }
                }
            }
            self.videoOutput.onStruggling = { [weak self] peer, reason in DispatchQueue.main.async { self?.onBrowserStruggling?(peer, reason) } }
            if let target = configuration.zeehoAddress {
                let phone = configuration.tailingPhoneInfo ?? TailingPhoneInfo(package: Bundle.main.bundleIdentifier ?? "CarWithin",
                    versionCode: Int(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "0") ?? 0,
                    model: "iPhone", systemVersion: ProcessInfo.processInfo.operatingSystemVersionString,
                    width: configuration.width, height: configuration.height, rotation: 1)
                if configuration.zeehoProfile == .zeeho62 {
                    let run = self.generation
                    let legacyPhone = Zeeho62Legacy.TailingPhoneInfo(package: phone.package, versionCode: phone.versionCode,
                        model: phone.model, systemVersion: phone.systemVersion, width: phone.width, height: phone.height, rotation: phone.rotation)
                    self.zeeho62.start(localAddress: configuration.address,
                        targetAddress: configuration.zeehoAutomaticAddress ? "" : target, phone: legacyPhone,
                        onState: { [weak self] in self?.onZeehoState?($0) },
                        onLog: { [weak self] in self?.log($0) },
                        requestKeyframe: { [weak self] in self?.requestKeyFrame(reason: "极核 6.2 寸解码恢复") },
                        onReconnected: { [weak self] address in self?.watchVideoAfterReconnect(.zeeho62, address: address, run: run) },
                        onGiveUp: { [weak self] in self?.expireInstrumentRecovery(.zeeho62, run: run) })
                } else {
                    self.startZeeho(configuration: configuration, target: target, phone: phone)
                }
            }
            if let profile = configuration.cfmotoProfile,
               let target = configuration.cfmotoAddress.flatMap({ $0.isEmpty ? nil : $0 })
                   ?? PxcConnection.gateway(for: configuration.address) {
                let run = self.generation
                let output = profile == .sixInch ? self.cfmoto62 : self.cfmoto5
                let phone = configuration.tailingPhoneInfo ?? TailingPhoneInfo(package: Bundle.main.bundleIdentifier ?? "CarWithin",
                    versionCode: Int(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "0") ?? 0,
                    model: "iPhone", systemVersion: ProcessInfo.processInfo.operatingSystemVersionString,
                    width: configuration.width, height: configuration.height, rotation: 1)
                output.start(localAddress: configuration.address, targetAddress: target, phone: phone, profile: profile,
                             onState: { [weak self] in self?.onCfmotoState?($0) },
                             onLog: { [weak self] in self?.log($0) },
                             requestKeyframe: { [weak self] in self?.requestKeyFrame(reason: "春风解码恢复") },
                             onGiveUp: { [weak self] in self?.expireInstrumentRecovery(.cfmoto, run: run) },
                             onReconnected: { [weak self] address in self?.watchVideoAfterReconnect(.cfmoto, address: address, run: run) },
                             onTouch: { [weak self] in self?.handleInstrumentTouch($0, run: run) },
                             instrumentTouchEnabled: configuration.instrumentTouchEnabled, progress: self.instrumentProgress())
            }
            if let profile = configuration.motorcycleProfile {
                let address = configuration.motorcycleAddress ?? ""
                let state: (String) -> Void = { [weak self] in self?.onMotorcycleState?($0) }
                let log: (String) -> Void = { [weak self] in self?.log($0) }
                let keyframe: () -> Void = { [weak self] in self?.requestKeyFrame(reason: "摩托车仪表解码恢复") }
                if profile.transport == .kove800XEY {
                    self.kove800XEY.start(targetAddress: address.isEmpty ? profile.defaultAddress : address,
                                          width: profile.width, height: profile.height, onState: state, onLog: log, requestKeyframe: keyframe)
                } else if profile.transport == .kove24 {
                    self.kove24.start(localAddress: configuration.address, profile: .travel24,
                        onState: state, onLog: log, onControl: { [weak self] control in
                            self?.queue.async { [weak self] in self?.press(control) }
                        }, requestKeyframe: keyframe)
                } else if profile.transport == .easyConn {
                    let phone = configuration.tailingPhoneInfo ?? TailingPhoneInfo(package: Bundle.main.bundleIdentifier ?? "CarWithin",
                        versionCode: Int(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "0") ?? 0,
                        model: "iPhone", systemVersion: ProcessInfo.processInfo.operatingSystemVersionString,
                        width: configuration.width, height: configuration.height, rotation: 1)
                    let generation = self.generation
                    let onGiveUp: (() -> Void)?
                    if profile == .ns150la || profile.pxcProfile.pxcVariant == .easyConnLegacy {
                        onGiveUp = { [weak self] in
                            self?.queue.async { [weak self] in
                                guard let self, self.generation == generation else { return }
                                self.fail(profile.pxcProfile.pxcVariant == .easyConnLegacy
                                    ? "\(profile.title) 未能建立或恢复仪表视频连接，已停止 CarPlay，请查看前面的日志"
                                    : "NS150LA 仪表持续连接失败超过 3 分钟，已停止 CarPlay")
                            }
                        }
                    } else if profile.usesCfmotoCRCP {
                        onGiveUp = { [weak self] in
                            self?.queue.async { [weak self] in
                                guard let self, self.generation == generation else { return }
                                self.fail("\(profile.title)仪表持续连接失败超过 3 分钟，已停止 CarPlay")
                            }
                        }
                    } else {
                        onGiveUp = nil
                    }
                    let kind = self.instrumentKind
                    let onReconnected: (String) -> Void = { [weak self] address in
                        if let kind { self?.watchVideoAfterReconnect(kind, address: address, run: generation) }
                    }
                    let onNegotiatedCanvas: ((PxcConnection.MediaSize) -> Void)?
                    if profile.motoplayInitialCanvas != nil {
                        onNegotiatedCanvas = { [weak self] size in
                            self?.queue.async { [weak self] in
                                guard let self, self.generation == generation else { return }
                                #if DEBUG
                                if InstrumentLab.current == nil { profile.rememberMotoplayCanvas(width: size.width, height: size.height, ssid: configuration.ssid) }
                                #else
                                profile.rememberMotoplayCanvas(width: size.width, height: size.height, ssid: configuration.ssid)
                                #endif
                            }
                        }
                    } else {
                        onNegotiatedCanvas = nil
                    }
                    self.motorcyclePXC.start(localAddress: configuration.address, targetAddress: address, phone: phone,
                        profile: profile.pxcProfile, onState: state, onLog: log, requestKeyframe: keyframe,
                        onGiveUp: onGiveUp, onReconnected: onReconnected, onNegotiatedCanvas: onNegotiatedCanvas,
                        onTouch: { [weak self] in self?.handleInstrumentTouch($0, run: generation) },
                        instrumentTouchEnabled: configuration.instrumentTouchEnabled, progress: self.instrumentProgress())
                } else if profile.transport == .kove450RRH264 {
                    // Connect this push sender only when an authenticated video source exists.
                    let token = self.koveVideoSource.currentRevision
                    DispatchQueue.main.async { [weak self] in
                        guard let self, self.koveVideoSource.isCurrent(token) else { return }
                        self.onMotorcycleState?(CWL("等待 CarPlay 视频源连接…"))
                    }
                } else {
                    let target = address.isEmpty ? (PxcConnection.gateway(for: configuration.address) ?? profile.defaultAddress) : address
                    self.startMotorcycle(configuration: configuration, target: target, profile: profile,
                                         state: state, log: log, keyframe: keyframe)
                }
            }
            if let profile = configuration.eylinkProfile {
                // 仪表 IP 默认取手机所在网段的网关（.1）：ZXMOTO 仪表热点常见 192.168.43.x，
                // 部分车机为 192.168.21.x。
                let target = configuration.eylinkAddress.flatMap({ $0.isEmpty ? nil : $0 })
                    ?? PxcConnection.gateway(for: configuration.address) ?? "192.168.43.1"
                let run = self.generation
                self.eylink.start(localAddress: configuration.address, targetAddress: target, profile: profile,
                                  onState: { [weak self] in self?.onEylinkState?($0) },
                                  onLog: { [weak self] in self?.log($0) },
                                  requestKeyframe: { [weak self] in self?.requestKeyFrame(reason: "ZXMOTO 解码恢复") },
                                  onReconnected: { [weak self] in
                                      self?.watchVideoAfterReconnect(.other, address: configuration.address, run: run)
                                  })
            }
            if let target = configuration.ninebotAddress {
                let run = self.generation
                self.ninebot.start(localAddress: configuration.address, targetAddress: target, mode: configuration.ninebotMode,
                    onState: { [weak self] in self?.onNinebotState?($0) },
                    onLog: { [weak self] in self?.log($0) },
                    requestKeyframe: { [weak self] in self?.requestKeyFrame(reason: CWL("九号解码恢复")) },
                    currentWiFiAddress: ReceiverConfiguration.wifiIPv4Address,
                    waitsForNavigationAfterLoss: requestNinebotNavigation != nil,
                    requestNavigation: {
                        DispatchQueue.main.async { requestNinebotNavigation?() }
                    },
                    onTransportRecovered: { [weak self] address in self?.watchVideoAfterReconnect(.ninebot, address: address, run: run) })
            }
            if let target = configuration.tailingSevenAddress {
                self.tailingSeven.start(local: configuration.address, instrument: target, state: { [weak self] message in
                    DispatchQueue.main.async { [weak self] in self?.onTailingState?(message) }
                }, log: { [weak self] in self?.log($0) },
                requestKeyframe: { [weak self] in self?.requestKeyFrame(reason: "台铃 7 寸视频连接") })
            }
            if let target = configuration.tailingAddress {
                self.tailing.onLog = { [weak self] in self?.log($0) }
                self.tailing.onState = { [weak self] in self?.onTailingState?($0) }
                self.tailing.onKeyframeRequest = { [weak self] in self?.requestKeyFrame(reason: CWL("台铃解码恢复")) }
                let phone = configuration.tailingPhoneInfo ?? TailingPhoneInfo(package: Bundle.main.bundleIdentifier ?? "CarWithin",
                    versionCode: Int(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "0") ?? 0,
                    model: "iPhone", systemVersion: ProcessInfo.processInfo.operatingSystemVersionString,
                    width: configuration.width, height: configuration.height, rotation: 1)
                self.tailing.start(localAddress: configuration.address, targetAddress: target, phone: phone)
            }
            if let target = configuration.zxmotoAddress, !target.isEmpty {
                self.zxmoto.start(localAddress: configuration.address, targetAddress: target,
                    port: configuration.zxmotoPort, sourceWidth: configuration.width,
                    sourceHeight: configuration.height,
                    onState: { [weak self] in self?.onZxMotoState?($0) },
                    onLog: { [weak self] in self?.log($0) },
                    requestKeyframe: { [weak self] in self?.requestKeyFrame(reason: CWL("ZxMoto 解码恢复")) })
            }
            if let configuredTarget = configuration.yadeaAddress {
                let trimmed = configuredTarget.trimmingCharacters(in: .whitespacesAndNewlines)
                let fallbackLocal = configuration.address
                let endpointProvider: () -> (local: String, target: String) = {
                    let all = ReceiverConfiguration.localIPv4Addresses()
                    if !trimmed.isEmpty {
                        let targetGateway = PxcConnection.gateway(for: trimmed)
                        let local = all.first(where: { PxcConnection.gateway(for: $0) == targetGateway })
                            ?? ReceiverConfiguration.wifiIPv4Address()
                            ?? fallbackLocal
                        return (local, trimmed)
                    }
                    let local = ReceiverConfiguration.wifiIPv4Address() ?? fallbackLocal
                    let target = PxcConnection.gateway(for: local) ?? YadeaProtocol.defaultAddress
                    return (local, target)
                }
                let initial = endpointProvider()
                self.yadea.start(localAddress: initial.local, targetAddress: initial.target,
                    controlPort: configuration.yadeaControlPort, videoPort: configuration.yadeaVideoPort,
                    endpointProvider: endpointProvider,
                    onState: { [weak self] in self?.onYadeaState?($0) },
                    onLog: { [weak self] in self?.log($0) },
                    onDisplay: { [weak self] in self?.onYadeaDisplay?($0) },
                    requestKeyframe: { [weak self] in self?.requestKeyFrame(reason: CWL("雅迪解码恢复")) })
            }
            if configuration.carLifeEnabled {
                self.carLife.onLog = { [weak self] in self?.log($0) }
                self.carLife.onState = { [weak self] in self?.onCarLifeState?($0) }
                self.carLife.onTouches = { [weak self] in self?.touches(source: "carlife", $0) }
                self.carLife.onControl = { [weak self] in self?.press($0) }
                self.carLife.onKeyframeRequest = { [weak self] in self?.requestKeyFrame(reason: $0) }
                self.carLife.start(targetAddress: configuration.carLifeAddress, width: configuration.width,
                                   height: configuration.height, fps: configuration.maxFPS)
            }
            if let port = configuration.carLinkVehiclePort, let address = configuration.carLinkHeadUnitAddress {
                let run = self.generation
                let events = self.vehicleEvents
                func notify(_ event: VehicleEvent) {
                    DispatchQueue.main.async { events?(event) }
                }
                self.carLinkVehicle.onState = { notify(.status($0)) }
                self.carLinkVehicle.onFailure = { notify(.failure($0)) }
                self.carLinkVehicle.onAuthenticated = { notify(.authenticated) }
                self.carLinkVehicle.onPairing = { request, id in
                    notify(.pairing(request == .pin ? .pin : .replace, id))
                }
                self.carLinkVehicle.onPairingEnded = { notify(.endPairing) }
                self.carLinkVehicle.onDiagnostic = { [weak self] in self?.log($0) }
                self.carLinkVehicle.onTouches = { [weak self] in self?.touches(source: "carlink-vehicle", $0, run: run) }
                self.carLinkVehicle.onControl = { [weak self] in self?.press($0) }
                self.carLinkVehicle.onKeyframe = { [weak self] in self?.requestKeyFrame(reason: "CarLink") }
                self.carLinkVehicle.start(headUnit: address, localIP: configuration.address, fps: configuration.maxFPS, authPort: port)
            } else if let address = configuration.carLinkHeadUnitAddress, let localIP = ReceiverConfiguration.wifiIPv4Address() {
                self.carLinkDirect.onState = { [weak self] status in
                    self?.log(status)
                    DispatchQueue.main.async { [weak self] in self?.onCarLinkState?(status) }
                }
                self.carLinkDirect.onPairing = { [weak self] request, id in
                    DispatchQueue.main.async { [weak self] in self?.onCarLinkPairing?(request, id) }
                }
                self.carLinkDirect.onPairingEnded = { [weak self] in
                    DispatchQueue.main.async { [weak self] in self?.onCarLinkPairingEnded?() }
                }
                self.carLinkDirect.onTouches = { [weak self] in self?.touches(source: "carlink-direct", $0) }
                self.carLinkDirect.onControl = { [weak self] in self?.press($0) }
                self.carLinkDirect.onLog = { [weak self] in self?.log($0) }
                self.carLinkDirect.onKeyframe = { [weak self] in self?.requestKeyFrame(reason: CWL("CarLink 直连")) }
                self.carLinkDirect.start(headUnit: address, localIP: localIP, fps: configuration.maxFPS)
            } else if configuration.carLinkHeadUnitAddress != nil {
                DispatchQueue.main.async { [weak self] in self?.onCarLinkState?(CWL("请先加入 CarLink 车机可访问的 Wi-Fi。")) }
            }
            if let address = configuration.carLinkRelayAddress {
                self.carLink.onState = { [weak self] status in
                    self?.log(status)
                    DispatchQueue.main.async { [weak self] in self?.onCarLinkState?(status) }
                }
                self.carLink.onTouches = { [weak self] in self?.touches(source: "carlink-relay", $0) }
                self.carLink.onControl = { [weak self] in self?.press($0) }
                self.carLink.onKeyframe = { [weak self] in self?.requestKeyFrame(reason: CWL("CarLink 中继")) }
                self.carLink.start(host: address, port: ReceiverConfiguration.carLinkRelayPort, fps: configuration.maxFPS)
            }
            if let port = configuration.videoOutputPort {
                self.videoOutput.start(port: port, securePort: configuration.secureVideoOutputPort,
                                       width: configuration.width, height: configuration.height, fps: configuration.maxFPS,
                                       performance: configuration.browserPerformance, showTouches: configuration.showTouches,
                                       preferredViewer: preferredViewer, browserAudio: configuration.browserAudio, mapEnabled: configuration.externalMapEnabled,
                                       airPlayStreamID: configuration.airPlayStreamID, airPlayAddress: configuration.address)
            }
            if configuration.projectionStyle != .carPlay {
                do { try startDashboard(configuration) }
                catch { fail(error.localizedDescription); return }
                if configuration.projectionStyle.standalone { return }
            }
            guard let identity else { fail(CWL("需要导入 MFi 身份")); return }
            do { self.airPlayIdentity = advertise ? try AirPlayCredentials() : nil }
            catch { self.fail(CWL("AirPlay 身份创建失败：{1}", [String(describing: error.localizedDescription)])); return }
            if configuration.audioEnabled {
                do {
                    for bits: UInt64 in [0x10000000, 0x20000000, 0x40000000] {
                        let format = try ReceiverAudioFormat(bits: bits)
                        _ = try NativeAudioDecoder(format: format)
                        _ = try NativeOpusEncoder(rate: format.sampleRate)
                    }
                    self.log(CWL("原生 Opus 语音编解码器可用（16/24/48 kHz）"))
                } catch { self.fail(CWL("无线音频编解码器不可用：{1}", [String(describing: error.localizedDescription)])); return }
            }
            self.log(CWL("请求 {1}×{2} @ {3} FPS，{4}；音频{5}", [String(describing: configuration.width), String(describing: configuration.height), String(describing: configuration.maxFPS), String(describing: configuration.videoCodec.displayName), String(describing: configuration.audioEnabled ? CWL("已启用（PCM/AAC/Opus）") : CWL("已关闭"))]))
            self.listen(configuration: configuration, identity: identity, port: configuration.port, onReady: listening)
        }
    }
    private func reportStartupMilestone(_ milestone: CarPlayMediaSession.StartupMilestone) {
        let run = generation
        DispatchQueue.main.async { [weak self] in
            guard let self, self.generation == run else { return }
            self.onStartupMilestone?(milestone)
        }
    }

    private func listen(configuration: ReceiverConfiguration, identity: AccessoryIdentity, port: UInt16?, onReady: ((UInt16) -> Void)?) {
        let generation = self.generation
        do {
            let candidate = try NWListener(using: .tcp, on: port.flatMap(NWEndpoint.Port.init(rawValue:)) ?? .any)
            if let airPlayIdentity {
                let features = CarPlayInfo.features(audio: configuration.audioEnabled)
                let txt: [String: String] = ["deviceid": configuration.deviceID,
                    "features": String(format: "0x%x,0x%x", UInt32(truncatingIfNeeded: features), UInt32(truncatingIfNeeded: features >> 32)),
                    "flags": "0x4", "model": "TDSCarKit1,1", "srcvers": "509.11", "protovers": "1.1",
                    "pi": airPlayIdentity.identifier, "pk": airPlayIdentity.signingKey.publicKey.rawRepresentation.map { String(format: "%02x", $0) }.joined()]
                candidate.service = NWListener.Service(name: configuration.name, type: "_airplay._tcp", txtRecord: NWTXTRecord(txt))
                candidate.serviceRegistrationUpdateHandler = { [weak self] change in self?.log(CWL("Bonjour 注册状态：{1}", [String(describing: change)])) }
            }
            listener = candidate
            candidate.stateUpdateHandler = { [weak self, weak candidate] state in
                guard let self, let candidate, self.generation == generation, self.listener === candidate else { return }
                switch state {
                case .ready:
                    guard let actualPort = candidate.port?.rawValue else { self.fail(CWL("监听器未获得端口")); return }
                    self.log(CWL("原生 RTSP 监听器已在端口 {1} 就绪", [String(describing: actualPort)]))
                    let advertiseDiscovery = self.airPlayIdentity != nil
                    DispatchQueue.main.async { [weak self] in
                        guard let self else { return }
                        if advertiseDiscovery {
                            let service = NetService(domain: "local.", type: ReceiverConfiguration.discoveryType,
                                name: configuration.name, port: Int32(actualPort))
                            service.setTXTRecord(NetService.data(fromTXTRecord: [
                                "app": Data("TDSCarKit".utf8), "deviceid": Data(configuration.deviceID.utf8)]))
                            self.discoveryService?.stop(); self.discoveryService = service; service.publish()
                            self.onLog?(CWL("正在通过 {1} 发布 {2}", [String(describing: ReceiverConfiguration.discoveryType), String(describing: configuration.name)]))
                        }
                        onReady?(actualPort)
                    }
                case .failed(let error):
                    if port != nil, case .posix(.EADDRINUSE) = error {
                        self.log(CWL("端口 {1} 已被占用，正在申请可用端口", [String(describing: port!)]))
                        candidate.cancel(); self.listener = nil
                        self.listen(configuration: configuration, identity: identity, port: nil, onReady: onReady)
                    } else {
                        let reason: Failure
                        if case .dns(-65569) = error { reason = .defunctListener } // kDNSServiceErr_DefunctConnection
                        else { reason = .other }
                        self.fail(CWL("监听器失败：{1}", [error.localizedDescription]), reason: reason)
                    }
                default: break
                }
            }
            candidate.newConnectionHandler = { [weak self, weak candidate] connection in
                guard let self, self.generation == generation, self.listener === candidate,
                      self.connections.count < 8 else { connection.cancel(); return }
                let id = UUID(); self.connections[id] = connection
                let state = SessionState(credentials: self.airPlayIdentity)
                self.sessions[id] = state
                if case .hostPort(let host, _) = connection.endpoint { state.peerAddress = "\(host)" }
                connection.stateUpdateHandler = { [weak self, weak connection] update in
                    guard let self, let connection else { return }
                    guard !self.usesKoveVideoLifecycle || (self.connections[id] === connection && self.sessions[id] === state) else { return }
                    switch update {
                    case .ready:
                        self.log(CWL("收到控制连接"))
                        if (configuration.usesLocalIOS16Compatibility || configuration.retriesLocalSourceAfterWiFiChange || configuration.carLinkVehiclePort != nil),
                           self.generation == generation {
                            self.reportStartupMilestone(.controlTCP)
                        }
                        self.receive(connection, id: id, state: state, configuration: configuration, identity: identity)
                    case .failed, .cancelled:
                        if self.usesKoveVideoLifecycle { self.closeMediaSession(id: id, state: state) }
                        else { state.media?.stop(); self.sessions.removeValue(forKey: id); self.connections.removeValue(forKey: id) }
                    default: break
                    }
                }
                connection.start(queue: self.queue)
            }
            candidate.start(queue: queue)
        } catch let error as NWError {
            if port != nil, case .posix(.EADDRINUSE) = error {
                log(CWL("端口 {1} 已被占用，正在申请可用端口", [String(describing: port!)]))
                listen(configuration: configuration, identity: identity, port: nil, onReady: onReady)
            } else { fail(CWL("无法创建监听器：{1}", [String(describing: error.localizedDescription)])) }
        } catch { fail(CWL("无法创建监听器：{1}", [String(describing: error)])) }
    }
    // Reopen the sender when only the instrument connection dies. The source
    // can remain live and keep the same Wi-Fi address throughout the outage.
    private func startMotorcycle(configuration: ReceiverConfiguration, target: String, profile: MotorcycleProfile,
                                 state: @escaping (String) -> Void, log: @escaping (String) -> Void,
                                 keyframe: @escaping () -> Void) {
        let run = generation
        let progress = instrumentProgress()
        let supportsRetry = [.shouqu, .yunmo, .niu, .erya].contains(profile.transport)
        final class Recovery {
            var hasSent = false
            var interruptedAt: TimeInterval?
            var attempt = 0
        }
        let recovery = Recovery()
        func retry(_ owner: NativeReceiver) {
            let delays: [TimeInterval] = [1.5, 3, 5]
            let delay = delays[recovery.attempt]
            recovery.attempt = min(recovery.attempt + 1, delays.count - 1)
            owner.queue.asyncAfter(deadline: .now() + delay) { [weak owner] in
                guard let owner, owner.generation == run, let since = recovery.interruptedAt else { return }
                guard ProcessInfo.processInfo.systemUptime - since < 180 else {
                    owner.expireInstrumentRecovery(.other, run: run)
                    return
                }
                guard let current = ReceiverConfiguration.wifiIPv4Address(),
                      TailingDiscovery.isOnSameSubnet(localIP: current, peerIP: configuration.address) else {
                    retry(owner)
                    return
                }
                connect(owner, current)
            }
        }
        func connect(_ owner: NativeReceiver, _ address: String) {
            let resuming = recovery.interruptedAt != nil
            owner.motorcycle.start(localAddress: address, targetAddress: target,
                device: configuration.motorcycleBluetoothID, profile: profile,
                eryaVideoPort: configuration.eryaVideoPort, eryaControlPort: configuration.eryaControlPort,
                onState: state, onLog: log, requestKeyframe: keyframe, progress: { [weak owner] event in
                    owner?.queue.async(execute: DispatchWorkItem { [weak owner] in
                        guard let owner, owner.generation == run else { return }
                        progress(event)
                        if event == .sent {
                            recovery.hasSent = true
                            recovery.interruptedAt = nil
                            recovery.attempt = 0
                        } else if event == .negotiated && resuming {
                            owner.requestKeyFrameOnQueue(reason: "仪表重新连接")
                            owner.watchVideoAfterReconnect(.other, address: address, run: run)
                        }
                    })
                }, resuming: resuming, interrupted: { [weak owner] in
                    guard supportsRetry else { return }
                    owner?.queue.async(execute: DispatchWorkItem { [weak owner] in
                        guard let owner, owner.generation == run, recovery.hasSent else { return }
                        if recovery.interruptedAt == nil {
                            recovery.interruptedAt = ProcessInfo.processInfo.systemUptime
                            log("\(profile.title)投屏连接中断，等待仪表重新连接")
                        }
                        retry(owner)
                    })
                })
        }
        connect(self, configuration.address)
    }

    // All attempts and timers belong to the receiver queue. Stop or changing presets
    // invalidates the generation, including callbacks from an old TCP worker.
    private func startZeeho(configuration: ReceiverConfiguration, target: String, phone: TailingPhoneInfo) {
        let run = generation
        final class Recovery {
            var interruptedAt: TimeInterval?
            var attempt = 0
        }
        let recovery = Recovery()
        func retry(_ owner: NativeReceiver) {
            let delays: [TimeInterval] = [1.5, 3, 5]
            let delay = delays[recovery.attempt]
            recovery.attempt = min(recovery.attempt + 1, delays.count - 1)
            owner.queue.asyncAfter(deadline: .now() + delay) { [weak owner] in
                guard let owner, owner.generation == run, let since = recovery.interruptedAt else { return }
                guard ProcessInfo.processInfo.systemUptime - since < 180 else {
                    owner.expireInstrumentRecovery(.zeeho, run: run)
                    return
                }
                guard let current = ReceiverConfiguration.wifiIPv4Address(),
                      TailingDiscovery.isOnSameSubnet(localIP: current, peerIP: configuration.address) else {
                    retry(owner)
                    return
                }
                connect(owner, current)
            }
        }
        func connect(_ owner: NativeReceiver, _ address: String) {
            owner.zeeho.start(localAddress: address,
                targetAddress: configuration.zeehoAutomaticAddress ? "" : target,
                profile: configuration.zeehoProfile, frameRate: configuration.zeehoFrameRate,
                qianjiang: configuration.zeehoQianjiang,
                bitrateOverride: configuration.zeehoBitrate.bitsPerSecond,
                encodeProfile: configuration.zeehoEncodeProfile,
                videoMode: configuration.zeehoVideoMode,
                sourceSize: InstrumentFrameSize(width: configuration.width, height: configuration.height), phone: phone,
                onState: { [weak self = owner] in self?.onZeehoState?($0) },
                onLog: { [weak self = owner] in self?.log($0) },
                onInput: configuration.zeehoHandlebarInput ? { [weak self = owner, token = run] event in
                    self?.handleZeehoInput(event, generation: token)
                } : nil,
                requestKeyframe: { [weak self = owner] in self?.requestKeyFrame(reason: CWL("极核解码恢复")) },
                progress: owner.instrumentProgress(),
                onConnectionChanged: { [weak owner] connected in
                    owner?.queue.async(execute: DispatchWorkItem { [weak owner] in
                        guard let owner, owner.generation == run else { return }
                        if connected {
                            guard recovery.interruptedAt != nil else { return }
                            recovery.interruptedAt = nil
                            recovery.attempt = 0
                            owner.log("极核已重新握手，等待新画面")
                            owner.watchVideoAfterReconnect(.zeeho, address: address, run: run)
                        } else {
                            owner.zeeho.stop()
                            if recovery.interruptedAt == nil {
                                recovery.interruptedAt = ProcessInfo.processInfo.systemUptime
                                owner.log("极核输出中断，等待重新连接仪表")
                            }
                            retry(owner)
                        }
                    })
                })
        }
        connect(self, configuration.address)
    }

    private func expireInstrumentRecovery(_ instrument: ReconnectingInstrument, run: UUID) {
        queue.async { [weak self] in
            guard let self, self.generation == run else { return }
            self.log("\(instrument.name)仪表持续连接失败超过 3 分钟，停止当前投屏")
            self.stopOnQueue()
            DispatchQueue.main.async { [weak self] in self?.onInstrumentRecoveryExpired?(instrument) }
        }
    }

    private func fail(_ message: String, reason: Failure = .other) {
        log(message); stopOnQueue()
        let stopped = generation
        DispatchQueue.main.async { [weak self] in
            guard let self, self.generation == stopped else { return }
            self.onFailure?(reason)
        }
    }
    func replyToCarLinkPairing(_ value: String, request: UUID) {
        queue.async { [weak self] in
            if self?.vehicleEvents != nil { self?.carLinkVehicle.reply(value, to: request) }
            else { self?.carLinkDirect.reply(value, to: request) }
        }
    }

    func stop() { queue.async { [weak self] in self?.stopOnQueue() } }
    private var activeMedia: CarPlayMediaSession? { sessions.values.first(where: { $0.media != nil })?.media }
    private func handleInstrumentTouch(_ points: [InstrumentTouchPoint], run: UUID) {
        let snapshot = points.map { TouchPoint(id: $0.id, x: $0.x, y: $0.y) }
        touches(source: "instrument", snapshot, run: run)
    }

    /// All fingers currently held by `source` (normalized 0…1); an empty list releases them.
    func touches(source: String, _ points: [TouchPoint], run: UUID? = nil) {
        queue.async { [weak self] in
            guard let self, run == nil || self.generation == run, let size = self.displaySize else { return }
            guard source == "local" || self.activeMedia?.browserScreens == nil else { return }
            let filtered = self.dashboard.map { dashboard in
                points.filter { dashboard.layout.acceptsTouch(x: $0.x, y: $0.y, width: size.width, height: size.height) }
            } ?? points
            let report = self.touchSlots.update(source: source, points: filtered)
            guard !report.isEmpty else { return }
            let contacts = report.map { entry in
                CarPlayInfo.TouchContact(slot: entry.slot,
                    x: UInt16(clamping: Int((min(max(entry.x, 0), 1) * Double(max(size.width - 1, 0))).rounded())),
                    y: UInt16(clamping: Int((min(max(entry.y, 0), 1) * Double(max(size.height - 1, 0))).rounded())),
                    down: entry.down)
            }
            self.activeMedia?.touch(contacts)
        }
    }
    private var zeehoConfirmHeld = false

    private func handleZeehoInput(_ event: ZeehoInputEvent, generation: UUID) {
        queue.async { [weak self] in
            guard let self, self.generation == generation, self.activeMedia != nil,
                  case let .button(code, type) = event else { return }
            let confirm = code == ZeehoButtonCode.dpadCenter
            if confirm, type == ZeehoKeyEventType.down {
                self.zeehoConfirmHeld = false
            }
            let control: CarPlayControl
            switch (code, type) {
            case (ZeehoButtonCode.dpadUp, ZeehoKeyEventType.click): control = .knobPrevious
            case (ZeehoButtonCode.dpadDown, ZeehoKeyEventType.click): control = .knobNext
            case (ZeehoButtonCode.dpadCenter, ZeehoKeyEventType.click) where !self.zeehoConfirmHeld:
                control = .select
            case (ZeehoButtonCode.dpadCenter, ZeehoKeyEventType.longPress) where !self.zeehoConfirmHeld:
                self.zeehoConfirmHeld = true
                control = .siri
            default: return
            }
            self.log("极核仪表按键 → " + control.title)
            self.pressOnQueue(control)
        }
    }

    func press(_ control: CarPlayControl) {
        queue.async { [weak self] in self?.pressOnQueue(control) }
    }

    private func pressOnQueue(_ control: CarPlayControl) {
        guard let media = activeMedia else {
            log(CWL("CarPlay 尚未连接，无法发送「{1}」", [control.title]))
            return
        }
        let knobUp = CarPlayInfo.knobReport()
        switch control {
        case .home: media.pressHID(CarPlayInfo.HID.knob, CarPlayInfo.knobReport(home: true), release: knobUp)
        case .back: media.pressHID(CarPlayInfo.HID.knob, CarPlayInfo.knobReport(back: true), release: knobUp)
        case .select: media.pressHID(CarPlayInfo.HID.knob, CarPlayInfo.knobReport(select: true), release: knobUp)
        case .knobPrevious: media.pressHID(CarPlayInfo.HID.knob, CarPlayInfo.knobReport(wheel: -1), release: knobUp)
        case .knobNext: media.pressHID(CarPlayInfo.HID.knob, CarPlayInfo.knobReport(wheel: 1), release: knobUp)
        case .previous: media.pressHID(CarPlayInfo.HID.media, Data([CarPlayInfo.MediaKey.previous.rawValue]), release: Data([0]))
        case .playPause: media.pressHID(CarPlayInfo.HID.media, Data([CarPlayInfo.MediaKey.playPause.rawValue]), release: Data([0]))
        case .next: media.pressHID(CarPlayInfo.HID.media, Data([CarPlayInfo.MediaKey.next.rawValue]), release: Data([0]))
        case .siri: media.requestSiri()
        case .hookSwitch: media.pressHID(CarPlayInfo.HID.telephony, Data([CarPlayInfo.TelephonyKey.hookSwitch.rawValue]), release: Data([0]))
        }
    }
    /// Day/night appearance for CarPlay. Remembered across sessions and sent once the event channel is up.
    func setNightMode(_ night: Bool) {
        queue.async { [weak self] in
            guard let self, self.nightMode != night else { return }
            self.nightMode = night
            self.sessions.values.forEach { $0.media?.setNightMode(night) }
        }
    }
    /// Thread-safe entry for decoders (local display, browser viewers) that need a fresh keyframe.
    func requestKeyFrame(reason: String) {
        queue.async { [weak self] in
            guard let self else { return }
            if let media = self.activeMedia, media.browserScreens?.showingMap == true { media.requestMapKeyFrame() }
            self.requestKeyFrameOnQueue(reason: reason)
        }
    }
    private func requestKeyFrameOnQueue(reason: String) {
        dashboard?.keyframe()
        if dashboard?.style.standalone == true { return }
        let now = DispatchTime.now().uptimeNanoseconds
        switch keyframeSchedule.request(reason: reason, nowNanoseconds: now) {
        case .coalesced:
            return
        case .sendNow:
            sendKeyFrameRequest()
        case let .sendAfter(nanoseconds: delay, requestID: requestID):
            let run = generation
            queue.asyncAfter(deadline: .now() + .nanoseconds(Int(clamping: delay))) { [weak self] in
                guard let self, self.generation == run,
                      self.keyframeSchedule.consumeScheduledThrottle(requestID: requestID) else { return }
                self.sendKeyFrameRequest()
            }
        }
    }
    private func sendKeyFrameRequest(to previous: CarPlayMediaSession? = nil) {
        guard usesKoveVideoLifecycle else { sendLegacyKeyFrameRequest(); return }
        guard keyframeSchedule.isWanted else { return }
        let source = koveVideoSource.currentSource
        let available = sessions.values.compactMap(\.media).filter {
            $0.hasEventChannel && (source == nil || $0.videoSourceID == source)
        }
        // A browser can request an IDR before video SETUP. Prefer a live screen once
        // available; a scheduled retry belongs only to the original RTSP session.
        guard let media = previous ?? available.first(where: \.videoSourceActive) ?? available.first,
              available.contains(where: { $0 === media }),
              let attempt = keyframeSchedule.beginAttempt(nowNanoseconds: DispatchTime.now().uptimeNanoseconds) else { return }
        guard media.requestKeyFrame() else { return }
        if attempt.number == 1 { log(CWL("已请求关键帧（{1}）", [String(describing: keyframeSchedule.reason)])) }
        guard attempt.number < KeyframeRequestSchedule.maximumAttempts else {
            log(CWL("iPhone 未响应关键帧请求（已重试 {1} 次），等待自然关键帧", [String(describing: attempt.number)]))
            keyframeSchedule.abandonAfterMaximumAttempts(); return
        }
        let run = generation, screenID = media.videoSourceID
        queue.asyncAfter(deadline: .now() + 1) { [weak self, weak media] in
            guard let self, let media, media.videoSourceID == screenID,
                  self.generation == run, self.keyframeSchedule.canRetry(requestID: attempt.requestID),
                  self.koveVideoSource.currentSource == source else { return }
            self.sendKeyFrameRequest(to: media)
        }
    }
    private func sendLegacyKeyFrameRequest() {
        guard keyframeSchedule.isWanted else { return }
        guard let media = sessions.values.first(where: { $0.media?.hasEventChannel == true })?.media,
              let attempt = keyframeSchedule.beginAttempt(nowNanoseconds: DispatchTime.now().uptimeNanoseconds) else { return }
        guard media.requestKeyFrame() else { return }
        if attempt.number == 1 { log(CWL("已请求关键帧（{1}）", [String(describing: keyframeSchedule.reason)])) }
        guard attempt.number < KeyframeRequestSchedule.maximumAttempts else {
            log(CWL("iPhone 未响应关键帧请求（已重试 {1} 次），等待自然关键帧", [String(describing: attempt.number)]))
            keyframeSchedule.abandonAfterMaximumAttempts(); return
        }
        // A second recovery signal may have already sent a newer request.
        // Only the latest successful send should schedule the next retry.
        let run = generation
        queue.asyncAfter(deadline: .now() + 1) { [weak self] in
            guard let self, self.generation == run,
                  self.keyframeSchedule.canRetry(requestID: attempt.requestID, sendToken: attempt.sendToken) else { return }
            self.sendLegacyKeyFrameRequest()
        }
    }
    private func keyframeArrived() {
        guard let arrival = keyframeSchedule.arrived(nowNanoseconds: DispatchTime.now().uptimeNanoseconds) else { return }
        log(CWL("关键帧已到达（{1} ms，{2} 次请求）", [String(describing: arrival.elapsedMilliseconds), String(describing: arrival.attempts)]))
    }
    private static func containsRandomAccess(_ accessUnit: Data, codec: VideoCodec) -> Bool {
        (try? AnnexB.units(in: accessUnit))?.contains { codec.isRandomAccess($0) } ?? false
    }
    private func stopOnQueue() {
        dashboard?.stop()
        dashboard = nil
        stopBackgroundVideoMonitor()
        zeehoConfirmHeld = false
        DispatchQueue.main.async { [weak self] in self?.discoveryService?.stop(); self?.discoveryService = nil }
        generation = UUID(); listener?.cancel(); listener = nil
        receivedBrowserVideo = false
        instrumentTimer?.cancel()
        instrumentTimer = nil
        instrumentKind = nil
        instrumentStartupID = nil
        instrumentMonitor = nil
        navigationTransportReady = false
        lastInstrumentVideoAt = nil
        instrumentVideoStale = false
        videoOutput.stop()
        carLife.stop()
        zeeho.stop()
        zeeho62.stop()
        ninebot.stop()
        kove24.stop()
        kove800XEY.stop()
        koveVideoSource.invalidate()
        motorcycle.stop()
        motorcyclePXC.stop()
        cfmoto5.stop()
        cfmoto62.stop()
        eylink.stop()
        tailing.stop()
        tailingSeven.stop()
        yadea.stop()
        declaredJPEG.stop()
        zxmoto.stop()
        carLinkDirect.stop()
        if vehicleEvents != nil { carLinkVehicle.stop(); vehicleEvents = nil }
        carLink.stop()
        #if DEBUG
        diagnosticStarted = ProcessInfo.processInfo.systemUptime
        diagnosticCPU = TailingPerformanceDiagnostics.cpuTime()
        diagnosticFrames = 0; diagnosticBytes = 0; diagnosticPreviousArrival = nil
        diagnosticGap = 0; diagnosticWork = 0; diagnosticMainDelay = 0; diagnosticMainWork = 0
        #endif
        localSkipping = false; localInFlight = 0; keyframeSchedule.reset()
        touchSlots.reset()
        for connection in connections.values { connection.cancel() }
        connections.removeAll()
        sessions.values.forEach { $0.media?.stop() }; sessions.removeAll()
    }
    private final class SessionState {
        let verifiedStreams = CarPlayMediaSession.VerifiedMediaStreams()
        var parser = RTSPParser()
        var authenticated = false
        var setup: PairSetup?
        var verify: PairVerify?
        var cipher: ControlCipher?
        var media: CarPlayMediaSession?
        var peerAddress = ""
        init(credentials: AirPlayCredentials?) {
            if let credentials {
                setup = PairSetup(identifier: credentials.identifier, signingKey: credentials.signingKey) {
                    try credentials.saveController($0, key: $1)
                }
                verify = PairVerify(identifier: credentials.identifier, signingKey: credentials.signingKey) {
                    try? credentials.controller($0)
                }
            }
        }
    }
    private func receive(_ connection: NWConnection, id: UUID, state: SessionState,
                         configuration: ReceiverConfiguration, identity: AccessoryIdentity) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 32768) { [weak self] data, _, complete, error in
            guard let self, self.connections[id] != nil else { return }
            guard !self.usesKoveVideoLifecycle || (self.connections[id] === connection && self.sessions[id] === state) else { return }
            do {
                if let data, !data.isEmpty {
                    var input = data
                    while true {
                        let plaintext = try state.cipher?.receive(input) ?? input
                        guard let request = try state.parser.append(plaintext, maximumRequests: 1).first else { break }
                        self.log(CWL("{1} {2} [{3} 字节]", [String(describing: request.method), String(describing: request.target.prefix(100)), String(describing: request.body.count)]))
                        let response = try self.respond(request, state: state, configuration: configuration, identity: identity)
                        let encoded = response.encoded(for: request)
                        let wire = try state.cipher?.encrypt(encoded) ?? encoded
                        connection.send(content: wire, completion: .contentProcessed { [weak self] error in
                            if let error { self?.log(CWL("控制通道写入失败：{1}", [String(describing: error.localizedDescription)])); connection.cancel() }
                        })
                        input = Data()
                        if state.cipher == nil, let keys = state.verify?.keys {
                            // M4 is plaintext. Only subsequent bytes use the negotiated record keys.
                            state.cipher = ControlCipher(readKey: keys.read, writeKey: keys.write)
                            input = state.parser.takeBufferedData()
                            self.log(CWL("Pair-Verify 已通过，已启用加密控制"))
                            let run = self.generation
                            DispatchQueue.main.async { [weak self] in
                                guard let self, self.generation == run else { return }
                                self.onControlVerified?()
                            }
                        }
                    }
                }
                if complete || error != nil {
                    self.finishReceive(connection, id: id, state: state)
                }
                else { self.receive(connection, id: id, state: state, configuration: configuration, identity: identity) }
            } catch {
                self.log(CWL("控制连接被拒绝：{1}", [String(describing: error)]))
                self.finishReceive(connection, id: id, state: state)
            }
        }
    }
    private func finishReceive(_ connection: NWConnection, id: UUID, state: SessionState) {
        if usesKoveVideoLifecycle { closeMediaSession(id: id, state: state); connection.cancel() }
        else { connection.cancel(); connections.removeValue(forKey: id) }
    }
    private func closeMediaSession(id: UUID, state: SessionState) {
        // Stop on the actual terminal receive event, even if NWConnection's later
        // state callback no longer has a live weak connection reference.
        guard sessions[id] === state else { return }
        state.media?.stop(); state.media = nil
        sessions.removeValue(forKey: id); connections.removeValue(forKey: id)
    }
    private func respond(_ request: RTSPRequest, state: SessionState, configuration: ReceiverConfiguration,
                         identity: AccessoryIdentity) throws -> RTSPResponse {
        switch (request.method, request.target.components(separatedBy: "?")[0]) {
        case ("OPTIONS", _): return RTSPResponse()
        case ("SETUP", _):
            guard state.cipher != nil, state.authenticated, let secret = state.verify?.mediaSecret else {
                throw ProtocolError.malformed(CWL("在配件会话通过验证前收到 SETUP"))
            }
            if state.media == nil {
                let media = CarPlayMediaSession(queue: queue, secret: secret, peerAddress: state.peerAddress,
                                                audioEnabled: configuration.audioEnabled, hevc: configuration.videoCodec == .h265,
                                                verifiedStreams: (usesKoveVideoLifecycle || configuration.externalMapEnabled) ? state.verifiedStreams : nil,
                                                tracksOpeningPicture: configuration.ninebotAddress != nil || configuration.usesLocalIOS16Compatibility,
                                                useUptimeClock: configuration.usesLocalIOS16Compatibility)
                let project: (Data, VideoCodec, Bool) -> Void = { [weak self, weak media] data, codec, keyframe in
                    guard let self, let media else { return }
                    let isMap = media.browserScreens?.showingMap == true
                    #if DEBUG
                    if self.droppedSourceRun == self.generation { return }
                    InstrumentLab.current?.copySource(data)
                    if InstrumentLab.current?.shouldOmitSourceFrame(key: keyframe) == true { return }
                    #endif
                    if media.projectedVideo.received(map: isMap, now: ProcessInfo.processInfo.systemUptime) {
                        self.log("后台外接视频源 \(isMap ? 111 : 110) 再次收到帧")
                    }
                    self.noteInstrumentFrame(keyframe)
                    let allowKove = configuration.motorcycleProfile?.transport != .kove450RRH264 || self.koveVideoSource.accepts(media.videoSourceID)
                    if let dashboard = self.dashboard {
                        if allowKove { dashboard.append(data, keyframe: keyframe, map: isMap) }
                    } else {
                        self.forwardFrame(configuration, data, codec, keyframe, allowKove: allowKove)
                    }

                }
                if configuration.externalMapEnabled {
                    log("外接副屏已启用，等待 111，暂用主屏")
                    media.onResumeBrowserMain = { [weak self, weak media, weak state] in
                        guard let media, state?.media === media else { return }
                        self?.requestKeyFrameOnQueue(reason: "副屏切回主屏")
                    }
                    media.browserScreens = BrowserScreenRouter { [weak self, weak media, weak state] data, codec, map, changed in
                        guard let self, let media, state?.media === media else { return }
                        if changed {
                            self.log(map ? "外接画面切换到副屏地图" : "外接画面切换到主屏")
                            if configuration.videoOutputPort != nil { self.videoOutput.switchBrowserScreen(codec: codec, map: map) }
                        }
                        project(data, codec, changed || Self.containsRandomAccess(data, codec: codec))
                        guard self.dashboard == nil, configuration.videoOutputPort != nil else { return }
                        self.videoOutput.append(data, codec: codec)
                        if !self.receivedBrowserVideo {
                            self.receivedBrowserVideo = true
                            DispatchQueue.main.async { [weak self] in self?.onFirstBrowserVideo?() }
                        }
                    }
                }
                if configuration.usesLocalIOS16Compatibility {
                    media.onStartupMilestone = { [weak self, weak media, weak state, run = generation] milestone in
                        guard let self, let media, self.generation == run, state?.media === media else { return }
                        self.reportStartupMilestone(milestone)
                    }
                }
                media.onLog = { [weak self] in self?.log($0) }
                if configuration.motorcycleProfile?.transport == .kove450RRH264 {
                    let run = generation
                    media.koveMapInputEpoch = { [weak self, weak media] in
                        guard let self, self.generation == run, self.koveVideoSource.accepts(media?.videoSourceID) else { return nil }
                        return self.motorcycle.koveInputEpoch
                    }
                    media.onVideoSourceState = { [weak self, weak media, weak state] source, active in
                        guard let self, let media, let state, self.generation == run, state.media === media else { return }
                        if active {
                            self.keyframeSchedule.reset()
                            let token = self.koveVideoSource.begin(source)
                            let address = configuration.motorcycleAddress ?? ""
                            let target = address.isEmpty ? MotorcycleProfile.kove450RRManIsland2.defaultAddress : address
                            self.motorcycle.start(localAddress: configuration.address, targetAddress: target,
                                device: nil, profile: .kove450RRManIsland2,
                                eryaVideoPort: configuration.eryaVideoPort, eryaControlPort: configuration.eryaControlPort,
                                koveContext: Kove450RRRecovery.context(local: configuration.address,
                                    wifiAddress: ReceiverConfiguration.wifiIPv4Address,
                                    sourceCurrent: { [lease = self.koveVideoSource] in lease.isCurrent(token) }),
                                onState: { [weak self] message in
                                    guard let self, self.koveVideoSource.isCurrent(token) else { return }
                                    self.onMotorcycleState?(message)
                                }, onLog: { [weak self] in self?.log($0) },
                                requestKeyframe: { [weak self, weak media] in
                                    self?.queue.async { [weak self, weak media] in
                                        guard let self, let media, self.koveVideoSource.isCurrent(token),
                                              self.motorcycle.koveInputEpoch != nil else { return }
                                        if media.recoverMapIfSelected() { return }
                                        self.requestKeyFrameOnQueue(reason: "KOVE450RR source recovery")
                                    }
                                })
                        } else if let token = self.koveVideoSource.end(source) {
                            self.keyframeSchedule.reset()
                            self.motorcycle.stop(koveReason: "CarPlay source ended")
                            self.log("KOVE450RR source video ended; closed cluster sockets and discarded cached picture")
                            DispatchQueue.main.async { [weak self] in
                                guard let self, self.koveVideoSource.isCurrent(token) else { return }
                                self.onMotorcycleState?(CWL("CarPlay 视频源已断开，等待重新连接。"))
                            }
                        }
                    }
                }
                if configuration.browserAudio {
                    media.onBrowserAudio = { [weak self] stream, buffer, stamp in
                        self?.videoOutput.appendAudio(buffer, stream: stream, stamp: stamp)
                    }
                }
                if let nightMode { media.setNightMode(nightMode) }
                var reportedProjectionVideo = false
                let projectionVideoReady = onProjectionVideoReady
                media.onVideo = { [weak self, weak media, weak state] data, codec in
                    guard let self, let media, !self.usesKoveVideoLifecycle || state?.media === media else { return }
                    #if DEBUG
                    let diagnosticArrival = ProcessInfo.processInfo.systemUptime
                    defer { self.recordPerformance(arrival: diagnosticArrival, bytes: data.count,
                        work: ProcessInfo.processInfo.systemUptime - diagnosticArrival) }
                    #endif
                    let keyframe = Self.containsRandomAccess(data, codec: codec)
                    if keyframe, !reportedProjectionVideo, let projectionVideoReady {
                        reportedProjectionVideo = true
                        DispatchQueue.main.async { projectionVideoReady() }
                    }
                    if keyframe, self.koveVideoSource.currentSource == nil || self.koveVideoSource.accepts(media.videoSourceID) {
                        self.keyframeArrived()
                    }
                    if let router = media.browserScreens {
                        router.receive(data, codec: codec, map: false)
                    } else if self.dashboard == nil {
                        self.videoOutput.append(data, codec: codec)
                    }
                    if self.dashboard == nil, media.browserScreens == nil, configuration.videoOutputPort != nil, keyframe, !self.receivedBrowserVideo {
                        self.receivedBrowserVideo = true
                        DispatchQueue.main.async { [weak self] in self?.onFirstBrowserVideo?() }
                    }
                    if media.browserScreens == nil { project(data, codec, keyframe) }
                    guard self.localVideoEnabled, self.dashboard == nil || configuration.externalMapEnabled else { return }
                    if self.localSkipping {
                        guard keyframe, self.localInFlight < self.maximumLocalInFlight / 2 else { return }
                        self.localSkipping = false
                    } else if self.localInFlight >= self.maximumLocalInFlight, !keyframe {
                        self.localSkipping = true
                        self.requestKeyFrameOnQueue(reason: CWL("本机显示积压"))
                        return
                    }
                    self.localInFlight += 1
                    DispatchQueue.main.async { [weak self] in
                        #if DEBUG
                        let mainStarted = ProcessInfo.processInfo.systemUptime
                        #endif
                        self?.onVideo?(data, codec)
                        #if DEBUG
                        let mainElapsed = ProcessInfo.processInfo.systemUptime - mainStarted
                        #endif
                        self?.queue.async { [weak self] in
                            if let self {
                                self.localInFlight = max(0, self.localInFlight - 1)
                                #if DEBUG
                                self.diagnosticMainDelay = max(self.diagnosticMainDelay, mainStarted - diagnosticArrival)
                                self.diagnosticMainWork = max(self.diagnosticMainWork, mainElapsed)
                                #endif
                            }
                        }
                    }
                }
                state.media = media
            }
            do {
                return RTSPResponse(body: try state.media!.setup(request.body), contentType: "application/x-apple-binary-plist")
            } catch let refusal as CarPlayMediaSession.VerifiedMediaStreams.Refusal {
                log(refusal == .reusedID ? "CarPlay screen: retired stream ID; a fresh video SETUP is required"
                                         : "CarPlay screen: stream ID history full; a new verified control session is required")
                return RTSPResponse(status: 455, reason: "Method Not Valid in This State")
            }
        case ("RECORD", _):
            guard state.media != nil else { throw ProtocolError.malformed(CWL("在 SETUP 前收到 RECORD")) }
            if configuration.usesLocalIOS16Compatibility { reportStartupMilestone(.record) }
            log(CWL("已接受 CarPlay RECORD，正在等待视频"))
            return RTSPResponse()
        case ("POST", "/pair-setup"):
            guard state.cipher == nil, let setup = state.setup else { throw ProtocolError.malformed(CWL("pair-setup 不可用")) }
            let fields = try TLV8.decode(request.body)
            log(CWL("Pair-Setup 状态 {1}，方法 {2}", [String(describing: fields[6]?.first ?? 0), String(describing: fields[0]?.first.map(String.init) ?? CWL("缺失"))]))
            let pairingState = fields[6]?.first ?? 0
            if pairingState == 3 {
                let publicKeyLength = fields[3].map { String($0.count) } ?? "缺失"
                let proofLength = fields[4].map { String($0.count) } ?? "缺失"
                log("Pair-Setup SRP 字段长度：公钥 \(publicKeyLength) 字节，证明 \(proofLength) 字节")
            }
            let started = ProcessInfo.processInfo.systemUptime
            defer {
                let elapsed = Int((ProcessInfo.processInfo.systemUptime - started) * 1000)
                log("Pair-Setup 状态 \(pairingState) 处理耗时：\(elapsed) ms")
            }
            let body = try setup.handle(request.body)
            if setup.complete { log(CWL("Pair-Setup 已完成，已保存通过验证的控制端")) }
            return RTSPResponse(body: body, contentType: "application/pairing+tlv8")
        case ("POST", "/pair-verify"):
            guard state.cipher == nil, let verify = state.verify else { throw ProtocolError.malformed(CWL("pair-verify 不可用")) }
            return RTSPResponse(body: try verify.handle(request.body), contentType: "application/pairing+tlv8")
        case ("GET", "/info"), ("POST", "/info"):
            let info = CarPlayInfo.build(configuration)
            return RTSPResponse(body: try PropertyListSerialization.data(fromPropertyList: info, format: .binary, options: 0),
                                contentType: "application/x-apple-binary-plist")
        case ("POST", "/auth-setup"):
            let body = try MFiSAP.respond(to: request.body, identity: identity)
            state.authenticated = true
            log(CWL("已生成 MFiSAP 响应，正在等待 iPhone 接受"))
            return RTSPResponse(body: body)
        case ("POST", "/feedback"):
            if let feedback = try state.media?.feedback() {
                return RTSPResponse(body: feedback, contentType: "application/x-apple-binary-plist")
            }
            return RTSPResponse()
        case ("POST", "/command"):
            guard state.cipher != nil else { throw ProtocolError.malformed(CWL("验证完成前收到 command")) }
            if let command = try PropertyListSerialization.propertyList(from: request.body, format: nil) as? [String: Any] {
                let type = command["type"] as? String ?? CWL("未知")
                log(CWL("CarPlay 命令：{1}；字段：{2}", [String(describing: type), String(describing: command.keys.sorted().joined(separator: ", "))]))
                if type == "requestUI" {
                    let url = (command["params"] as? [String: Any])?["url"] as? String
                    // "videoplayback:" is the parked-video player, which CarWithin does not offer.
                    if url == nil || url?.hasPrefix("videoplayback") == false {
                        DispatchQueue.main.async { [weak self] in self?.onCarUIRequested?() }
                    }
                }
                if type == "modesChanged", let params = command["params"] as? [String: Any] {
                    for state in params["appStates"] as? [[String: Any]] ?? [] {
                        guard let id = state["appStateID"] as? NSNumber, [1, 2].contains(id.intValue) else { continue }
                        let value = (state[id.intValue == 1 ? "speechMode" : "state"] as? NSNumber)?.intValue
                        if let value { log("CarPlay appStateID=\(id) value=\(value)") }
                    }
                    for resource in params["resources"] as? [[String: Any]] ?? [] {
                        let fields = ["resourceID", "entity", "permanentEntity"].compactMap { key -> String? in
                            guard let value = resource[key] as? NSNumber else { return nil }
                            return "\(key)=\(value)"
                        }
                        log(CWL("CarPlay 资源：{1}", [String(describing: fields.joined(separator: ", "))]))
                    }
                }

            }
            return RTSPResponse()
        case ("TEARDOWN", _):
            // Log only protocol structure, never arbitrary values or credentials.
            if let values = try? PropertyListSerialization.propertyList(from: request.body, format: nil) as? [String: Any] {
                let types = (values["streams"] as? [[String: Any]])?.compactMap { ($0["type"] as? NSNumber)?.intValue }
                log("CarPlay TEARDOWN details: keys=\(values.keys.sorted().joined(separator: ",")); streams=\(types.map { String(describing: $0) } ?? "absent (entire media session)")")
            } else {
                log("CarPlay TEARDOWN details: no property-list dictionary; bytes=\(request.body.count)")
            }
            if try state.media?.teardown(request.body) == true {
                state.media = nil
                log("CarPlay TEARDOWN: all media stopped; control connection may remain open")
            }
            return RTSPResponse()
        default:
            log(CWL("尚未实现：{1} {2}；未占用会话", [String(describing: request.method), String(describing: request.target.prefix(80))]))
            return RTSPResponse(status: 501, reason: "Not Implemented")
        }
    }
    private func log(_ message: String) { DispatchQueue.main.async { [weak self] in self?.onLog?(message) } }
}
