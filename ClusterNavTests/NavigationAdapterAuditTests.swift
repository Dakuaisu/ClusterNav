import Foundation
import MapKit
import Testing
@testable import ClusterNav

@MainActor
struct NavigationAdapterAuditTests {
    @Test(arguments: [false, true])
    func replacedSelectionCannotDeliverOrEndTheLatestSearch(staleSuccess: Bool) {
        let search = PlaceSearch()
        let first = ScriptedSearch()
        let second = ScriptedSearch()
        var selections: [String] = []

        search.resolve(title: "First", start: first.start, cancel: first.cancel) { _, name in selections.append(name) }
        search.resolve(title: "Second", start: second.start, cancel: second.cancel) { _, name in selections.append(name) }
        #expect(first.cancelCount == 1)

        first.reply?(staleSuccess ? mapItem(named: "First") : nil)
        #expect(search.isResolving)
        #expect(search.errorMessage == nil)
        #expect(selections.isEmpty)

        second.reply?(mapItem(named: "Second"))
        #expect(selections == ["Second"])
        #expect(!search.isResolving)
        #expect(search.errorMessage == nil)
    }

    @Test(arguments: [false, true])
    func clearingSearchCancelsResolutionAndIgnoresItsCallback(useClear: Bool) {
        let search = PlaceSearch()
        let pending = ScriptedSearch()
        search.query = "x"
        search.resolve(title: "Pending", start: pending.start, cancel: pending.cancel) { _, _ in
            Issue.record("A cleared search must not select a destination")
        }

        if useClear { search.clear() } else { search.query = "" }
        #expect(pending.cancelCount == 1)
        #expect(!search.isResolving)

        pending.reply?(useClear ? mapItem(named: "Pending") : nil)
        #expect(!search.isResolving)
        #expect(search.errorMessage == nil)
    }

    private func mapItem(named name: String) -> MKMapItem {
        let location = CLLocation(latitude: 12.97, longitude: 77.59)
        let item: MKMapItem
        if #available(iOS 26, macOS 26, *) {
            item = MKMapItem(location: location, address: nil)
        } else {
            item = MKMapItem(placemark: MKPlacemark(coordinate: location.coordinate))
        }
        item.name = name
        return item
    }
}

@MainActor
private final class ScriptedSearch {
    var reply: (@MainActor (MKMapItem?) -> Void)?
    private(set) var cancelCount = 0

    func start(_ reply: @escaping @MainActor (MKMapItem?) -> Void) { self.reply = reply }
    func cancel() { cancelCount += 1 }
}
