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
    @State private var nameProblem: String?
    @State private var intervalProblem: String?

    var body: some View {
        NavigationStack {
            Form {
                TextField("Service name", text: $name).accessibilityIdentifier("garageServiceNameField")
                if let nameProblem { Text(nameProblem).foregroundStyle(RideTheme.warning) }
                TextField("Every km (optional)", text: $kilometres).keyboardType(.decimalPad)
                    .accessibilityIdentifier("garageServiceKilometresField")
                TextField("Every days (optional)", text: $days).keyboardType(.numberPad)
                    .accessibilityIdentifier("garageServiceDaysField")
                if let intervalProblem { Text(intervalProblem).foregroundStyle(RideTheme.warning) }
                Text("The last service is unknown until you record its date and odometer.")
                    .font(.footnote).foregroundStyle(.secondary)
                if let problem { Text(problem).foregroundStyle(RideTheme.warning) }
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
        nameProblem = title.isEmpty ? "Enter a service name." : nil
        let intervalsValid = (distance != nil || interval != nil)
            && (kilometres.isEmpty || distance.map { $0.isFinite && $0 > 0 } == true)
            && (days.isEmpty || interval.map { $0 > 0 } == true)
        intervalProblem = intervalsValid ? nil : "Enter at least one positive distance or day interval."
        guard nameProblem == nil, intervalProblem == nil else { return }
        let item = ServiceItem(kind: .named(title), everyKm: distance, everyDays: interval,
                               lastDoneKm: estimate, lastDoneAt: model.clock.wallNow)
        if model.garage.addService(item, to: bike.id, baselineConfirmed: false) { dismiss() }
        else { problem = model.garage.problem ?? "Couldn't add this service." }
    }
}

struct GarageRecordServiceSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let bike: GarageBike
    let item: ServiceItem
    @State private var date: Date
    @State private var reading: String
    @State private var problem: String?

    init(bike: GarageBike, item: ServiceItem, estimate: Double, now: Date) {
        self.bike = bike
        self.item = item
        _date = State(initialValue: now)
        _reading = State(initialValue: GarageFormat.editable(estimate))
    }

    var body: some View {
        NavigationStack {
            Form {
                LabeledContent("Service", value: item.kind.title)
                DatePicker("Date", selection: $date, in: ...model.clock.wallNow, displayedComponents: .date)
                    .accessibilityIdentifier("garageServiceDate")
                VStack(alignment: .leading, spacing: 4) {
                    Text("Odometer (km)").font(.caption).foregroundStyle(.secondary).accessibilityHidden(true)
                    TextField("Odometer (km)", text: $reading).keyboardType(.decimalPad)
                        .accessibilityIdentifier("garageServiceOdometer")
                }
                Text("The reading is estimated. Check the bike's meter.").font(.footnote).foregroundStyle(.secondary)
                if let problem { Text(problem).foregroundStyle(RideTheme.warning) }
            }
            .navigationTitle("Record service")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        guard let odometer = GarageFormat.parse(reading), odometer.isFinite, odometer >= 0 else {
                            problem = "Enter a valid, non-negative service odometer."
                            return
                        }
                        if model.garage.completeService(item.id, on: bike.id, now: date, odometer: odometer) { dismiss() }
                        else { problem = model.garage.problem ?? "Couldn't record this service." }
                    }
                    .accessibilityIdentifier("saveGarageServiceRecord")
                }
            }
        }
    }
}
