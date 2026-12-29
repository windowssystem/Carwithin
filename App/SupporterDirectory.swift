import Foundation

/// Shared public format. Payment evidence and transaction identifiers never belong in this file.
struct SupporterDirectory: Codable {
    let schemaVersion: Int
    let revision: Int
    let updatedAt: String
    let supporters: [Supporter]
    let contributors: [Contributor]

    let emberSupporterIDs: Set<String>?

    enum CodingKeys: String, CodingKey {
        case schemaVersion = "schema_version", revision, updatedAt = "updated_at", supporters, contributors
        case emberSupporterIDs = "ember_supporter_ids"
    }

    func displayTier(for supporter: Supporter) -> Int {
        supporter.color == .gold && emberSupporterIDs?.contains(supporter.id) == true ? 6 : supporter.tier
    }

    struct Supporter: Codable {
        let id: String
        let name: String
        let color: Color
        enum Color: String, Codable {
            case standard, green, blue, purple, gold
            var rank: Int {
                switch self {
                case .standard: return 1
                case .green: return 2
                case .blue: return 3
                case .purple: return 4
                case .gold: return 5
                }
            }
        }
        var tier: Int { color.rank }
    }

    struct Contributor: Codable {
        let name: String
        let contribution: String
        let category: String
        var github: String? = nil
    }

    // Code contributions ship with the app and remain visible across supporter-list refreshes.
    var appContributors: [Contributor] {
        let bundled = [
            Contributor(name: "yiquchangge1", contribution: "极核 SE+ 5/5.5 寸适配", category: "code", github: "yiquchangge1"),
            Contributor(name: "武汉", contribution: "极核 AE2 Pro 5 寸适配", category: "code", github: "yuliang-shuji"),
            Contributor(name: "Boos4721", contribution: "多品牌 BMS、卡片布局、电岭只读与小哈广播电量", category: "code", github: "Boos4721"),
            Contributor(name: "扫毒单位", contribution: "春风 5/6.2 寸适配", category: "code", github: "SDDW007"),
            Contributor(name: "ranchen-love", contribution: "春风 5 寸协商、断线恢复与自动启动", category: "code", github: "ranchen-love"),
            Contributor(name: "飞扬大大", contribution: "极核 AE4i Pro+ 6.2 寸适配与实车测试", category: "code", github: "F31C-73BD"),
            Contributor(name: "ZaNgVVB", contribution: "九号 4.3 寸蓝牙配对与自动唤醒适配", category: "code", github: "ZaNgVVB"),
            Contributor(name: "Margele", contribution: "九号本机车辆配对与自动导航的原始实现", category: "code", github: "Margele"),
            Contributor(name: "chang797", contribution: "九号发帧、首帧重试、ANT 通道与实时帧兼容、重连及车辆蓝牙快捷指令", category: "code", github: "chang797"),
            Contributor(name: "idkdnsnsjs", contribution: "自定义 CarPlay 显示区域", category: "code", github: "idkdnsnsjs"),
            Contributor(name: "windinvade", contribution: "张雪 500RR 25／26 款实验预设", category: "code", github: "windinvade"),
            Contributor(name: "ajian862813451", contribution: "ANT BMS 容量显示与极核实车测试", category: "code", github: "ajian862813451"),
            Contributor(name: "yin8086", contribution: "本田 NS150LA 适配与实车测试", category: "code", github: "yin8086"),
            Contributor(name: "gan-jibamao", contribution: "本田 NS125LA iOS 适配与实车测试", category: "code", github: "gan-jibamao"),
            Contributor(name: "zs1211", contribution: "本田 NS125LA 协议资料", category: "research", github: "zs1211"),
            Contributor(name: "DavidPisces", contribution: "画中画关闭后重开与恢复修复", category: "code", github: "DavidPisces"),
            Contributor(name: "圖圖🚗📱", contribution: "首驱仪表适配与实车测试", category: "test"),
            Contributor(name: "lnuygah", contribution: "本田 NS150GX（25 款）适配与实车测试", category: "code", github: "lnuygah"),
            Contributor(name: "CoolTian20", contribution: "赛科龙 RT150E 竖屏档位", category: "code", github: "CoolTian20"),
            Contributor(name: "shado1111w", contribution: "极核 AE5i Pro 6.2 寸档位", category: "code", github: "shado1111w"),
            Contributor(name: "xxjtong", contribution: "凯越 800X 硬汉仪表适配源码与实车测试", category: "code", github: "xxjtong"),
            Contributor(name: "qwer2y", contribution: "凯越 450RR 曼岛Ⅱ H.264 适配、断线恢复与实车测试", category: "code", github: "qwer2y"),
            Contributor(name: "jm9h5z47tm-dev", contribution: "极核 AE4i Pro+ 握手修复与 AE6 Pro 车把按键实测", category: "code", github: "jm9h5z47tm-dev"),
            Contributor(name: "Leon", contribution: "提供 10 个实验仪表档位的适配源码", category: "code"),
            Contributor(name: "XiAn-JackMa", contribution: "车把音量键映射、自动拨回与春风 150SCF 实测", category: "code", github: "XiAn-JackMa"),
            Contributor(name: "JerryFake", contribution: "张雪 820R 仪表适配与实车测试", category: "code", github: "JerryFake"),
            Contributor(name: "nfx3636245877-dotcom", contribution: "BMS 后台卡片渲染、ANT 回前台重连与实车反馈", category: "code", github: "nfx3636245877-dotcom"),
            Contributor(name: "kanen321", contribution: "春风 800MT-X 仪表适配、双通道保活与竖屏画幅", category: "code", github: "kanen321"),
            Contributor(name: "silas-zones", contribution: "无极 250RR 仪表适配及实车测试图案验证", category: "code", github: "silas-zones"),
            Contributor(name: "FANpingan", contribution: "Android 荣耀 CarLife 转换盒连接修复", category: "code", github: "FANpingan"),
            Contributor(name: "阿荣", contribution: "三阳哈士奇 150、巡弋 250 协议资料", category: "research"),
            Contributor(name: "8乘9等于六十几", contribution: "凯越 800X 穿越版 Android 投屏资料", category: "research"),
            Contributor(name: "Yont502", contribution: "极核 AE3／AE3i 五寸档位与协议验证", category: "code", github: "Yont502"),
            Contributor(name: "zhanxin-xu", contribution: "Android 凯越 450RR 曼岛一代、亿连蓝牙和高德完整地图适配", category: "code", github: "zhanxin-xu"),
            Contributor(name: "lzmdps", contribution: "Android OPPO Car+ 的高德完整地图适配", category: "code", github: "lzmdps"),
            Contributor(name: "zzw757026112-oss", contribution: "CarWithinPro 的 iOS 16 启动时序修复参考", category: "research", github: "zzw757026112-oss")
        ]
        return bundled + contributors.filter { person in
            !bundled.contains { $0.name == person.name || (person.github != nil && $0.github == person.github) }
        }
    }

