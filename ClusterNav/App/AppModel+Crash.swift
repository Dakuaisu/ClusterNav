import Foundation

extension AppModel {
    func updateCrashPresentation() {
        updateCompanion()
        let details = crashEmergency.details
        let isReal = crashWatch.incident.map { !$0.rehearsal } ?? false
        let line = details.showMedicalOnLockScreen && isReal && !details.medicalLine.isEmpty ? details.medicalLine : nil
        liveActivity.setMedicalLine(line)
    }

    @discardableResult
    func saveCrashEmergencyDetails(_ details: CrashEmergencyDetails) -> Bool {
        let saved = crashEmergency.save(details)
        if saved { updateCrashPresentation() }
        return saved
    }

    @discardableResult
    func clearCrashEmergencyDetails() -> Bool {
        let cleared = crashEmergency.clear()
        if cleared { updateCrashPresentation() }
        return cleared
    }
}
