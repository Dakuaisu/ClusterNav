import RideCore
import SwiftUI

struct GarageView: View {
    @Environment(AppModel.self) private var model
    @State private var bikeForm: GarageBikeForm?
    @State private var showingOdometer = false
    @State private var showingFuel = false
    @State private var editingFuel: FuelEntry?
    @State private var removingFuel: FuelEntry?
    @State private var renaming = false
    @State private var newName = ""
    @State private var confirmingRemoval = false
    @State private var showingService = false
    @State private var confirmingDiscard = false

    var body: some View {
        List {
            Group {
                if let problem = model.garage.problem {
                    Section {
                        Label(problem, systemImage: "exclamationmark.triangle").foregroundStyle(.orange)
                        if model.garage.isDiscardable {
                            Button("Discard stored garage", role: .destructive) { confirmingDiscard = true }
                        }
                    }
                }
                if model.garage.dueCount(now: model.clock.wallNow) > 0 {
                    Section {
                        Label("Service is due or coming up", systemImage: "wrench.and.screwdriver")
                            .accessibilityIdentifier("garageDueSummary")
                    }
                }
                if let bike = model.garage.selectedBike {
                    bikeSections(bike)
                } else if !model.garage.isBlocked {
                    Section { Text("No bikes in your garage yet.").foregroundStyle(.secondary) }
                }
                Section {
                    Button("Add a bike", systemImage: "plus") { bikeForm = GarageBikeForm() }
                        .accessibilityIdentifier("addGarageBikeButton")
                    if let id = model.bike.rememberedBikeID,
                       !model.garage.bikes.contains(where: { $0.linkedBikeID == id }) {
                        let name = model.bike.rememberedBikeName ?? "your bike"
                        Button("Add \(name) to your garage") { bikeForm = GarageBikeForm(linked: id, name: name) }
                            .accessibilityIdentifier("addLinkedGarageBikeButton")
                    }
                }
                .disabled(model.garage.isBlocked || model.garage.bikes.count >= GarageStore.maxBikes)
                Section {
                    NavigationLink {
                        VaultView()
                    } label: {
                        Label("Documents", systemImage: "doc.text")
                    }
                    .accessibilityIdentifier("garageDocumentsLink")
                }
                Section {
                    Toggle("Service reminders", isOn: Binding(get: { model.garageReminders.enabled }, set: { on in
                        Task { await model.garageReminders.setEnabled(on, now: model.clock.wallNow) }
                    }))
                    .accessibilityIdentifier("serviceRemindersToggle")
                    if let problem = model.garageReminders.problem { Text(problem).foregroundStyle(.secondary) }
                } footer: {
                    Text("Optional local reminders are quiet and never spoken during a ride.")
                }
            }
            .listRowBackground(RideTheme.card)
        }
        .rideListStyle()
        .navigationTitle("Garage")
        .sheet(item: $bikeForm) { GarageBikeSheet(form: $0) }
        .sheet(isPresented: $showingOdometer) {
            if let bike = model.garage.selectedBike {
                GarageOdometerSheet(bike: bike, estimate: model.garage.estimatedOdometer(for: bike.id) ?? bike.odometerKm)
            }
        }
        .sheet(isPresented: $showingFuel) {
            if let bike = model.garage.selectedBike {
                GarageFuelSheet(bike: bike, estimate: model.garage.estimatedOdometer(for: bike.id) ?? bike.odometerKm)
            }
        }
        .sheet(item: $editingFuel) { entry in
            if let bike = model.garage.selectedBike { GarageFuelSheet(bike: bike, editing: entry) }
        }
        .alert("Delete this fuel entry?", isPresented: Binding(get: { removingFuel != nil }, set: { if !$0 { removingFuel = nil } }), presenting: removingFuel) { entry in
            Button("Delete", role: .destructive) {
                if let bike = model.garage.selectedBike { model.garage.removeFuel(entry.id, from: bike.id) }
            }
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("The odometer stays as it is. Use Set odometer if it is wrong.")
        }
        .alert("Rename bike", isPresented: $renaming) {
            TextField("Bike name", text: $newName)
            Button("Save") {
                if let bike = model.garage.selectedBike {
                    model.garage.renameBike(bike.id, to: newName.trimmingCharacters(in: .whitespacesAndNewlines))
                }
            }
            Button("Cancel", role: .cancel) {}
        }
        .alert("Delete \(model.garage.selectedBike?.name ?? "bike")?", isPresented: $confirmingRemoval) {
            Button("Delete", role: .destructive) {
                if let bike = model.garage.selectedBike { model.garage.removeBike(bike.id) }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This removes its service and fuel records from this phone. Your documents and the dashboard connection stay.")
        }
        .sheet(isPresented: $showingService) {
            if let bike = model.garage.selectedBike {
                GarageServiceSheet(bike: bike, estimate: model.garage.estimatedOdometer(for: bike.id) ?? bike.odometerKm)
            }
        }
        .alert("Discard stored garage?", isPresented: $confirmingDiscard) {
            Button("Discard", role: .destructive) { model.garage.discardStored() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This removes the stored bikes, service items and fuel entries from this phone.")
        }
    }

    @ViewBuilder private func bikeSections(_ bike: GarageBike) -> some View {
        Section {
            Picker("Bike", selection: Binding(get: { model.garage.selectedBikeID ?? bike.id },
                                               set: { _ = model.garage.selectBike($0) })) {
                ForEach(model.garage.bikes) { Text($0.name).tag($0.id) }
            }
            .accessibilityIdentifier("garageBikePicker")
            LabeledContent("Estimated odometer", value: "\(GarageFormat.number(model.garage.estimatedOdometer(for: bike.id) ?? bike.odometerKm)) km")
            Button("Set odometer") { showingOdometer = true }
                .accessibilityIdentifier("setGarageOdometerButton")
            Button("Rename") { (newName, renaming) = (bike.name, true) }
                .accessibilityIdentifier("renameGarageBikeButton")
            Button("Delete bike", role: .destructive) { confirmingRemoval = true }
                .accessibilityIdentifier("deleteGarageBikeButton")
        } footer: {
            Text("Distance is estimated from GPS, not read from the bike. Set the odometer to correct it.")
        }
        Section("Service") {
            ForEach(bike.serviceItems) { item in GarageServiceRow(bike: bike, item: item) }
            Button("Add a service", systemImage: "plus") { showingService = true }
                .disabled(bike.serviceItems.count >= GarageStore.maxServiceItems)
                .accessibilityIdentifier("addGarageServiceButton")
        }
        Section("Fuel") {
            if let average = bike.recentFuelAverage {
                Text("\(GarageFormat.number(average.kilometresPerLitre)) km/L · \(GarageFormat.currency(average.costPerKilometre))/km")
                    .accessibilityIdentifier("garageConsumption")
            }
            ForEach(bike.fuelEntries.reversed()) { entry in
                HStack {
                    VStack(alignment: .leading) {
                        Text(entry.date, style: .date)
                        Text("\(GarageFormat.number(entry.odometerKm)) km · \(GarageFormat.number(entry.litres)) L · \(GarageFormat.currency(entry.cost))\(entry.isFull ? " · full" : "")")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                    Spacer()
                    RowMenu(name: "fuel at \(GarageFormat.number(entry.odometerKm)) km") {
                        Button("Edit", systemImage: "pencil") { editingFuel = entry }
                        Button("Delete", systemImage: "trash", role: .destructive) { removingFuel = entry }
                    }
                }
            }
            Button("Add fuel", systemImage: "plus") { showingFuel = true }
                .disabled(bike.fuelEntries.count >= GarageStore.maxFuelEntries)
                .accessibilityIdentifier("addGarageFuelButton")
        }
    }
}

private struct GarageServiceRow: View {
    @Environment(AppModel.self) private var model
    let bike: GarageBike
    let item: ServiceItem

    var body: some View {
        let reading = model.garage.estimatedOdometer(for: bike.id) ?? bike.odometerKm
        let status = item.status(odometerKm: reading, now: model.clock.wallNow)
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                VStack(alignment: .leading) {
                    Text(item.kind.title)
                    Text(status == .overdue ? "Overdue" : status == .dueSoon ? "Due soon" : "Up to date")
                        .font(.caption).foregroundStyle(status == .fine ? Color.secondary : Color.orange)
                }
                Spacer()
                Button("Done") { model.garage.completeService(item.id, on: bike.id, now: model.clock.wallNow) }
                    .accessibilityIdentifier("garageServiceDone-\(item.id.uuidString)")
                    .buttonStyle(.borderless)
                RowMenu(name: item.kind.title) {
                    Button("Delete", systemImage: "trash", role: .destructive) { model.garage.removeService(item.id, from: bike.id) }
                }
            }
            if item.kind == .engineOil {
                Stepper(value: Binding(get: { Int(item.everyKm ?? 5_000) },
                                       set: { _ = model.garage.setOilInterval(Double($0), service: item.id, on: bike.id) }),
                        in: 3_000...5_000, step: 500) {
                    Text("Every \(Int(item.everyKm ?? 5_000)) km").font(.caption).foregroundStyle(.secondary)
                }
                .accessibilityIdentifier("garageOilIntervalStepper")
            }
        }
    }
}
