import CarPlay
import Foundation
import RideCore
import UIKit

@MainActor
final class CarPlayTemplateSurface: NSObject, CarPlaySurface, CPMapTemplateDelegate {
    private static let crashHideExplanation = "Hide does not stop the countdown."
    weak var delegate: (any CarPlaySurfaceDelegate)?
    private let interface: CPInterfaceController
    private let mapController: CarPlayMapController
    private let template = CPMapTemplate()
    private var placesEnabled = true
    private var cancelEnabled = false
    private var previewModel: CarPlayTrip?
    private var previewTrip: CPTrip?
    private var changingPlaces = false
    private var previewVisible = false
    private var activeTrip: CPTrip?
    private var navigation: CPNavigationSession?
    private var maneuver: CPManeuver?
    private var maneuverStep: GuidanceStep?
    private var maneuverText: String?
    private var maneuverSymbol: String?

    private var alerts = CarPlayAlertQueue()
    private var crash: CompanionCrashAlert?
    private var suppressedCrash: UUID?
    private var showingAlert: CPNavigationAlert?
    private var showingCrash: UUID?
    private var showingUrgent = false
    private var dismissingAlert = false

    private lazy var placesButton = CPBarButton(title: "Places") { [weak self] _ in self?.delegate?.showDestinations() }
    private lazy var cancelButton = CPBarButton(title: "End") { [weak self] _ in self?.delegate?.cancelRoute() }
    private lazy var donePanning = CPBarButton(title: "Done") { [weak self] _ in self?.template.dismissPanningInterface(animated: true) }

    init(interface: CPInterfaceController, mapController: CarPlayMapController) {
        self.interface = interface
        self.mapController = mapController
        super.init()
        template.mapDelegate = self
        template.mapButtons = [button("location.north.fill") { $0.mapController.recenter() },
                               button("plus") { $0.mapController.zoom(by: 0.6) },
                               button("minus") { $0.mapController.zoom(by: 1.6) },
                               button("arrow.up.left.and.arrow.down.right") { $0.template.showPanningInterface(animated: true) }]
        updateButtons()
    }

    func installRoot(completion: @escaping (Bool) -> Void) {
        interface.setRootTemplate(template, animated: false) { success, _ in completion(success) }
    }

    func setControls(placesEnabled: Bool, cancelEnabled: Bool) {
        self.placesEnabled = placesEnabled
        self.cancelEnabled = cancelEnabled
        if !placesEnabled { closePlaces() }
        updateButtons()
    }

    private func updateButtons() {
        placesButton.isEnabled = placesEnabled
        template.leadingNavigationBarButtons = [placesButton]
        var trailing: [CPBarButton] = []
        if template.isPanningInterfaceVisible { trailing.append(donePanning) }
        if cancelEnabled { trailing.append(cancelButton) }
        template.trailingNavigationBarButtons = trailing
    }

    private func button(_ symbol: String, action: @escaping (CarPlayTemplateSurface) -> Void) -> CPMapButton {
        let button = CPMapButton { [weak self] _ in if let self { action(self) } }
        button.image = UIImage(systemName: symbol)
        return button
    }

    private func closePlaces() {
        guard !changingPlaces, interface.topTemplate is CPListTemplate else { return }
        changingPlaces = true
        interface.popToRootTemplate(animated: false) { [weak self] _, _ in self?.changingPlaces = false }
    }

    func showPlaces(_ sections: [CarPlayPlaceSection]) {
        guard placesEnabled, !changingPlaces, interface.topTemplate === template else { return }
        var remaining = CPListTemplate.maximumItemCount
        var result: [CPListSection] = []
        for section in sections.prefix(CPListTemplate.maximumSectionCount) where remaining > 0 {
            let places = Array(section.places.prefix(remaining))
            remaining -= places.count
            let items = places.map { place in
                let item = CPListItem(text: place.title, detailText: nil)
                item.handler = { [weak self] _, completion in
                    completion()
                    guard let self, placesEnabled, !changingPlaces, interface.topTemplate is CPListTemplate else { return }
                    closePlaces()
                    delegate?.selectDestination(place.destination)
                }
                return item
            }
            if !items.isEmpty { result.append(CPListSection(items: items, header: section.title, sectionIndexTitle: nil)) }
        }
        if result.isEmpty {
            let empty = CPListItem(text: "No saved places or routes", detailText: nil)
            empty.isEnabled = false
            result = [CPListSection(items: [empty])]
        }
        changingPlaces = true
        interface.pushTemplate(CPListTemplate(title: "Places", sections: result), animated: true) { [weak self] _, _ in
            guard let self else { return }
            changingPlaces = false
            if !placesEnabled { closePlaces() }
        }
    }

