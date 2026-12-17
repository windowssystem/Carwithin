// Independent decoders. Wire format references: Fancy / NinebotDash ba7f780
// and patman15 / aiobmsble 76da167. See docs/multibrand-bms.md.
import Foundation

extension BMSReadOnlyProtocol {
    static let dalyQueries: [[UInt8]] = [
        withCRC([0xd2, 3, 0, 0, 0, 62]),
        withCRC([0x81, 3, 0, 0, 0, 64]),
        [0xa5, 0x80, 0x90, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0xbd]
    ]

    func drainTrialBoard(_ now: Double) -> [ANTBMSReading] {
        guard let command = pending else { buffer.removeAll(keepingCapacity: true); return [] }
        let header: [UInt8], length: Int
        switch (family, command) {
        case (.daly, 0): header = [0xd2, 3, 124]; length = 129
        case (.daly, 1): header = [0x51, 3, 128]; length = 133
        case (.daly, 2): header = [0xa5, 1, 0x90, 8]; length = 13
        case (.tianpower, 0x83), (.tianpower, 0x84):
            header = [0x55, 20, UInt8(command)]; length = 20
        default: buffer.removeAll(); return []
        }
        guard buffer.prefix(header.count).elementsEqual(header.prefix(buffer.count)) else {
            buffer.removeFirst()
            return []
        }
        guard buffer.count >= length else { return [] }
        let frame = Array(buffer.prefix(length))
        let x = BMSBytes(frame)
        let result: BMSValues?
        if family == .daly {
            let valid = command == 2
                ? frame.dropLast().reduce(UInt8(0), &+) == frame.last
                : Self.withCRC(Array(frame.dropLast(2))) == frame
            result = valid ? dalyStatus(x, variant: command) : nil
        } else {
            result = frame.last == 0xaa ? tianpowerBlock(x, command: command, now: now) : nil
        }
        guard let result else { buffer.removeFirst(); return [] }
        buffer.removeFirst(length)
        complete(now: now)
        if family == .daly {
            dalyVariant = command
        } else {
            step = (step + 1) % 4
            if command == 0x84 {
                // A capacity reply alone cannot confirm selection or refresh live telemetry.
                values = result
                auxiliaryAt = now
                return []
            }
        }
        return [result.reading(family)]
    }

    private func dalyStatus(_ x: BMSBytes, variant: Int) -> BMSValues? {
        let classic = variant == 2
        let offset = classic ? 4 : (variant == 0 ? 83 : 115)
        let voltage = Double(x.be16(offset)) / 10
        let rawCurrent = x.be16(classic ? 8 : offset + 2)
        let charge = x.be16(classic ? 10 : offset + 4)
        guard (1...250).contains(voltage), rawCurrent <= 60000, charge <= 1000 else { return nil }
        let current = Double(rawCurrent - 30000) / 10
        var status = BMSValues()
        status.voltage = voltage
        status.current = current
        status.power = Int((voltage * current).rounded())
        status.soc = Int((Double(charge) / 10).rounded())
        status.details["协议"] = ["D2", "81", "A5"][variant]
        if classic { return status }

        let cells = x.be16(variant == 0 ? 101 : 123)
        let sensors = x.be16(variant == 0 ? 103 : 125)
        guard cells <= (variant == 0 ? 32 : 48), sensors <= 8 else { return nil }
        status.cells = (0..<cells).map { index in
            let mv = x.be16(3 + index * 2)
            return (500...5500).contains(mv) ? Double(mv) / 1000 : nil
        }
        status.temperatures = (0..<sensors).map { index in
            let raw = x.be16((variant == 0 ? 67 : 99) + index * 2)
            return raw <= 190 ? Double(raw - 40) : nil
        }
        if variant == 0 {
            if x.be16(99) != 0xffff { status.remaining = Double(x.be16(99)) / 10 }
            if x.be16(105) != 0xffff { status.details["循环次数"] = String(x.be16(105)) }
        }
        return status
    }

    private func tianpowerBlock(_ x: BMSBytes, command: Int, now: Double) -> BMSValues? {
        if command == 0x84 {
            let capacity = x.be16(5), remaining = x.be16(7)
            guard (1...16).contains(x.u8(3)), x.u8(4) <= 6,
                  (1..<0xffff).contains(capacity), remaining <= capacity else { return nil }
            var auxiliary = BMSValues()
            auxiliary.capacity = Double(capacity) / 100
            auxiliary.remaining = Double(remaining) / 100
            if x.be16(9) != 0xffff { auxiliary.details["循环次数"] = String(x.be16(9)) }
            return auxiliary
        }
        let voltage = Double(x.be16(5)) / 100
        let current = Double(x.bi16(13)) / 100
        guard x.be16(3) <= 100, (1...250).contains(voltage) else { return nil }
        var status = now - auxiliaryAt < 6 ? values : BMSValues()
        status.voltage = voltage
        status.soc = x.be16(3)
        status.current = current
        status.power = Int((voltage * current).rounded())
        if (-500...1500).contains(x.bi16(9)) { status.temperatures = [Double(x.bi16(9)) / 10] }
        if (-500...1500).contains(x.bi16(11)) { status.mos = Double(x.bi16(11)) / 10 }
        if x.be16(17) <= 100 { status.soh = x.be16(17) }
        return status
    }
}
