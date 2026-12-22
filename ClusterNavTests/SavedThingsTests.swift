import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct SavedThingsTests {
    let h = RideHarness()

    @Test func turningTheFavouriteSwitchOffRemovesIt() {
        for save in [true, true, false] {
            h.model.propose(h.office, label: "Office")
            h.model.confirmDestination(label: "Office", saveAsFavourite: save)
            #expect(h.model.favourites.items.count == (save ? 1 : 0))
            h.model.cancelRouteOperation()
        }
        #expect(RideHarness(storage: h.storage, defaults: h.defaults).model.favourites.items.isEmpty)
    }

    @Test func oneTapNavigationKeepsTheFavourite() {
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: true)
        h.model.cancelRouteOperation()
        h.model.navigate(to: h.model.favourites.items[0])
        #expect(h.model.favourites.items.count == 1)
    }
}
