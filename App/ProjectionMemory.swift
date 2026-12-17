import Darwin
import Foundation

/// 进程物理内存占用。采样失败时不报告数值。
enum ProjectionMemory {
    static func footprintMiB() -> Int? {
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
        let result = withUnsafeMutablePointer(to: &info) { pointer in
            pointer.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
                task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count)
            }
        }
        guard result == KERN_SUCCESS else { return nil }
        return Int(info.phys_footprint / 1_048_576)
    }
}

/// AE6 Pro only. Never infer pressure from virtual address space or restart a running session.
struct AE6CachePressure {
    private var previousHigh: TimeInterval?
    private var lastTrim = -Double.infinity

    mutating func shouldTrim(footprintMiB: Int?, now: TimeInterval) -> Bool {
        guard let footprintMiB, footprintMiB >= 1200, now - lastTrim >= 90 else {
            previousHigh = nil
            return false
        }
        guard let previousHigh, now - previousHigh <= 25 else {
            self.previousHigh = now
            return false
        }
        guard now - previousHigh >= 9 else { return false }
        recordTrim(at: now)
        return true
    }

    mutating func recordTrim(at now: TimeInterval) {
        previousHigh = nil
        lastTrim = now
    }
}
