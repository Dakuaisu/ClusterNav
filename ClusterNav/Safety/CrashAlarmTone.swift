import Foundation

enum CrashAlarmTone {
    static func wav() -> Data {
        let rate: UInt32 = 8_000
        let count: UInt32 = 2_000
        let size = count * 2
        var data = Data("RIFF".utf8)
        append(size + 36, to: &data)
        data.append(contentsOf: "WAVEfmt ".utf8)
        append(UInt32(16), to: &data)
        append(UInt16(1), to: &data)
        append(UInt16(1), to: &data)
        append(rate, to: &data)
        append(rate * 2, to: &data)
        append(UInt16(2), to: &data)
        append(UInt16(16), to: &data)
        data.append(contentsOf: "data".utf8)
        append(size, to: &data)
        for index in 0..<Int(count) {
            let fraction = Double(index) / Double(rate)
            let fade = min(1, Double(index) / 160, Double(Int(count) - index) / 160)
            let sample = Int16((sin(2 * .pi * 900 * fraction) * fade * 20_000).rounded())
            append(sample, to: &data)
        }
        return data
    }

    private static func append<T: FixedWidthInteger>(_ number: T, to data: inout Data) {
        var value = number.littleEndian
        withUnsafeBytes(of: &value) { data.append(contentsOf: $0) }
    }
}
