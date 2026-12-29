import CryptoKit
import Darwin
import Foundation

@main struct Smoke {
    static func main() async throws {
        try verifyCanvasNegotiation()
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString).appendingPathComponent("state.json")
        defer { try? FileManager.default.removeItem(at: file.deletingLastPathComponent()) }
        let store = VehiclePresetStore(file: file)
        let source = "https://github.com/example/profiles"
        let samples = try FileManager.default.contentsOfDirectory(atPath: "Examples/VehiclePresets").sorted()
        for sample in samples where sample != "carwithin.ninebot-group.cwprofile" {
            let data = try Data(contentsOf: URL(fileURLWithPath: "Examples/VehiclePresets/" + sample))
            let preset = try VehiclePreset.decode(data)
            precondition(sample == preset.id + ".cwprofile")
            var localJSON = try JSONSerialization.jsonObject(with: data) as! [String: Any]
            localJSON["updateRepository"] = source
            let local = try VehiclePreset.decode(JSONSerialization.data(withJSONObject: localJSON))
            try store.install(local, source: nil)
            let installed = try store.load().first { $0.id == preset.id }
            precondition(installed?.source == source)
            var json = try JSONSerialization.jsonObject(with: data) as! [String: Any]
            json["revision"] = 2
            let updateData = try JSONSerialization.data(withJSONObject: json)
            let assetURL = source + "/releases/download/v2/" + sample
            let apiURL = "https://api.github.com/repos/example/profiles/releases/latest"
            let hash = SHA256.hash(data: updateData).map { String(format: "%02x", $0) }.joined()
            let releaseData = try JSONSerialization.data(withJSONObject: ["assets": [[
                "name": sample, "browser_download_url": assetURL,
                "size": updateData.count, "digest": "sha256:" + hash
            ]]])
            let (newer, remoteSource) = try await VehiclePresetDownload.fetch(source, matching: preset.id) { url, _ in
                if url.absoluteString == apiURL { return releaseData }
                precondition(url.absoluteString == assetURL)
                return updateData
            }
            precondition(remoteSource == source && newer.revision == 2)
            do {
                _ = try await VehiclePresetDownload.fetch(source, matching: preset.id) { url, _ in
                    url.absoluteString == apiURL ? releaseData : Data(repeating: 0, count: updateData.count)
                }
                fatalError("Accepted altered release asset")
            } catch VehiclePreset.Failure.invalid {}
            do { try store.install(newer, source: "https://github.com/wrong/source"); fatalError("Accepted wrong origin") }
            catch VehiclePreset.Failure.incompatible {}
            try store.install(newer, source: source)
            do { try store.install(preset, source: source); fatalError("Accepted downgrade") }
            catch VehiclePreset.Failure.incompatible {}
            let reopened = try VehiclePresetStore(file: file).load()
            precondition(reopened.contains { $0.preset == newer })
            let rejectedWidth = preset.engine.usesDeclaredProtocol ? 959 : 960
            json["sourceCanvas"] = ["width": rejectedWidth, "height": 480]
            do { _ = try VehiclePreset.decode(JSONSerialization.data(withJSONObject: json)); fatalError("Accepted invalid source canvas") }
            catch VehiclePreset.Failure.invalid {}
            json.removeValue(forKey: "sourceCanvas")
            json["schemaVersion"] = 2
            do { _ = try VehiclePreset.decode(JSONSerialization.data(withJSONObject: json)); fatalError("Accepted future schema") }
            catch VehiclePreset.Failure.invalid {}
        }

        // Lossy store load must ignore unknown future/retired engines while preserving valid entries.
        let countBefore = try store.load().count
        var rawEntries = try JSONSerialization.jsonObject(with: Data(contentsOf: file)) as! [[String: Any]]
        var unsupported = rawEntries[0]
        var unsupportedPreset = unsupported["preset"] as! [String: Any]
        unsupportedPreset["id"] = "retired.unsupported-engine"
        unsupportedPreset["engine"] = "retired-unknown-v0"
        unsupported["preset"] = unsupportedPreset
        rawEntries.append(unsupported)
        try JSONSerialization.data(withJSONObject: rawEntries).write(to: file, options: .atomic)
        let countAfter = try store.load().count
        precondition(countAfter == countBefore)

