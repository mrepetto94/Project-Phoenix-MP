import SwiftUI
import shared

/// Main ContentView that hosts the Compose Multiplatform UI
struct ContentView: View {
    var body: some View {
        ComposeView()
            .ignoresSafeArea(.container)
    }
}

/// UIViewControllerRepresentable wrapper for Compose Multiplatform
struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        if #available(iOS 26.0, *) {
            AppleGlass.shared.renderer = GlassRenderer()
            P1PhoneHost.shared.renderer = PhoneRenderer()
        }
        return MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {
    }
}
