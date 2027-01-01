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
    @State private var showsAllFuel = false
    private static let recentFills = 3
    @State private var confirmingDiscard = false

    var body: some View {
        List {
            Group {
                if let problem = model.garage.problem {
                    Section {
                        Label(problem, systemImage: "exclamationmark.triangle").foregroundStyle(RideTheme.warning)
                        if model.garage.isDiscardable {
                            Button("Discard stored garage", role: .destructive) { confirmingDiscard = true }
                        }
                    }
                }
                if model.garage.dueCount(now: model.clock.wallNow) > 0 {
                    Section {
                        Label("Service due or coming up: \(bikesNeedingService)", systemImage: "wrench.and.screwdriver")
                            .accessibilityIdentifier("garageDueSummary")
                    }
                }
                if let bike = model.garage.selectedBike {
                    bikeSections(bike)
                } else if !model.garage.isBlocked {
                    Section { Text("No bikes in your garage yet.").foregroundStyle(.secondary) }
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
                if let bike = model.garage.selectedBike {
                    Section("Manage \(bike.name)") {
                        Button("Rename") { (newName, renaming) = (bike.name, true) }
                            .accessibilityIdentifier("renameGarageBikeButton")
                        Button("Delete bike", role: .destructive) { confirmingRemoval = true }
                            .accessibilityIdentifier("deleteGarageBikeButton")
                    }
                }
                if model.garage.bikes.count >= GarageStore.maxBikes {
                    Text("The garage holds up to \(GarageStore.maxBikes) bikes.").font(.footnote).foregroundStyle(.secondary)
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

    private var bikesNeedingService: String {
        model.garage.bikes.filter { bike in
            let reading = model.garage.estimatedOdometer(for: bike.id) ?? bike.odometerKm
            return bike.serviceItems.contains {
                model.garage.isServiceBaselineKnown($0.id) && $0.status(odometerKm: reading, now: model.clock.wallNow) != .fine
            }
        }.map(\.name).joined(separator: ", ")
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
        } footer: {
            Text("Distance is estimated from GPS, not read from the bike. Set the odometer to correct it.")
        }
        Section {
            Button("Add fuel", systemImage: "plus") { showingFuel = true }
                .disabled(bike.fuelEntries.count >= GarageStore.maxFuelEntries)
                .accessibilityIdentifier("addGarageFuelButton")
            if let average = bike.recentFuelAverage {
                Text("Estimated \(GarageFormat.number(average.kilometresPerLitre)) km/L · \(GarageFormat.currency(average.costPerKilometre))/km · \(min(bike.tanks.count, 5)) full-to-full \(min(bike.tanks.count, 5) == 1 ? "interval" : "intervals")")
                    .accessibilityIdentifier("garageConsumption")
            } else {
                Text("Add two full fills to estimate consumption.").foregroundStyle(.secondary)
            }
            ForEach(bike.fuelEntries.suffix(showsAllFuel ? bike.fuelEntries.count : Self.recentFills).reversed()) { entry in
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
            if bike.fuelEntries.count > Self.recentFills {
                Button(showsAllFuel ? "Show fewer" : "Show all \(bike.fuelEntries.count) fills") { showsAllFuel.toggle() }
                    .accessibilityIdentifier("showAllFuelButton")
            }
        } header: {
            Text("Fuel")
        } footer: {
            Text("Estimates use up to five full-to-full intervals, including partial fills. Costs use the phone's current currency; past amounts are not converted. Up to \(GarageStore.maxFuelEntries) entries per bike.")
        }
        Section {
            ForEach(bike.serviceItems) { item in GarageServiceRow(bike: bike, item: item) }
            Button("Add a service", systemImage: "plus") { showingService = true }
                .disabled(bike.serviceItems.count >= GarageStore.maxServiceItems)
                .accessibilityIdentifier("addGarageServiceButton")
        } header: {
            Text("Service")
        } footer: {
            Text("Intervals are suggestions, not a service history. Older records are unchanged, but need a confirmed date and odometer before due estimates or reminders. Check your motorcycle's maintenance schedule. Up to \(GarageStore.maxServiceItems) services per bike.")
        }
    }
}

private struct GarageServiceRow: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let bike: GarageBike
    let item: ServiceItem
    @State private var recording = false
    @State private var confirmingDelete = false

    var body: some View {
        let reading = model.garage.estimatedOdometer(for: bike.id) ?? bike.odometerKm
        let status = item.status(odometerKm: reading, now: model.clock.wallNow)
        let layout = dynamicTypeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout())
        VStack(alignment: .leading, spacing: 6) {
            layout {
                VStack(alignment: .leading) {
                    Text(item.kind.title)
                        .fixedSize(horizontal: false, vertical: true)
                    Text(!model.garage.isServiceBaselineKnown(item.id) ? "Last service unknown"
                         : status == .overdue ? "Overdue" : status == .dueSoon ? "Due soon" : "Up to date")
                        .font(.caption).foregroundStyle(!model.garage.isServiceBaselineKnown(item.id) || status == .fine ? Color.secondary : RideTheme.warning)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if !dynamicTypeSize.isAccessibilitySize { Spacer() }
                HStack {
                    Button { recording = true } label: { Text("Record").accessibilityLabel("Record service") }
                        .frame(minHeight: RideTheme.parkedTarget)
                        .accessibilityIdentifier("garageServiceDone-\(item.id.uuidString)")
                        .buttonStyle(.borderless)
                    if dynamicTypeSize.isAccessibilitySize { Spacer() }
                    RowMenu(name: item.kind.title) {
                        Button("Delete", systemImage: "trash", role: .destructive) { confirmingDelete = true }
                    }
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
        .sheet(isPresented: $recording) {
            GarageRecordServiceSheet(bike: bike, item: item, estimate: reading, now: model.clock.wallNow)
        }
        .alert("Delete \(item.kind.title)?", isPresented: $confirmingDelete) {
            Button("Delete", role: .destructive) { model.garage.removeService(item.id, from: bike.id) }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This removes this service reminder from \(bike.name).")
        }
    }
}
