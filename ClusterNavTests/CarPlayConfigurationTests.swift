import Foundation
import Testing
@testable import ClusterNav

@MainActor
struct CarPlayConfigurationTests {
    @Test func theAppDeclaresItsCarPlayNavigationScene() throws {
        let info = try #require(Bundle.main.infoDictionary)
        let manifest = try #require(info["UIApplicationSceneManifest"] as? [String: Any])
        #expect(manifest["UIApplicationSupportsMultipleScenes"] as? Bool == true)
        let configurations = try #require(manifest["UISceneConfigurations"] as? [String: [[String: Any]]])
        let scenes = try #require(configurations["CPTemplateApplicationSceneSessionRoleApplication"])
        let scene = try #require(scenes.first)
        let executable = try #require(info["CFBundleExecutable"] as? String)
        #expect(scenes.count == 1)
        #expect(scene["UISceneClassName"] as? String == "CPTemplateApplicationScene")
        #expect(scene["UISceneDelegateClassName"] as? String == "\(executable).CarPlaySceneDelegate")
        #expect(NSClassFromString("\(executable).CarPlaySceneDelegate") == CarPlaySceneDelegate.self)
    }
}
