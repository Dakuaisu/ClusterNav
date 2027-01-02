import Foundation
import Observation

struct CrashEmergencyDetails: Codable, Equatable {
    var emergencyNumber = "112"
    var contactNumber = ""
    var medicalLine = ""
    var showMedicalOnLockScreen = false
}

@MainActor
@Observable
final class CrashEmergencyStore {
    private(set) var details = CrashEmergencyDetails()
    private(set) var problem: String?
    @ObservationIgnored private let record: RecordFile<CrashEmergencyDetails>

    init(directory: URL) {
        record = RecordFile(directory: directory, name: "crash-emergency.json", schemaVersion: 1, maxBytes: 10_000)
        do { details = try record.load() ?? CrashEmergencyDetails() }
        catch { problem = "Emergency details can't be read. They have not been overwritten." }
    }

    /// True when the details, unreadable before the first unlock, can be read now.
    func reopen() -> Bool {
        guard record.isUnavailable, let saved = try? record.load() else { return false }
        (details, problem) = (saved, nil)
        return true
    }

    @discardableResult
    func save(_ value: CrashEmergencyDetails) -> Bool {
        let line = value.medicalLine.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let emergency = Self.number(value.emergencyNumber, allowsEmpty: false),
              let contact = Self.number(value.contactNumber, allowsEmpty: true),
              line.count <= 140 else {
            problem = "Use phone numbers and a medical line of at most 140 characters."
            return false
        }
        var cleaned = value
        cleaned.emergencyNumber = emergency
        cleaned.contactNumber = contact
        cleaned.medicalLine = line
        do {
            try record.save(cleaned)
            details = cleaned
            problem = record.backupExclusionFailed ? "Saved, but the phone couldn't exclude these details from backups." : nil
            return true
        } catch {
            problem = "Emergency details couldn't be saved. Existing data was kept."
            return false
        }
    }

    @discardableResult
    func clear() -> Bool {
        do {
            try record.delete()
            details = CrashEmergencyDetails()
            problem = nil
            return true
        } catch {
            problem = "Emergency details couldn't be removed."
            return false
        }
    }

    private static func number(_ text: String, allowsEmpty: Bool) -> String? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { return allowsEmpty ? "" : nil }
        var result = ""
        for scalar in trimmed.unicodeScalars {
            if (48...57).contains(scalar.value) { result.unicodeScalars.append(scalar) }
            else if scalar == "+", result.isEmpty { result.append("+") }
            else if " ()-.".unicodeScalars.contains(scalar) { continue }
            else { return nil }
        }
        let digits = result.filter { $0 != "+" }
        return (2...20).contains(digits.count) ? result : nil
    }
}
