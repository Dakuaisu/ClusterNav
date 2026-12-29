import Foundation

/// The same addresses are in App Store Connect. scripts/release.sh links checks that they answer.
enum WebPages {
    static let privacyPolicy = URL(string: "https://dakuaisu.github.io/ClusterNav/privacy.html")!
    static let support = URL(string: "https://dakuaisu.github.io/ClusterNav/support.html")!
}
