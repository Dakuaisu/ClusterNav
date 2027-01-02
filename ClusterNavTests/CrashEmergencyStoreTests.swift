import Foundation
import Testing
@testable import ClusterNav

@MainActor
struct CrashEmergencyStoreTests {
    @Test func spacesOutsideTheMedicalLineDoNotCountTowardsItsLimit() {
        let store = CrashEmergencyStore(directory: TestStorage.directory())
        let line = String(repeating: "x", count: 140)
        #expect(store.save(CrashEmergencyDetails(medicalLine: " \(line)\n")))
        #expect(store.details.medicalLine == line)
    }

    @Test func emergencyDetailsAreStoredLocallyAndPhoneNumbersAreNormalised() {
        let directory = TestStorage.directory()
        let store = CrashEmergencyStore(directory: directory)
        let details = CrashEmergencyDetails(emergencyNumber: "112", contactNumber: "+44 (20) 1234-5678",
                                            medicalLine: "Allergy", showMedicalOnLockScreen: true)
        #expect(store.save(details))
        let reopened = CrashEmergencyStore(directory: directory)
        #expect(reopened.details.emergencyNumber == "112" && reopened.details.contactNumber == "+442012345678")
        #expect(reopened.details.medicalLine == "Allergy" && reopened.details.showMedicalOnLockScreen)
        #expect(reopened.clear() && reopened.details == CrashEmergencyDetails())
    }

    @Test func invalidPhoneTextCannotReplaceSavedEmergencyDetails() {
        let store = CrashEmergencyStore(directory: TestStorage.directory())
        #expect(store.save(.init(emergencyNumber: "112", contactNumber: "", medicalLine: "", showMedicalOnLockScreen: false)))
        let before = store.details
        #expect(!store.save(.init(emergencyNumber: "112;tel:999", contactNumber: "", medicalLine: "", showMedicalOnLockScreen: false)))
        #expect(store.details == before && store.problem != nil)
    }

    @Test func anUnreadableRecordIsNotSilentlyOverwritten() throws {
        let directory = TestStorage.directory()
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let url = directory.appendingPathComponent("crash-emergency.json")
        try Data("not a record".utf8).write(to: url)
        let store = CrashEmergencyStore(directory: directory)
        #expect(!store.save(CrashEmergencyDetails()) && store.problem != nil)
        let remaining = try Data(contentsOf: url)
        #expect(remaining == Data("not a record".utf8))
    }
}