    static func decode(_ data: Data) throws -> Self {
        guard data.count <= 1_048_576 else { throw DirectoryError.invalid }
        let directory = try JSONDecoder().decode(Self.self, from: data)
        guard directory.schemaVersion == 2, directory.revision > 0,
              directory.supporters.count <= 5000, directory.contributors.count <= 1000,
              Set(directory.supporters.map(\.id)).count == directory.supporters.count,
              directory.updatedAt.range(of: #"^\d{4}-\d{2}-\d{2}$"#, options: .regularExpression) != nil,
              directory.supporters.allSatisfy({ !$0.id.isEmpty && !$0.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && $0.name.count <= 120 })
        else { throw DirectoryError.invalid }
        return directory
    }
    enum DirectoryError: Error { case invalid }
}

/// Render bundled/cached content immediately, and replace only after a validated newer download.
@MainActor final class SupporterDirectoryStore {
    // A missing or invalid public file leaves the bundled/cached directory available.
    static let publishedURL = URL(string: "https://raw.githubusercontent.com/xmz28/support/main/supporters.json")!
    private let remoteURL: URL?
    private let cacheURL: URL
    private(set) var directory: SupporterDirectory?

    init(remoteURL: URL? = nil) {
        self.remoteURL = remoteURL ?? Self.publishedURL
        cacheURL = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Supporters", isDirectory: true).appendingPathComponent("directory.json")
        let bundled = Bundle.main.url(forResource: "supporters", withExtension: "json")
            .flatMap { try? Data(contentsOf: $0) }.flatMap { try? SupporterDirectory.decode($0) }
        let cached = (try? Data(contentsOf: cacheURL)).flatMap { try? SupporterDirectory.decode($0) }
        directory = [bundled, cached].compactMap { $0 }.max(by: { $0.revision < $1.revision })
    }

    func refresh() async -> Bool {
        guard let remoteURL, remoteURL.scheme == "https" else { return false }
        var request = URLRequest(url: remoteURL, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        do {
            let (data, response) = try await URLSession.shared.data(for: request)
            guard !Task.isCancelled, let response = response as? HTTPURLResponse,
                  response.statusCode == 200 else { return false }
            let next = try SupporterDirectory.decode(data)
            guard next.revision > (directory?.revision ?? 0) else { return false }
            // Memory can still update if storage is unavailable; existing cache is never replaced by bad data.
            directory = next
            try? FileManager.default.createDirectory(at: cacheURL.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? data.write(to: cacheURL, options: .atomic)
            return true
        } catch { return false }
    }
}
