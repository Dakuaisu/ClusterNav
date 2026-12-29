import CarPlay
import UIKit

@MainActor
final class CarPlaySceneDelegate: UIResponder, CPTemplateApplicationSceneDelegate {
    private var coordinator: CarPlayCoordinator?

    func templateApplicationScene(_ templateApplicationScene: CPTemplateApplicationScene,
                                  didConnect interfaceController: CPInterfaceController, to window: CPWindow) {
        coordinator?.disconnect()
        let map = CarPlayMapController()
        window.rootViewController = map
        let surface = CarPlayTemplateSurface(interface: interfaceController, mapController: map)
        coordinator = CarPlaySceneBootstrap.connect(surface: surface)
    }

    func templateApplicationScene(_ templateApplicationScene: CPTemplateApplicationScene,
                                  didDisconnect interfaceController: CPInterfaceController, from window: CPWindow) {
        coordinator?.disconnect()
        coordinator = nil
        window.rootViewController = nil
    }
}
