import Foundation

/// Hints only. Shared EasyConn ports and generic PXC records do not identify a manufacturer.
enum InstrumentHint: Equatable {
    case ninebot, tailing, tailing43, zeeho(String?)

    static func named(_ raw: String, brand: String? = nil) -> Self? {
        let words = raw.uppercased().split(whereSeparator: { !$0.isLetter && !$0.isNumber })
        guard let first = words.first else { return nil }
        if words.prefix(3).elementsEqual(["TL", "DASH", "V2"]) { return .tailing43 }
        if ["TAILG", "TAILING", "台铃"].contains(first) { return .tailing }
        if ["NINEBOT", "九号"].contains(first) { return .ninebot }
        let isZeeho = first == "ZEEHO" || first == "极核"
        guard isZeeho || brand == "ZEEHO" else { return nil }
        let code = (isZeeho ? words.dropFirst().first : first).map(String.init)
        return .zeeho(code)
    }

    static func advertised(_ dash: ZeehoDiscoveredDash) -> Self? {
        let name = named(dash.serviceName)
        let brand: String? = if case .zeeho = name { "ZEEHO" } else { nil }
        let model = dash.model.flatMap { named($0, brand: brand) }
        switch (name, model) {
        case (nil, _): return model
        case (_, nil): return name
        case (.zeeho, .zeeho), (.tailing, .tailing43): return model
        case (.tailing43, .tailing): return name
        default: return name == model ? name : nil
        }
    }

    /// Check just the known dashboard address on the two stock networks, never a subnet sweep.
    static func heartbeatTarget(localIP: String) -> (host: String, jpeg: Bool)? {
        let octets = localIP.split(separator: ".", omittingEmptySubsequences: false)
        guard octets.count == 4, octets[0] == "192", octets[1] == "168",
              octets[2] == "1" || octets[2] == "169",
              let last = Int(octets[3]), (2...254).contains(last) else { return nil }
        return ("192.168.\(octets[2]).1", octets[2] == "169")
    }
}

/// 极核仪表在 Wi-Fi 热点上通过 Bonjour 公告自己的服务名（`_EasyConn._tcp`）。
/// TXT 记录里带设备标识，用于在多个公告之间挑选仪表。
struct ZeehoDiscoveredDash: Equatable {
    let serviceName: String
    let host: String
    let port: Int
    let md5HUID: String?
    let pxcVersion: String?
    let model: String?

    var summary: String {
        var parts: [String] = [host]
        if port > 0 { parts[0] += ":\(port)" }
        if let md5HUID, !md5HUID.isEmpty { parts.append("HUID \(md5HUID.prefix(8))…") }
        if let pxcVersion, !pxcVersion.isEmpty { parts.append("PXC \(pxcVersion)") }
        if let model, !model.isEmpty { parts.append(model) }
        return parts.joined(separator: " · ")
    }
}

/// 只在需要时启动的 Bonjour 浏览器；不依赖多播权限（Bonjour 由系统代理）。
final class ZeehoDiscovery: NSObject, NetServiceBrowserDelegate, NetServiceDelegate {
    static let shared = ZeehoDiscovery()

    static let serviceType = "_EasyConn._tcp"

    private let browser = NetServiceBrowser()
    private var services: [NetService] = []
    private var resolved: [ZeehoDiscoveredDash] = []
    private var completion: (([ZeehoDiscoveredDash]) -> Void)?
    private var onUpdate: (([ZeehoDiscoveredDash]) -> Void)?
    private var timeoutTimer: Timer?

    private(set) var isRunning = false

    func start(timeout: TimeInterval = 4,
               onUpdate: (([ZeehoDiscoveredDash]) -> Void)? = nil,
               completion: @escaping ([ZeehoDiscoveredDash]) -> Void) {
        stop()
        self.completion = completion
        self.onUpdate = onUpdate
        resolved = []
        services = []
        isRunning = true
        browser.delegate = self
        browser.schedule(in: .current, forMode: .common)
        browser.searchForServices(ofType: Self.serviceType, inDomain: "")
        timeoutTimer = Timer.scheduledTimer(withTimeInterval: timeout, repeats: false) { [weak self] _ in
            self?.finish()
        }
        if let timeoutTimer { RunLoop.current.add(timeoutTimer, forMode: .common) }
    }

    func stop() {
        browser.delegate = nil
        if isRunning { browser.stop() }
        services.forEach { $0.delegate = nil; $0.stop() }
        services = []
        timeoutTimer?.invalidate()
        timeoutTimer = nil
        isRunning = false
        completion = nil
        onUpdate = nil
    }

    private func finish() {
        guard isRunning else { return }
        let result = resolved
        let callback = completion
        stop()
        callback?(result)
    }

    private func notify() {
        onUpdate?(resolved)
    }

    // MARK: - NetServiceBrowserDelegate

    func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
        guard isRunning, services.count < 64 else { return }
        services.append(service)
        service.delegate = self
        service.resolve(withTimeout: 2)
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didRemove service: NetService, moreComing: Bool) {
        resolved.removeAll { $0.serviceName == service.name }
        services.removeAll { $0.name == service.name }
    }

    func netServiceBrowserDidStopSearch(_ browser: NetServiceBrowser) {
        finish()
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didNotSearch errorDict: [String: NSNumber]) {
        finish()
    }

    // MARK: - NetServiceDelegate

    func netServiceDidResolveAddress(_ sender: NetService) {
        guard isRunning, services.contains(where: { $0 === sender }), let host = Self.ipv4Address(of: sender) else { return }
        let txt = Self.txt(of: sender)
        let item = ZeehoDiscoveredDash(
            serviceName: sender.name,
            host: host,
            port: sender.port,
            md5HUID: txt["md5HUID"] ?? txt["huid"] ?? txt["md5huid"],
            pxcVersion: txt["pxcVersion"] ?? txt["pxcversion"],
            model: txt["model"] ?? txt["carType"] ?? txt["name"] ?? txt["HUName"]
        )
        if let index = resolved.firstIndex(where: { $0.host == item.host }) {
            resolved[index] = item
        } else {
            resolved.append(item)
        }
        notify()
    }

    func netService(_ sender: NetService, didNotResolve errorDict: [String: NSNumber]) {}

    // MARK: - Helpers

    private static func ipv4Address(of service: NetService) -> String? {
        guard let addresses = service.addresses else { return nil }
        for data in addresses {
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            let ok = data.withUnsafeBytes { buffer -> Int32 in
                guard let sockaddr = buffer.baseAddress?.assumingMemoryBound(to: sockaddr.self) else { return -1 }
                return getnameinfo(sockaddr, socklen_t(data.count),
                                   &host, socklen_t(host.count), nil, 0,
                                   NI_NUMERICHOST)
            }
            guard ok == 0 else { continue }
            let text = String(cString: host)
            if !text.contains(":") { return text }  // 只要 IPv4
        }
        return nil
    }

    static func txt(of service: NetService) -> [String: String] {
        guard let data = service.txtRecordData() else { return [:] }
        let raw = NetService.dictionary(fromTXTRecord: data)
        var result: [String: String] = [:]
        for (key, value) in raw {
            result[key] = String(data: value, encoding: .utf8)
        }
        return result
    }
}
