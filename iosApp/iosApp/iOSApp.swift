import SwiftUI
import FirebaseCore

@main
struct iOSApp: App {
    init() {
        // Нужен GoogleService-Info.plist из консоли Firebase в этой папке
        FirebaseApp.configure()
    }

    var body: some Scene {
        WindowGroup {
            ContentView().ignoresSafeArea()
        }
    }
}