        let groupFile = "Examples/VehiclePresets/carwithin.ninebot-group.cwprofile"
        let data = try Data(contentsOf: URL(fileURLWithPath: groupFile))
        let package = try VehiclePresetPackage.decode(data)
        precondition(package.groupName == "九号" && package.profiles.count == 2)
        precondition(package.profiles[0].experimental == false && package.profiles[1].experimental == true)
        try store.install(package, source: source)
        try store.remove(package.profiles[0].id)
        var groupJSON = try JSONSerialization.jsonObject(with: data) as! [String: Any]
        var members = groupJSON["profiles"] as! [[String: Any]]
        members[0]["revision"] = 2
        members[1]["revision"] = 2
        groupJSON["profiles"] = members
        let newer = try VehiclePresetPackage.decode(JSONSerialization.data(withJSONObject: groupJSON))
        let changed = try store.install(newer, source: source, updating: Set(package.profiles.map(\.id)))
        precondition(changed)
        let grouped = try store.load().filter { $0.assetID == package.id }
        precondition(grouped.count == 1 && grouped[0].id == package.profiles[1].id && grouped[0].preset.revision == 2)
        groupJSON["profiles"] = [members[0], members[0]]
        do { _ = try VehiclePresetPackage.decode(JSONSerialization.data(withJSONObject: groupJSON)); fatalError("Accepted duplicate profile IDs") }
        catch VehiclePreset.Failure.invalid {}
        groupJSON["profiles"] = [members[0]]
        let singleChild = try VehiclePresetPackage.decode(JSONSerialization.data(withJSONObject: groupJSON))
        precondition(singleChild.profiles.count == 1 && singleChild.groupName == package.groupName)

