import Foundation

/// 以用户选中的 CoreBluetooth 标识隔离本地车机记录；真正的身份仍由协议公钥校验确认。
public enum CarLinkPairingStore {
    /// 沿用目录准备与历史候选迁移，仅决定是否提前询问连接码；存在记录不代表认证成功。
    public static func hasStoredPeer(root: URL, vehicleID: UUID) -> Bool {
        guard let location = try? directory(root: root, vehicleID: vehicleID),
              let bytes = try? Data(contentsOf: location.appendingPathComponent("peer.bin")) else { return false }
        return bytes.count == 64
    }

    /// 没有车机标识时保留旧的按 IP 存储方式；有标识时返回独立目录，不保存连接码。
    public static func directory(root: URL, vehicleID: UUID?) throws -> URL {
        let files = FileManager.default
        try files.createDirectory(at: root, withIntermediateDirectories: true)
        guard let vehicleID else { return root }
        let result = root.appendingPathComponent("vehicles", isDirectory: true)
            .appendingPathComponent(vehicleID.uuidString.lowercased(), isDirectory: true)
        try files.createDirectory(at: result, withIntermediateDirectories: true)
        let identity = root.appendingPathComponent("identity.bin")
        let destination = result.appendingPathComponent("identity.bin")
        if files.fileExists(atPath: identity.path), !files.fileExists(atPath: destination.path) {
            try files.copyItem(at: identity, to: destination)
        }
        let peer = result.appendingPathComponent("peer.bin")
        if !files.fileExists(atPath: peer.path) {
            // 只迁移唯一历史公钥作为快速认证候选；多个不同车机记录时不能替用户选取。
            let records = try files.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)
                .filter { $0.lastPathComponent.hasPrefix("peer-") && $0.pathExtension == "bin" }
            let keys = Set(records.compactMap { try? Data(contentsOf: $0) }.filter { $0.count == 64 })
            if keys.count == 1, let key = keys.first {
                try key.write(to: peer, options: .atomic)
                try files.setAttributes([.posixPermissions: 0o600], ofItemAtPath: peer.path)
            }
        }
        return result
    }
}
