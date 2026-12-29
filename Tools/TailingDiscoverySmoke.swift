import Foundation

@main
struct TailingDiscoverySmoke {
    static func main() {
        let regular = TailingDiscovery.candidates(localIP: "192.168.0.23", netmask: "255.255.255.0", previousIP: nil)
        precondition(regular.count == 253 && Set(regular).count == 253)
        precondition(regular.first == "192.168.0.1")
        precondition(!regular.contains("192.168.0.23") && !regular.contains("192.168.0.0") && !regular.contains("192.168.0.255"))

        let cached = TailingDiscovery.candidates(localIP: "192.168.0.23", netmask: "255.255.255.0", previousIP: "192.168.0.88")
        precondition(cached.first == "192.168.0.88" && Set(cached) == Set(regular))
        let foreign = TailingDiscovery.candidates(localIP: "192.168.0.23", netmask: "255.255.255.0", previousIP: "10.0.0.1")
        precondition(foreign == regular)

        let narrow = TailingDiscovery.candidates(localIP: "10.0.0.6", netmask: "255.255.255.248", previousIP: "10.0.0.7")
        precondition(Set(narrow) == Set((1...5).map { "10.0.0.\($0)" }))
        let pair = TailingDiscovery.candidates(localIP: "10.0.0.1", netmask: "255.255.255.254", previousIP: nil)
        precondition(pair == ["10.0.0.0"])

        let wide = TailingDiscovery.candidates(localIP: "10.20.3.12", netmask: "255.255.0.0", previousIP: "10.20.8.40")
        precondition(wide.first == "10.20.8.40")
        precondition(wide.contains("10.20.0.1") && wide.contains("10.20.3.1") && wide.contains("10.20.3.254"))
        precondition(wide.count <= 256 && !wide.contains("10.20.3.12"))

        for (address, mask) in [("bad", "255.255.255.0"), ("1.2.3.256", "255.255.255.0"),
                                ("1.2.3.4", "255.0.255.0"), ("1.2.3.4", "0.0.0.0"),
                                ("1.2.3.4", "255.255.255.255")] {
            precondition(TailingDiscovery.candidates(localIP: address, netmask: mask, previousIP: nil).isEmpty)
        }
        func dash(_ host: String, port: Int = 10930, name: String = "ZEEHO") -> ZeehoDiscoveredDash {
            ZeehoDiscoveredDash(serviceName: name, host: host, port: port, md5HUID: nil, pxcVersion: nil, model: nil)
        }
        precondition(InstrumentHint.named("TL-DASH-V2-1234") == .tailing43)
        precondition(InstrumentHint.named("TAILG_AA") == .tailing)
        precondition(InstrumentHint.named("Ninebot-1234") == .ninebot)
        precondition(InstrumentHint.named("notZEEHO-AE6") == nil)
        precondition(InstrumentHint.named("AE6") == nil)
        precondition(InstrumentHint.named("Zeeho_AE6_Pro") == .zeeho("AE6"))
        precondition(InstrumentHint.heartbeatTarget(localIP: "192.168.169.6")?.jpeg == true)
        precondition(InstrumentHint.heartbeatTarget(localIP: "192.168.1.6")?.host == "192.168.1.1")
        for ip in ["10.0.0.2", "192.168.1.1", "192.168.1.255", "172.16.1.9", "bad"] {
            precondition(InstrumentHint.heartbeatTarget(localIP: ip) == nil)
        }
        func advertisement(_ name: String, _ model: String) -> InstrumentHint? {
            InstrumentHint.advertised(.init(serviceName: name, host: "10.0.0.2", port: 10930,
                                            md5HUID: "123", pxcVersion: "1", model: model))
        }
        precondition(advertisement("EasyConn", "Other") == nil)
        precondition(advertisement("EasyConn", "TL-DASH-V2") == .tailing43)
        precondition(advertisement("ZEEHO", "AE5i") == .zeeho("AE5I"))
        precondition(advertisement("ZEEHO", "TL-DASH-V2") == nil)
        let expected = dash("10.0.0.4")
        let found = TailingDiscovery.matchingDashes([expected, dash("10.0.0.1", port: 80),
            dash("10.0.0.6"), dash("10.0.0.7"), dash("10.0.0.0"), dash("10.0.1.1"),
            dash("bad"), dash("10.0.0.2", name: "Other")],
            localIP: "10.0.0.6", mask: "255.255.255.248", port: 10930)
        precondition(found == [expected])
        precondition(ZeehoCapabilities(bits: 0x80000001).setBitIndexes == [0,31])
        precondition(ZeehoCapabilities(bits: 0).setBitIndexes.isEmpty)
        print("PASS: discovery candidates, subnet boundaries, saved-address priority, deduplication, /29, /31, wide subnet and invalid inputs")
    }
}
