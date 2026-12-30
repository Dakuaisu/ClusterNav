import Foundation
import RideCore
import SwiftUI

enum GarageFormat {
    static func number(_ value: Double) -> String {
        value.formatted(.number.precision(.fractionLength(0...2)))
    }

    /// As it can be typed: no grouping.
    static func editable(_ value: Double) -> String {
        value.formatted(.number.grouping(.never).precision(.fractionLength(0...3)))
    }

    static func currency(_ value: Double) -> String {
        guard let code = Locale.current.currency?.identifier else { return number(value) }
        return value.formatted(.currency(code: code))
    }

    static func parse(_ text: String) -> Double? {
        Double(text.replacingOccurrences(of: Locale.current.decimalSeparator ?? ".", with: "."))
    }
}

struct GarageBikeForm: Identifiable {
    let id = UUID()
    var linked: UUID?
    var name = ""
}

struct GarageBikeSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let form: GarageBikeForm
    @State private var name: String
    @State private var odometer = "0"
    @State private var problem: String?

    init(form: GarageBikeForm) {
        self.form = form
        _name = State(initialValue: form.name)
    }

    var body: some View {
        NavigationStack {
            Form {
                TextField("Bike name", text: $name).accessibilityIdentifier("garageBikeNameField")
                TextField("Odometer (km)", text: $odometer).keyboardType(.decimalPad)
                    .accessibilityIdentifier("garageBikeOdometerField")
                if let problem { Text(problem).foregroundStyle(.orange) }
            }
            .navigationTitle("Add a bike")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { save() }.accessibilityIdentifier("saveGarageBikeButton")
                }
            }
        }
    }

    private func save() {
        let title = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !title.isEmpty, let reading = GarageFormat.parse(odometer), reading.isFinite, reading >= 0 else {
            problem = "Enter a name and a valid odometer reading."
            return
        }
        let now = model.clock.wallNow
        let bike = GarageBike(name: title, linkedBikeID: form.linked, odometerKm: reading, odometerSetAt: now,
                              serviceItems: ServiceItem.defaults(lastDoneKm: reading, lastDoneAt: now))
        if model.garage.addBike(bike) { dismiss() } else { problem = model.garage.problem ?? "Couldn't add this bike." }
    }
}

struct GarageOdometerSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let bike: GarageBike
    @State private var reading: String
    @State private var problem: String?

    init(bike: GarageBike, estimate: Double) {
        self.bike = bike
        _reading = State(initialValue: String(estimate))
    }

    var body: some View {
        NavigationStack {
            Form {
                TextField("Odometer (km)", text: $reading).keyboardType(.decimalPad)
                    .accessibilityIdentifier("garageOdometerField")
                if let problem { Text(problem).foregroundStyle(.orange) }
            }
            .navigationTitle("Set odometer")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        guard let value = GarageFormat.parse(reading),
                              model.garage.setOdometer(value, on: bike.id, now: model.clock.wallNow) else {
                            problem = model.garage.problem ?? "Enter a valid odometer reading."
                            return
                        }
                        dismiss()
                    }
                    .accessibilityIdentifier("saveGarageOdometerButton")
                }
            }
        }
    }
}

struct GarageFuelSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let bike: GarageBike
    private let editing: FuelEntry?
    @State private var reading: String
    @State private var litres: String
    @State private var cost: String
    @State private var date: Date
    @State private var full: Bool
    @State private var problem: String?

    init(bike: GarageBike, estimate: Double) {
        (self.bike, editing) = (bike, nil)
        _reading = State(initialValue: String(estimate))
        _litres = State(initialValue: "")
        _cost = State(initialValue: "")
        _date = State(initialValue: Date())
        _full = State(initialValue: true)
    }

    init(bike: GarageBike, editing entry: FuelEntry) {
        (self.bike, editing) = (bike, entry)
        _reading = State(initialValue: GarageFormat.editable(entry.odometerKm))
        _litres = State(initialValue: GarageFormat.editable(entry.litres))
        _cost = State(initialValue: GarageFormat.editable(entry.cost))
        _date = State(initialValue: entry.date)
        _full = State(initialValue: entry.isFull)
    }

    var body: some View {
        NavigationStack {
            Form {
                TextField("Odometer (km)", text: $reading).keyboardType(.decimalPad)
                    .accessibilityIdentifier("garageFuelOdometerField")
                TextField("Litres", text: $litres).keyboardType(.decimalPad)
                    .accessibilityIdentifier("garageFuelLitresField")
                TextField("Cost", text: $cost).keyboardType(.decimalPad)
                    .accessibilityIdentifier("garageFuelCostField")
                Toggle("Full tank", isOn: $full).accessibilityIdentifier("garageFuelFullToggle")
                DatePicker("Date", selection: $date, displayedComponents: .date)
                    .accessibilityIdentifier("garageFuelDatePicker")
                if let problem { Text(problem).foregroundStyle(.orange) }
            }
            .navigationTitle(editing == nil ? "Add fuel" : "Edit fuel")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { save() }.accessibilityIdentifier("saveGarageFuelButton")
                }
            }
        }
    }

    private func save() {
        guard let odometer = GarageFormat.parse(reading), let litres = GarageFormat.parse(litres),
              let cost = GarageFormat.parse(cost) else {
            problem = "Enter the odometer, litres and cost."
            return
        }
        let entry = FuelEntry(id: editing?.id ?? UUID(), date: date, odometerKm: odometer, litres: litres, cost: cost, isFull: full)
        let saved = editing == nil ? model.garage.addFuel(entry, to: bike.id) : model.garage.updateFuel(entry, on: bike.id)
        if saved { return dismiss() }
        problem = model.garage.problem ?? (editing == nil ? "Check the amounts and use an odometer no lower than the previous entry."
            : "Check the amounts and use an odometer between the entries before and after.")
    }
}
