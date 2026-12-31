import Darwin
import Foundation

enum MotionUptimeClock {
    static func read() -> TimeInterval? {
        var value = timespec()
        let status = clock_gettime(CLOCK_UPTIME_RAW, &value)
        return seconds(status: status, seconds: Int64(value.tv_sec), nanoseconds: Int64(value.tv_nsec))
    }

    static func seconds(status: Int32, seconds: Int64, nanoseconds: Int64) -> TimeInterval? {
        guard status == 0, seconds >= 0, (0..<1_000_000_000).contains(nanoseconds) else { return nil }
        return TimeInterval(seconds) + TimeInterval(nanoseconds) / 1_000_000_000
    }
}
