import AVFoundation
import class AmApp.IosAppKt
import class AmApp.IosHost
import SwiftUI
import UIKit

@main
struct AbsentMotionApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate

    init() {
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)
        IosHost.shared.native = NativeHost()
        IosHost.shared.onAllowLandscapeChanged = {
            DispatchQueue.main.async {
                Orientation.refresh()
            }
        }
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .onOpenURL { url in Opened.take(url) }
        }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, supportedInterfaceOrientationsFor window: UIWindow?) -> UIInterfaceOrientationMask {
        if UIDevice.current.userInterfaceIdiom == .pad { return .all }
        return IosHost.shared.allowLandscape() ? .allButUpsideDown : .portrait
    }
}

enum Orientation {
    static func refresh() {
        guard UIDevice.current.userInterfaceIdiom != .pad else { return }
        let allowLandscape = IosHost.shared.allowLandscape()
        for scene in UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }) {
            for window in scene.windows {
                window.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
            }
            if !allowLandscape {
                scene.requestGeometryUpdate(.iOS(interfaceOrientations: .portrait)) { _ in }
            }
        }
    }
}

struct RootView: View {
    init() { IosHost.shared.useSystemBar { _ in } }

    var body: some View {
        ComposeSlot().ignoresSafeArea()
    }
}

enum ComposeHolder {
    static let controller: UIViewController = IosAppKt.MainViewController()
}

final class SlotController: UIViewController {
    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        let compose = ComposeHolder.controller
        guard compose.parent !== self else { return }
        compose.willMove(toParent: nil)
        compose.view.removeFromSuperview()
        compose.removeFromParent()
        addChild(compose)
        compose.view.frame = view.bounds
        compose.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(compose.view)
        compose.didMove(toParent: self)
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        ComposeHolder.controller.view.subviews.first { $0.canBecomeFirstResponder }?.becomeFirstResponder()
    }
}

struct ComposeSlot: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> SlotController { SlotController() }

    func updateUIViewController(_ uiViewController: SlotController, context: Context) {}
}

enum Opened {
    static func take(_ url: URL) {
        DispatchQueue.global().async {
            let inbox = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
                .appendingPathComponent("AbsentMotion/opened/\(UUID().uuidString)")
            try? FileManager.default.createDirectory(at: inbox, withIntermediateDirectories: true)
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            var copied: URL?
            NSFileCoordinator().coordinate(readingItemAt: url, options: .withoutChanges, error: nil) { readable in
                copied = Files.copyIn(readable, to: inbox, name: url.lastPathComponent)
            }
            guard let copied else { return }
            let systemInbox = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
                .appendingPathComponent("Inbox").resolvingSymlinksInPath().path + "/"
            if url.resolvingSymlinksInPath().path.hasPrefix(systemInbox) { try? FileManager.default.removeItem(at: url) }
            IosHost.shared.opened(paths: [copied.path])
        }
    }
}
