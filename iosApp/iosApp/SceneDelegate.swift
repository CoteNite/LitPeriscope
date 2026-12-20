import UIKit
import LitTimetable

final class SceneDelegate: UIResponder, UIWindowSceneDelegate {
    var window: UIWindow?

    func scene(
        _ scene: UIScene,
        willConnectTo session: UISceneSession,
        options connectionOptions: UIScene.ConnectionOptions
    ) {
        guard let windowScene = scene as? UIWindowScene else { return }

        let window = UIWindow(windowScene: windowScene)
        window.rootViewController = rootViewController()
        self.window = window
        window.makeKeyAndVisible()
    }

    private func rootViewController() -> UIViewController {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--sample-timetable") {
            return SampleTimetableViewControllerKt.sampleTimetableViewController()
        }
        #endif
        return EduTimetableViewControllerKt.eduTimetableViewController()
    }
}
