import Foundation
import RideCore
import SwiftUI

struct GarageServiceSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let bike: GarageBike
    let estimate: Double
    @State private var name = ""
    @State private var kilometres = ""
    @State private var days = ""
    @State private var problem: String?

    var body: some View {
        NavigationStack {
            Form {
                TextField("Service name", text: $name).accessibilityIdentifier("garageServiceNameField")
                TextField("Every km (optional)", text: $kilometres).keyboardType(.decimalPad)
                    .accessibilityIdentifier("garageServiceKilometresField")
                TextField("Every days (optional)", text: $days).keyboardType(.numberPad)
                    .accessibilityIdentifier("garageServiceDaysField")
                if let problem { Text(problem).foregroundStyle(.orange) }
            }
            .navigationTitle("Add a service")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { save() }.accessibilityIdentifier("saveGarageServiceButton")
                }
            }
        }
    }

    private func save() {
        let title = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let distance = kilometres.isEmpty ? nil : GarageFormat.parse(kilometres)
        let interval = days.isEmpty ? nil : Int(days)
        guard !title.isEmpty, distance != nil || interval != nil,
              kilometres.isEmpty || distance.map({ $0.isFinite && $0 > 0 }) == true,
              days.isEmpty || interval.map({ $0 > 0 }) == true else {
            problem = "Enter a name and at least one positive interval."
            return
        }
        let item = ServiceItem(kind: .named(title), everyKm: distance, everyDays: interval,
                               lastDoneKm: estimate, lastDoneAt: model.clock.wallNow)
        if model.garage.addService(item, to: bike.id) { dismiss() }
        else { problem = model.garage.problem ?? "Couldn't add this service." }
    }
}