        let assetURL = source + "/releases/download/v2/" + package.id + ".cwprofile"
        let asset: [String: Any] = ["name": package.id + ".cwprofile", "browser_download_url": assetURL,
                                    "size": data.count, "digest": "sha256:fixture"]
        let stable: [String: Any] = ["assets": [asset], "draft": false, "prerelease": false]
        let beta: [String: Any] = ["assets": [], "draft": false, "prerelease": true]
        let fallback = try JSONSerialization.data(withJSONObject: [beta, stable])
        for suffix in ["", "/releases", "/releases/latest"] {
            let candidates = try await VehiclePresetDownload.candidates("github.com/Example/Profiles" + suffix) { url, _ in
                if url.path.hasSuffix("/latest") { return Data(#"{"assets":[]}"#.utf8) }
                precondition(url.path == "/repos/example/profiles/releases")
                return fallback
            }
            precondition(candidates.map(\.id) == [package.id])
        }

        let declared = try VehiclePreset.decode(Data(contentsOf: URL(fileURLWithPath:
            "Examples/VehiclePresets/example.declared-jpeg.cwprofile")))
        let rules = declared.protocolRules!
        let display = try rules.display(from: [Data([0xA3, 0x11, 0x03, 0xC0, 0x01, 0xE0, 10])])
        precondition(display.width == 960 && display.height == 480 && display.fps == 10)
        var packets: [Data] = []
        try rules.packetizer().send(Data(repeating: 3, count: 1025), sequence: 0x01020304) { packets.append($0) }
        precondition(packets.count == 2)
        precondition(packets[0].prefix(13) == Data([0xCA, 0xFE, 1, 2, 3, 4, 0, 0, 0, 0, 4, 0, 0]))
        precondition(packets[1] == Data([0xCA, 0xFE, 1, 2, 3, 4, 0, 4, 0, 0, 0, 1, 3, 3]))
        try loopback(rules, expectedPacket: packets[1])

        try verifyParameterizedFraming()

        var update = try JSONSerialization.jsonObject(with: JSONEncoder().encode(declared)) as! [String: Any]
        update["revision"] = 3
        update["address"] = "192.168.50.21"
        let changedEndpoint = try VehiclePresetPackage.decode(JSONSerialization.data(withJSONObject: update))
        let allowed = try store.install(changedEndpoint, source: source, updating: [declared.id], automatically: true)
        precondition(!allowed)
        let accepted = try store.install(changedEndpoint, source: source, updating: [declared.id])
        precondition(accepted)
        update["revision"] = 4
        var updatedRules = update["protocolRules"] as! [String: Any]
        updatedRules["packetHeader"] = ["hex:FE CA", "u32be:frame"]
        update["protocolRules"] = updatedRules
        let changedRules = try VehiclePresetPackage.decode(JSONSerialization.data(withJSONObject: update))
        let rulesAllowed = try store.install(changedRules, source: source, updating: [declared.id], automatically: true)
        precondition(!rulesAllowed)
        for entry in try store.load() { try store.remove(entry.id) }
        let remaining = try store.load()
        precondition(remaining.isEmpty)
        print("PASS: exported presets, source canvas compatibility, lossy store upgrade safety, simulated GitHub OTA, digest verification, source pinning, downgrade rejection, schema guard, grouped presets, GitHub URL fallback, declared protocol TCP/UDP loopback, parameterized framing, OTA confirmation, and removal")
    }

    static func verifyCanvasNegotiation() throws {
        let suite = UUID().uuidString
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let data = try Data(contentsOf: URL(fileURLWithPath: "Examples/VehiclePresets/example.declared-jpeg.cwprofile"))
        var json = try JSONSerialization.jsonObject(with: data) as! [String: Any]
        func preset(_ mode: String?) throws -> VehiclePreset {
            json["sourceCanvasMode"] = mode
            return try VehiclePreset.decode(JSONSerialization.data(withJSONObject: json))
        }
        let legacy = try preset(nil)
        let reply = try legacy.protocolRules!.display(from: [Data([0xA3, 0x11, 3, 32, 1, 224, 10])])
        let fixed = try preset("fixed")
        let auto = try preset("automatic")
        let remembered = try preset("remembered")
        let original = VehiclePreset.Canvas(width: 960, height: 480)
        let target = VehiclePreset.Canvas(width: 800, height: 480)
        for p in [legacy, fixed] {
            precondition(!p.negotiatesCanvas && p.resolveCanvas(reply, defaults: defaults) == original)
        }
        precondition(auto.resolveCanvas(reply, defaults: defaults) == target)
        precondition(auto.resolveCanvas(nil, defaults: defaults) == original)
        precondition(auto.resolveCanvas(.init(width: 480, height: 272, fps: 10), defaults: defaults)
                     == .init(width: 960, height: 544))
        precondition(remembered.resolveCanvas(reply, defaults: defaults) == target)
        precondition(remembered.resolveCanvas(nil, defaults: defaults) == target)
        precondition(remembered.resolveCanvas(.init(width: 1024, height: 600, fps: 25), defaults: defaults)
                     == .init(width: 1024, height: 600))
        json["revision"] = 2
        let newer = try preset("remembered")
        precondition(newer.initialCanvas(defaults: defaults) == original)
        VehiclePreset.clearCanvas(remembered.id, defaults: defaults)
        precondition(remembered.initialCanvas(defaults: defaults) == original)
        print("PASS source canvas negotiation, legacy default, small screen, replacement and cache isolation")
    }

    static func verifyParameterizedFraming() throws {
        let json = """
        {
          "version": 1,
          "start": [
            {
              "sendHex": "",
              "sendTemplate": [
                "hex:AA BB 01 00 04",
                "u16be:fullYear",
                "u8:month",
                "u8:day",
                "u8:packetSum8@2",
                "hex:EE"
              ],
              "reply": {
                "bytes": 12,
                "prefixHex": "AA BB",
                "suffixHex": "EE",
                "lengthField": {
                  "headerBytes": 5,
                  "offset": 3,
                  "bytes": 2,
                  "bigEndian": true
                },
                "minimumBytes": true,
                "match": [
                  { "offset": 5, "hex": "81" }
                ]
              }
            }
          ],
          "output": { "width": 800, "height": 480, "fps": 15 },
          "displayReply": { "step": 0, "widthOffset": 6, "heightOffset": 8, "fpsOffset": 10, "bigEndian": true },
          "chunkBytes": 512,
          "frameLimit": 4096,
          "packetHeader": [
            "hex:AA BB",
            "u16be:chunkBytes+12",
            "u16be:chunkIndex+1",
            "u32be:frame"
          ],
          "packetTrailer": [
            "u8:packetSum8@2",
            "hex:EE"
          ]
        }
        """
        let rules = try JSONDecoder().decode(DeclaredJPEGProtocol.self, from: Data(json.utf8))
        let packetizer = try rules.packetizer()
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let date = calendar.date(from: DateComponents(year: 2026, month: 12, day: 9))!
        let control = try rules.controlBytes(rules.start[0], counter: 0, now: date, calendar: calendar)
        // Bytes from offset 2 before sum: [0x01, 0x00, 0x04, 0x07, 0xEA, 0x0C, 0x09]
        let expectedSum = [UInt8(0x01), 0x00, 0x04, 0x07, 0xEA, 0x0C, 0x09].reduce(UInt8(0), &+)
        precondition(control == Data([0xAA, 0xBB, 0x01, 0x00, 0x04, 0x07, 0xEA, 0x0C, 0x09, expectedSum, 0xEE]))

        var packets: [Data] = []
        try packetizer.send(Data([0x10, 0x20, 0x30]), sequence: 7) { packets.append($0) }
        precondition(packets.count == 1)
        // Header: AA BB | 00 0F (3+12=15) | 00 01 (0+1=1) | 00 00 00 07 | Payload: 10 20 30 | Trailer: sum@2, EE
        let bodyForSum: [UInt8] = [0x00, 0x0F, 0x00, 0x01, 0x00, 0x00, 0x00, 0x07, 0x10, 0x20, 0x30]
        let pktSum = bodyForSum.reduce(UInt8(0), &+)
        precondition(packets[0] == Data([0xAA, 0xBB] + bodyForSum + [pktSum, 0xEE]))

        let loopback = "127.0.0.1"
        let listener = try TailingSocket.listening(localIP: loopback, port: 0)
        defer { listener.close() }
        let udp = Darwin.socket(AF_INET, SOCK_DGRAM, 0)
        precondition(udp >= 0)
        defer { Darwin.close(udp) }
        var address = sockaddr_in()
        address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        address.sin_family = sa_family_t(AF_INET)
        inet_pton(AF_INET, loopback, &address.sin_addr)
        var length = socklen_t(MemoryLayout<sockaddr_in>.size)
        let bound = withUnsafeMutablePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                Darwin.bind(udp, $0, length) == 0 && getsockname(udp, $0, &length) == 0
            }
        }
        precondition(bound)
        let done = DispatchSemaphore(value: 0)
        DispatchQueue.global().async {
            defer { done.signal() }
            do {
                let peer = try listener.accept(remoteIP: loopback)
                defer { peer.close() }
                _ = try peer.readExactly(11, timeout: 3)
                // Send an unrelated framed message first (cmd 0x80 at offset 5, body len 2 -> total 7 bytes),
                // then the matching reply (cmd 0x81 at offset 5, 960x480@20fps, body len 7 -> total 12 bytes).
                try peer.write(Data([0xAA, 0xBB, 0x01, 0x00, 0x02, 0x80, 0xEE]))
                try peer.write(Data([0xAA, 0xBB, 0x01, 0x00, 0x07, 0x81, 0x03, 0xC0, 0x01, 0xE0, 20, 0xEE]))
            } catch { fatalError(error.localizedDescription) }
        }
        let connection = try DeclaredJPEGConnection(local: loopback, target: loopback,
            controlPort: listener.localPort, videoPort: UInt16(bigEndian: address.sin_port), rules: rules)
        defer { connection.finish() }
        let display = try connection.start { true }
        precondition(display == .init(width: 960, height: 480, fps: 20))
        precondition(done.wait(timeout: .now() + 2) == .success)
    }

    static func loopback(_ rules: DeclaredJPEGProtocol, expectedPacket: Data) throws {
        let loopback = "127.0.0.1"
        let listener = try TailingSocket.listening(localIP: loopback, port: 0)
        defer { listener.close() }
        let udp = Darwin.socket(AF_INET, SOCK_DGRAM, 0)
        precondition(udp >= 0)
        defer { Darwin.close(udp) }
        var address = sockaddr_in()
        address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        address.sin_family = sa_family_t(AF_INET)
        inet_pton(AF_INET, loopback, &address.sin_addr)
        var length = socklen_t(MemoryLayout<sockaddr_in>.size)
        let bound = withUnsafeMutablePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                Darwin.bind(udp, $0, length) == 0 && getsockname(udp, $0, &length) == 0
            }
        }
        precondition(bound)
        var timeout = timeval(tv_sec: 2, tv_usec: 0)
        precondition(setsockopt(udp, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size)) == 0)
        let done = DispatchSemaphore(value: 0)
        DispatchQueue.global().async {
            defer { done.signal() }
            do {
                let peer = try listener.accept(remoteIP: loopback)
                defer { peer.close() }
                for (command, reply): (UInt8, [UInt8]) in [(0x10, [0xA3, 0x11, 0x03, 0xC0, 0x01, 0xE0, 10]),
                                                           (0x20, [0xA3, 0x21]), (0x30, [])] {
                    let message = try peer.readExactly(2, timeout: 3)
                    precondition(message == Data([0xA3, command]))
                    if !reply.isEmpty { try peer.write(Data(reply)) }
                }
            } catch { fatalError(error.localizedDescription) }
        }
        let connection = try DeclaredJPEGConnection(local: loopback, target: loopback,
            controlPort: listener.localPort, videoPort: UInt16(bigEndian: address.sin_port), rules: rules)
        let display = try connection.start { true }
        precondition(display.width == 960)
        try connection.send(Data(repeating: 3, count: 1025))
        var buffer = [UInt8](repeating: 0, count: 1452)
        let first = recv(udp, &buffer, buffer.count, 0)
        precondition(first == 1037)
        let second = recv(udp, &buffer, buffer.count, 0)
        precondition(second == expectedPacket.count)
        var expected = expectedPacket
        expected.replaceSubrange(2..<6, with: [0, 0, 0, 0])
        precondition(Data(buffer.prefix(second)) == expected)
        Thread.sleep(forTimeInterval: 1.05)
        try connection.checkHeartbeat()
        connection.finish()
        precondition(done.wait(timeout: .now() + 2) == .success)
    }
}
