import Foundation

struct VehiclePreset: Codable, Equatable, Identifiable {
    enum Engine: String, Codable {
        case ninebotFiveV1 = "ninebot-five-v1"
        case ninebotSevenV1 = "ninebot-seven-v1"
        case declaredJPEGV1 = "declared-jpeg-v1"

        var usesDeclaredProtocol: Bool { self == .declaredJPEGV1 }
    }

    struct Canvas: Codable, Equatable {
        let width: Int
        let height: Int

        var isSupported: Bool {
            (320...3840).contains(width) && (320...3840).contains(height)
                && width.isMultiple(of: 2) && height.isMultiple(of: 2)
                && width * height <= 3840 * 2160
        }
    }

    let schemaVersion: Int
    let id: String
    let revision: Int
    let name: String
    let engine: Engine
    let address: String
    let controlPort: UInt16?
    let videoPort: UInt16?
    let updateRepository: String?
    let sourceCanvas: Canvas?
    enum CanvasMode: String, Codable { case fixed, automatic, remembered }
    let sourceCanvasMode: CanvasMode?
    let experimental: Bool?
    let protocolRules: DeclaredJPEGProtocol?

    var displayName: String {
        guard let experimental else { return name }
        let suffixes = ["（实验）", " (Experimental)", " (实验)"]
        let base = suffixes.first(where: { name.hasSuffix($0) }).map { String(name.dropLast($0.count)) } ?? name
        return experimental ? base + CWL("（实验）") : base
    }

    var declaredSourceCanvas: Canvas { sourceCanvas ?? Canvas(width: 800, height: 480) }

    var negotiatesCanvas: Bool {
        engine == .declaredJPEGV1 && protocolRules?.displayReply != nil &&
            (sourceCanvasMode == .automatic || sourceCanvasMode == .remembered)
    }

    private struct SavedCanvas: Codable {
        let revision: Int
        let canvas: Canvas
    }

    static func clearCanvas(_ id: String, defaults: UserDefaults = .standard) {
        defaults.removeObject(forKey: "vehicleCanvas-" + id)
    }

    func initialCanvas(defaults: UserDefaults = .standard) -> Canvas {
        guard negotiatesCanvas, sourceCanvasMode == .remembered,
              let data = defaults.data(forKey: "vehicleCanvas-" + id),
              let saved = try? JSONDecoder().decode(SavedCanvas.self, from: data),
              saved.revision == revision, saved.canvas.isSupported else { return declaredSourceCanvas }
        return saved.canvas
    }

    func resolveCanvas(_ display: DeclaredJPEGProtocol.Display?, defaults: UserDefaults = .standard) -> Canvas {
        guard negotiatesCanvas, let display, display.isSupported else { return initialCanvas(defaults: defaults) }
        // Scale small screens uniformly, e.g. 480×272 -> 960×544.
        let scale = min(display.width, display.height) < 320 ? 2 : 1
        let canvas = Canvas(width: (display.width * scale + 1) / 2 * 2,
                            height: (display.height * scale + 1) / 2 * 2)
        guard canvas.isSupported, protocolRules?.passthroughH264 != true ||
                (canvas.width == display.width && canvas.height == display.height) else { return declaredSourceCanvas }
        if sourceCanvasMode == .remembered,
           let data = try? JSONEncoder().encode(SavedCanvas(revision: revision, canvas: canvas)) {
            defaults.set(data, forKey: "vehicleCanvas-" + id)
        }
        return canvas
    }

    static let maximumBytes = 32 * 1024

    static func decode(_ data: Data) throws -> Self {
        guard data.count <= maximumBytes else { throw Failure.invalid }
        let preset = try JSONDecoder().decode(Self.self, from: data)
        return try preset.validated()
    }

    fileprivate func validated() throws -> Self {
        let preset = self
        let parts = preset.address.split(separator: ".").compactMap { UInt8($0) }
        let privateAddress = parts.count == 4 && (
            parts[0] == 10 || (parts[0] == 172 && (16...31).contains(parts[1])) ||
            (parts[0] == 192 && parts[1] == 168))
        guard preset.schemaVersion == 1, preset.revision > 0,
              preset.id.range(of: #"^[a-z0-9][a-z0-9.-]{2,79}$"#, options: .regularExpression) != nil,
              !preset.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              preset.name.count <= 60, privateAddress,
              parts.map({ String($0) }).joined(separator: ".") == preset.address,
              parts[3] != 0, parts[3] != 255 else { throw Failure.invalid }
        if let repository = preset.updateRepository, repository.range(
            of: #"^https://github\.com/[A-Za-z0-9_-]+/[A-Za-z0-9_.-]+$"#, options: .regularExpression
        ) == nil { throw Failure.invalid }
        if let rules = protocolRules {
            guard engine == .declaredJPEGV1 else { throw Failure.invalid }
            _ = try rules.packetizer()
        } else if engine == .declaredJPEGV1 {
            throw Failure.invalid
        }
        switch preset.engine {
        case .ninebotFiveV1, .ninebotSevenV1:
            guard preset.controlPort == nil, preset.videoPort == nil, preset.sourceCanvas == nil else { throw Failure.invalid }
        case .declaredJPEGV1:
            guard let control = preset.controlPort, let video = preset.videoPort,
                  control > 0, video > 0, preset.declaredSourceCanvas.isSupported else { throw Failure.invalid }
        }
        return preset
    }

    enum Failure: LocalizedError {
        case invalid, incompatible
        var errorDescription: String? {
            switch self {
            case .invalid: return CWL("车型预设格式或连接参数无效。")
            case .incompatible: return CWL("预设来源、协议或版本不匹配。")
            }
        }
    }
}

struct VehiclePresetPackage {
    private struct Group: Decodable {
        let schemaVersion: Int
        let id: String
        let groupName: String
        let profiles: [VehiclePreset]
    }

