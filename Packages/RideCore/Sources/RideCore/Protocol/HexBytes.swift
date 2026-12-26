/// Hex input and output for the Bluetooth console.
public enum HexBytes {
    /// Accepts "11 47 00", "0x11,0x47", "114700"; nil for half a byte or other characters.
    public static func parse(_ text: String) -> [UInt8]? {
        let groups = text.lowercased().split { $0.isWhitespace || ",:-".contains($0) }.map { $0.hasPrefix("0x") ? $0.dropFirst(2) : $0 }
        guard groups.allSatisfy({ !$0.isEmpty && $0.count % 2 == 0 && $0.allSatisfy { $0.isASCII && $0.isHexDigit } }) else { return nil }
        let digits = groups.joined()
        guard !digits.isEmpty else { return nil }
        var bytes: [UInt8] = []
        var index = digits.startIndex
        while index < digits.endIndex {
            let next = digits.index(index, offsetBy: 2)
            guard let byte = UInt8(digits[index..<next], radix: 16) else { return nil }
            bytes.append(byte)
            index = next
        }
        return bytes
    }

    public static func format(_ bytes: [UInt8], grouping: Int = 1) -> String {
        bytes.enumerated().map { offset, byte in
            let text = String(byte, radix: 16, uppercase: true)
            let padded = text.count == 1 ? "0" + text : text
            return offset > 0 && offset % max(grouping, 1) == 0 ? " " + padded : padded
        }.joined()
    }
}
