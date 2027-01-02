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
        let input = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let decimal = Locale.current.decimalSeparator ?? "."
        let group = Locale.current.groupingSeparator ?? ""
        let parts = input.components(separatedBy: decimal)
        guard parts.count <= 2, input.allSatisfy({ $0.isWholeNumber || String($0) == decimal || String($0) == group }),
              parts.count == 1 || parts[1].allSatisfy(\.isWholeNumber) else { return nil }
        guard let value = try? Double(input, format: .number, lenient: false), value.isFinite else { return nil }
        return value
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
    @State private var nameProblem: String?
    @State private var odometerProblem: String?

    init(form: GarageBikeForm) {
        self.form = form
        _name = State(initialValue: form.name)
    }

    var body: some View {
        NavigationStack {
            Form {
                TextField("Bike name", text: $name).accessibilityIdentifier("garageBikeNameField")
                if let nameProblem { Text(nameProblem).foregroundStyle(RideTheme.warning) }
                VStack(alignment: .leading, spacing: 4) {
                    Text("Odometer (km)").font(.caption).foregroundStyle(.secondary).accessibilityHidden(true)
                    TextField("Odometer (km)", text: $odometer).keyboardType(.decimalPad)
                        .accessibilityIdentifier("garageBikeOdometerField")
                }
                if let odometerProblem { Text(odometerProblem).foregroundStyle(RideTheme.warning) }
                Text("Service intervals are suggestions. The last service is unknown until you record it.")
                    .font(.footnote).foregroundStyle(.secondary)
                if let problem { Text(problem).foregroundStyle(RideTheme.warning) }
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
        nameProblem = title.isEmpty ? "Enter a bike name." : nil
        let reading = GarageFormat.parse(odometer)
        odometerProblem = reading.map { $0.isFinite && $0 >= 0 } == true ? nil : "Enter a valid, non-negative odometer reading."
        guard nameProblem == nil, odometerProblem == nil, let reading else { return }
        let now = model.clock.wallNow
        let bike = GarageBike(name: title, linkedBikeID: form.linked, odometerKm: reading, odometerSetAt: now,
                              serviceItems: ServiceItem.defaults(lastDoneKm: reading, lastDoneAt: now))
        if model.garage.addBike(bike, baselineConfirmed: false) { dismiss() } else { problem = model.garage.problem ?? "Couldn't add this bike." }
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
        _reading = State(initialValue: GarageFormat.editable(estimate))
    }

    var body: some View {
        NavigationStack {
            Form {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Odometer (km)").font(.caption).foregroundStyle(.secondary).accessibilityHidden(true)
                    TextField("Odometer (km)", text: $reading).keyboardType(.decimalPad)
                        .accessibilityIdentifier("garageOdometerField")
                }
                if let problem { Text(problem).foregroundStyle(RideTheme.warning) }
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
    @State private var readingProblem: String?
    @State private var litresProblem: String?
    @State private var costProblem: String?

    init(bike: GarageBike, estimate: Double) {
        (self.bike, editing) = (bike, nil)
        _reading = State(initialValue: GarageFormat.editable(estimate))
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
                VStack(alignment: .leading, spacing: 4) {
                    Text("Odometer (km)").font(.caption).foregroundStyle(.secondary).accessibilityHidden(true)
                    TextField("Odometer (km)", text: $reading).keyboardType(.decimalPad)
                        .accessibilityIdentifier("garageFuelOdometerField")
                }
                if let readingProblem { Text(readingProblem).foregroundStyle(RideTheme.warning) }
                VStack(alignment: .leading, spacing: 4) {
                    Text("Litres").font(.caption).foregroundStyle(.secondary).accessibilityHidden(true)
                    TextField("Litres", text: $litres).keyboardType(.decimalPad)
                        .accessibilityIdentifier("garageFuelLitresField")
                }
                if let litresProblem { Text(litresProblem).foregroundStyle(RideTheme.warning) }
                VStack(alignment: .leading, spacing: 4) {
                    Text("Cost").font(.caption).foregroundStyle(.secondary).accessibilityHidden(true)
                    TextField("Cost", text: $cost).keyboardType(.decimalPad)
                        .accessibilityIdentifier("garageFuelCostField")
                }
                if let costProblem { Text(costProblem).foregroundStyle(RideTheme.warning) }
                Toggle("Full tank", isOn: $full).accessibilityIdentifier("garageFuelFullToggle")
                DatePicker("Date", selection: $date, in: ...model.clock.wallNow, displayedComponents: .date)
                    .accessibilityIdentifier("garageFuelDatePicker")
                Text("Two full fills are needed for an estimate. Costs use the phone's current currency and are not converted.")
                    .font(.footnote).foregroundStyle(.secondary)
                if let problem { Text(problem).foregroundStyle(RideTheme.warning) }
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
        let odometer = GarageFormat.parse(reading), litres = GarageFormat.parse(litres), cost = GarageFormat.parse(cost)
        readingProblem = odometer.map { $0.isFinite && $0 >= 0 } == true ? nil : "Enter a valid, non-negative odometer reading."
        litresProblem = litres.map { $0.isFinite && $0 > 0 } == true ? nil : "Enter litres greater than zero."
        costProblem = cost.map { $0.isFinite && $0 >= 0 } == true ? nil : "Enter a valid, non-negative cost."
        guard readingProblem == nil, litresProblem == nil, costProblem == nil,
              let odometer, let litres, let cost else { return }
        let entry = FuelEntry(id: editing?.id ?? UUID(), date: date, odometerKm: odometer, litres: litres, cost: cost, isFull: full)
        let now = model.clock.wallNow
        let saved = editing == nil ? model.garage.addFuel(entry, to: bike.id, now: now)
                                   : model.garage.updateFuel(entry, on: bike.id, now: now)
        if saved { return dismiss() }
        if let storageProblem = model.garage.problem { problem = storageProblem }
        else {
            readingProblem = editing == nil ? "The odometer cannot be lower than the previous entry."
                : "The odometer must be between the entries before and after."
        }
    }
}