    func showPreview(_ trip: CarPlayTrip) {
        let built = CarPlayTripBuilder.make(trip)
        previewModel = trip
        previewTrip = built
        previewVisible = true
        template.showTripPreviews([built], textConfiguration: nil)
        if let first = trip.choices.first {
            template.updateEstimates(estimates(metres: first.distanceMetres, seconds: first.expectedSeconds), for: built)
        }
    }

    func hidePreview() {
        previewVisible = false
        template.hideTripPreviews()
    }

    func beginGuidance(_ trip: CarPlayTrip) {
        let built = previewModel == trip ? previewTrip ?? CarPlayTripBuilder.make(trip) : CarPlayTripBuilder.make(trip)
        activeTrip = built
        navigation = template.startNavigationSession(for: built)
        maneuver = nil
        maneuverStep = nil
        maneuverText = nil
        maneuverSymbol = nil
    }

    func updateGuidance(_ snapshot: NavigationSnapshot?, symbolName: String?) {
        guard let navigation, let activeTrip else { return }
        let step = snapshot?.state == .active ? snapshot?.step : nil
        let text = step.map { VoicePromptPlanner.phrase($0) } ?? (snapshot?.state == .active ? "Follow the route" : "Guidance unavailable. Stop safely.")
        let symbol = step == nil ? nil : symbolName
        var identity = step
        identity?.distanceMetres = 0
        if maneuver == nil || identity != maneuverStep || text != maneuverText || symbol != maneuverSymbol {
            let next = CPManeuver()
            next.instructionVariants = [text]
            next.symbolImage = symbol.flatMap { UIImage(systemName: $0) }
            if #available(iOS 17.4, *) { navigation.add([next]) }
            navigation.upcomingManeuvers = [next]
            maneuver = next
            maneuverStep = identity
            maneuverText = text
            maneuverSymbol = symbol
        }
        let tripEstimates = estimates(metres: snapshot?.remainingMetres.map(Double.init),
                                      seconds: snapshot?.remainingSeconds.map(Double.init))
        template.updateEstimates(tripEstimates, for: activeTrip)
        if let maneuver {
            navigation.updateEstimates(estimates(metres: step.map { Double($0.distanceMetres) }, seconds: nil), for: maneuver)
        }
    }

    func endGuidance(arrived: Bool) {
        let dismiss = alerts.endGuidance()
        if arrived { navigation?.finishTrip() } else { navigation?.cancelTrip() }
        navigation = nil
        activeTrip = nil
        maneuver = nil
        if dismiss { dismissCurrentAlert() }
        else { showNextAlert() }
    }

    private func estimates(metres: Double?, seconds: Double?) -> CPTravelEstimates {
        func value(_ number: Double?) -> Double {
            guard let number, number.isFinite, number >= 0 else { return -1 }
            return number
        }
        return CPTravelEstimates(distanceRemaining: Measurement(value: value(metres), unit: UnitLength.meters),
                                 timeRemaining: value(seconds))
    }

    func renderMap(_ content: CarPlayMapContent) { mapController.show(content) }

    func showNavigationAlert(_ text: String, urgent: Bool) {
        showNavigationAlert(urgent: urgent) { text }
    }

    func showNavigationAlert(urgent: Bool, currentText: @escaping () -> String?) {
        enqueueAlert(urgent: urgent, groupSOS: false, currentText: currentText)
    }

    func showGroupSOS(currentText: @escaping () -> String?) {
        enqueueAlert(urgent: true, groupSOS: true, currentText: currentText)
    }

    private func enqueueAlert(urgent: Bool, groupSOS: Bool, currentText: @escaping () -> String?) {
        guard currentText() != nil else { return }
        if groupSOS { alerts.enqueueGroupSOS(currentText: currentText) }
        else { alerts.enqueue(urgent: urgent, currentText: currentText) }
        if urgent, showingAlert != nil, showingCrash == nil, !showingUrgent { dismissCurrentAlert() }
        else { showNextAlert() }
    }

    func revalidateNavigationAlerts() {
        if alerts.revalidate() { dismissCurrentAlert() }
    }

    func updateCrashAlert(_ alert: CompanionCrashAlert?) {
        if crash?.id != alert?.id { suppressedCrash = nil }
        crash = alert
        if let alert, showingCrash == alert.id {
            if let showingAlert { Self.updateCrashNavigationAlert(showingAlert, text: alert.text) }
        } else if showingAlert != nil, Self.shouldInterruptForCrash(alert, suppressed: suppressedCrash, showingCrash: showingCrash) {
            dismissCurrentAlert()
        } else {
            showNextAlert()
        }
    }