    let id: String
    let groupName: String?
    let profiles: [VehiclePreset]

    static func decode(_ data: Data) throws -> Self {
        guard data.count <= VehiclePreset.maximumBytes else { throw VehiclePreset.Failure.invalid }
        let json = try JSONSerialization.jsonObject(with: data)
        if let object = json as? [String: Any], object.keys.contains("profiles") {
            let group = try JSONDecoder().decode(Group.self, from: data)
            guard group.schemaVersion == 1,
                  group.id.range(of: #"^[a-z0-9][a-z0-9.-]{2,79}$"#, options: .regularExpression) != nil,
                  !group.groupName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  group.groupName.count <= 60, (1...30).contains(group.profiles.count),
                  Set(group.profiles.map(\.id)).count == group.profiles.count else { throw VehiclePreset.Failure.invalid }
            let profiles = try group.profiles.map { try $0.validated() }
            return Self(id: group.id, groupName: group.groupName, profiles: profiles)
        }
        let preset = try VehiclePreset.decode(data)
        return Self(id: preset.id, groupName: nil, profiles: [preset])
    }

    var title: String { groupName ?? profiles[0].displayName }
}

struct VehiclePresetStore {
    struct Entry: Codable, Identifiable {
        let preset: VehiclePreset
        let source: String?
        let packageID: String?
        let groupName: String?
        var assetID: String { packageID ?? id }
        var id: String { preset.id }
    }

    private struct LossyEntry: Decodable {
        let entry: Entry?
        init(from decoder: Decoder) throws {
            entry = try? Entry(from: decoder)
        }
    }

    private let file: URL

    init(file: URL = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("VehiclePresets/v1.json")) {
        self.file = file
    }

    func load() throws -> [Entry] {
        do {
            return try JSONDecoder().decode([LossyEntry].self, from: Data(contentsOf: file))
                .compactMap(\.entry)
                .filter { (try? $0.preset.validated()) != nil }
        } catch let error as NSError where error.domain == NSCocoaErrorDomain && error.code == NSFileReadNoSuchFileError {
            return []
        }
    }

    func install(_ preset: VehiclePreset, source: String?) throws {
        try install(VehiclePresetPackage(id: preset.id, groupName: nil, profiles: [preset]), source: source)
    }

    @discardableResult
    func install(_ package: VehiclePresetPackage, source: String?, updating ids: Set<String>? = nil, automatically: Bool = false) throws -> Bool {
        var entries = try load()
        var changed = false
        for preset in package.profiles {
            guard ids?.contains(preset.id) ?? true else { continue }
            let updateSource = source ?? preset.updateRepository
            let replacement = Entry(preset: preset, source: updateSource,
                                    packageID: package.groupName == nil ? nil : package.id, groupName: package.groupName)
            if let index = entries.firstIndex(where: { $0.id == preset.id }) {
                let previous = entries[index]
                guard previous.source == nil || previous.source?.lowercased() == updateSource?.lowercased(),
                      previous.assetID == package.id,
                      previous.preset.engine == preset.engine else { throw VehiclePreset.Failure.incompatible }
                guard preset.revision > previous.preset.revision else { continue }
                let old = previous.preset
                if automatically && (old.address != preset.address || old.controlPort != preset.controlPort ||
                                     old.videoPort != preset.videoPort || old.protocolRules != preset.protocolRules) {
                    continue
                }
                entries[index] = replacement
            } else {
                guard ids == nil else { continue }
                guard entries.count < 100 else { throw VehiclePreset.Failure.invalid }
                entries.append(replacement)
            }
            changed = true
        }
        if changed { try save(entries) }
        if ids == nil && !changed { throw VehiclePreset.Failure.incompatible }
        return changed
    }

    func remove(_ id: String) throws {
        try save(load().filter { $0.id != id })
    }

    private func save(_ entries: [Entry]) throws {
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try JSONEncoder().encode(entries).write(to: file, options: .atomic)
    }
}