    private func showNextAlert() {
        guard showingAlert == nil, !dismissingAlert else { return }
        guard let (text, id, urgent) = Self.nextAlert(crash: crash, suppressed: suppressedCrash, alerts: &alerts) else { return }
        let alert = Self.makeNavigationAlert(text: text, crashID: id, delegate: delegate) { [weak self] id in
            self?.suppressedCrash = id
        }
        showingAlert = alert
        showingCrash = id
        showingUrgent = urgent
        template.present(navigationAlert: alert, animated: true)
    }

    static func makeNavigationAlert(text: String, crashID: UUID?, delegate: (any CarPlaySurfaceDelegate)?,
                                    hide: @escaping (UUID) -> Void) -> CPNavigationAlert {
        let primary: CPAlertAction
        let secondary: CPAlertAction?
        let subtitles: [String]?
        if let crashID {
            primary = CPAlertAction(title: "I'm OK", style: .default) { [weak delegate] _ in
                delegate?.acknowledgeCrash(crashID)
            }
            secondary = CPAlertAction(title: "Hide", style: .cancel) { _ in hide(crashID) }
            subtitles = [crashHideExplanation]
        } else {
            primary = CPAlertAction(title: "Dismiss", style: .cancel) { _ in }
            secondary = nil
            subtitles = nil
        }
        return CPNavigationAlert(titleVariants: [text], subtitleVariants: subtitles, image: nil,
                                 primaryAction: primary, secondaryAction: secondary, duration: crashID == nil ? 8 : 0)
    }

    static func updateCrashNavigationAlert(_ alert: CPNavigationAlert, text: String) {
        alert.updateTitleVariants([text], subtitleVariants: [crashHideExplanation])
    }

    static func nextAlert(crash: CompanionCrashAlert?, suppressed: UUID?,
                          alerts: inout CarPlayAlertQueue) -> (text: String, id: UUID?, urgent: Bool)? {
        if let crash, crash.id != suppressed {
            return (crash.text, crash.id, true)
        } else if let next = alerts.next() {
            return (next.text, nil, next.urgent)
        }
        return nil
    }

    private func dismissCurrentAlert() {
        guard let current = showingAlert, !dismissingAlert else { return }
        alerts.interruptCurrent()
        dismissingAlert = true
        template.dismissNavigationAlert(animated: false) { [weak self] _ in
            guard let self else { return }
            if showingAlert === current { showingAlert = nil; showingCrash = nil }
            dismissingAlert = false
            showNextAlert()
        }
    }

    static func shouldInterruptForCrash(_ alert: CompanionCrashAlert?, suppressed: UUID?, showingCrash: UUID?) -> Bool {
        if let alert { return alert.id != suppressed && alert.id != showingCrash }
        return showingCrash != nil
    }

    func mapTemplate(_ mapTemplate: CPMapTemplate, selectedPreviewFor trip: CPTrip, using routeChoice: CPRouteChoice) {
        guard previewVisible, let previewTrip, let previewModel,
              let option = CarPlayTripBuilder.option(for: routeChoice, preview: previewTrip, model: previewModel) else { return }
        template.updateEstimates(estimates(metres: option.distanceMetres, seconds: option.expectedSeconds), for: trip)
        delegate?.previewRoute(option.id)
    }

    func mapTemplate(_ mapTemplate: CPMapTemplate, startedTrip trip: CPTrip, using routeChoice: CPRouteChoice) {
        guard previewVisible, let previewTrip, let previewModel,
              let option = CarPlayTripBuilder.option(for: routeChoice, preview: previewTrip, model: previewModel) else { return }
        self.previewTrip = trip
        delegate?.startRoute(option.id)
    }

    func mapTemplateDidCancelNavigation(_ mapTemplate: CPMapTemplate) { delegate?.cancelRoute() }

    func mapTemplateDidShowPanningInterface(_ mapTemplate: CPMapTemplate) { updateButtons() }
    func mapTemplateDidDismissPanningInterface(_ mapTemplate: CPMapTemplate) { updateButtons() }

    func mapTemplate(_ mapTemplate: CPMapTemplate, panWith direction: CPMapTemplate.PanDirection) {
        let horizontal: CGFloat = (direction.contains(.right) ? 1 : 0) - (direction.contains(.left) ? 1 : 0)
        let vertical: CGFloat = (direction.contains(.down) ? 1 : 0) - (direction.contains(.up) ? 1 : 0)
        mapController.pan(horizontal: horizontal, vertical: vertical)
    }

    func mapTemplate(_ mapTemplate: CPMapTemplate, didDismiss navigationAlert: CPNavigationAlert,
                     dismissalContext: CPNavigationAlert.DismissalContext) {
        guard showingAlert === navigationAlert else { return }
        showingAlert = nil
        showingCrash = nil
        if !dismissingAlert { alerts.finishCurrent(); showNextAlert() }
    }
}
