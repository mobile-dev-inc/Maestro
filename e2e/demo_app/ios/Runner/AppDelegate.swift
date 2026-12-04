import Flutter
import PhotosUI
import UIKit

@main
@objc class AppDelegate: FlutterAppDelegate, FlutterImplicitEngineDelegate {
  override func application(
    _ application: UIApplication,
    didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?
  ) -> Bool {
    UIDevice.current.beginGeneratingDeviceOrientationNotifications()
    return super.application(application, didFinishLaunchingWithOptions: launchOptions)
  }

  // With the UIScene lifecycle (required from iOS 27), the window and its
  // FlutterViewController don't exist yet in didFinishLaunching. Flutter calls
  // this once the storyboard's engine is up; plugins and channels register here.
  func didInitializeImplicitFlutterEngine(_ engineBridge: FlutterImplicitEngineBridge) {
    GeneratedPluginRegistrant.register(with: engineBridge.pluginRegistry)
    let messenger = engineBridge.applicationRegistrar.messenger()

    // Set up method channel for password test screen
    let passwordTestChannel = FlutterMethodChannel(
      name: "com.example.demo_app/password_test",
      binaryMessenger: messenger
    )

    passwordTestChannel.setMethodCallHandler { [weak self] (call, result) in
      if call.method == "openPasswordTest" {
        self?.openPasswordTestScreen()
        result(nil)
      } else {
        result(FlutterMethodNotImplemented)
      }
    }

    let deepMenuChannel = FlutterMethodChannel(
      name: "com.example.demo_app/deep_menu",
      binaryMessenger: messenger
    )

    deepMenuChannel.setMethodCallHandler { [weak self] (call, result) in
      if call.method == "openDeepMenu" {
        self?.present(DeepMenuViewController())
        result(nil)
      } else if call.method == "openDeeperMenu" {
        self?.replaceRootViewController(with: DeepMenuViewController(nestingDepth: 66, labelEachLevel: true))
        result(nil)
      } else {
        result(FlutterMethodNotImplemented)
      }
    }

    let orientationChannel = FlutterMethodChannel(
      name: "com.example.demo_app/orientation",
      binaryMessenger: messenger
    )

    orientationChannel.setMethodCallHandler { (call, result) in
      if call.method == "getOrientation" {
        switch UIDevice.current.orientation {
        case .portrait:             result("Portrait")
        case .portraitUpsideDown:   result("Portrait Upside Down")
        case .landscapeLeft:        result("Landscape Left")
        case .landscapeRight:       result("Landscape Right")
        default:                    result("Unknown")
        }
      } else {
        result(FlutterMethodNotImplemented)
      }
    }

    let healthAccessChannel = FlutterMethodChannel(
      name: "com.example.demo_app/health_access",
      binaryMessenger: messenger
    )

    healthAccessChannel.setMethodCallHandler { (call, result) in
      if call.method == "requestHealthAccess" {
        HealthAccessManager.requestAuthorization { success, error in
          if let error = error {
            result(FlutterError(code: "HEALTH_ERROR", message: error.localizedDescription, details: nil))
          } else {
            result(success)
          }
        }
      } else {
        result(FlutterMethodNotImplemented)
      }
    }

    // Crash test screen: ends the process for real, which Dart code cannot do by throwing.
    let crashChannel = FlutterMethodChannel(
      name: "com.example.demo_app/crash",
      binaryMessenger: messenger
    )

    crashChannel.setMethodCallHandler { (call, result) in
      switch call.method {
      case "crash": fatalError("demo_app: crash requested from the crash test screen")
      case "exit":  exit(0)
      default:      result(FlutterMethodNotImplemented)
      }
    }

    let photoPickerChannel = FlutterMethodChannel(
      name: "com.example.demo_app/photo_picker",
      binaryMessenger: messenger
    )

    photoPickerChannel.setMethodCallHandler { [weak self] (call, result) in
      switch call.method {
      case "pickWithImagePicker": self?.presentPhotoPicker(PhotoPicker.imagePicker(result))
      case "pickWithPHPicker":    self?.presentPhotoPicker(PhotoPicker.phPicker(result))
      default:                    result(FlutterMethodNotImplemented)
      }
    }

    let shareSheetChannel = FlutterMethodChannel(
      name: "com.example.demo_app/share_sheet",
      binaryMessenger: messenger
    )
    shareSheetChannel.setMethodCallHandler { [weak self] (call, result) in
      guard call.method == "showShareSheet" else {
        result(FlutterMethodNotImplemented)
        return
      }
      self?.presentShareSheet(result: result)
    }
  }

  private func presentShareSheet(result: @escaping FlutterResult) {
    let rootViewController = UIApplication.shared.connectedScenes
      .compactMap { ($0 as? UIWindowScene)?.keyWindow?.rootViewController }
      .first
    guard let rootViewController else {
      result(FlutterError(code: "NO_WINDOW", message: "No window for the share sheet", details: nil))
      return
    }
    let url = URL(string: "https://example.com/maestro-share-sheet")!
    let sheet = UIActivityViewController(
      activityItems: [url],
      applicationActivities: [ShareSheetTestActivity()]
    )
    sheet.completionWithItemsHandler = { activityType, completed, _, error in
      if let error {
        result(FlutterError(code: "SHARE_ERROR", message: error.localizedDescription, details: nil))
      } else if completed && activityType == ShareSheetTestActivity.type {
        result("Custom action completed")
      } else if completed && activityType == .copyToPasteboard && UIPasteboard.general.url == url {
        result("Link copied")
      } else {
        result("Share cancelled")
      }
    }
    if let popover = sheet.popoverPresentationController {
      popover.sourceView = rootViewController.view
      popover.sourceRect = CGRect(x: rootViewController.view.bounds.midX,
                                  y: rootViewController.view.bounds.midY, width: 1, height: 1)
    }
    rootViewController.present(sheet, animated: true)
  }

  private func presentPhotoPicker(_ picker: UIViewController) {
    let rootViewController = UIApplication.shared.connectedScenes
      .compactMap { ($0 as? UIWindowScene)?.keyWindow?.rootViewController }
      .first
    rootViewController?.present(picker, animated: true)
  }

  private func openPasswordTestScreen() {
    present(PasswordTestViewController())
  }

  private func replaceRootViewController(with viewController: DeepMenuViewController) {
    let window = UIApplication.shared.connectedScenes
      .compactMap { ($0 as? UIWindowScene)?.keyWindow }
      .first
    guard let window, let flutterViewController = window.rootViewController else { return }
    viewController.onClose = { window.rootViewController = flutterViewController }
    window.rootViewController = viewController
  }

  private func present(_ viewController: UIViewController) {
    let rootViewController = UIApplication.shared.connectedScenes
      .compactMap { ($0 as? UIWindowScene)?.keyWindow?.rootViewController }
      .first
    guard let rootViewController else { return }
    viewController.modalPresentationStyle = .fullScreen
    rootViewController.present(viewController, animated: true)
  }
}

/// A deterministic local action: a successful tap must reach UIKit's completion callback.
final class ShareSheetTestActivity: UIActivity {
  static let type = UIActivity.ActivityType("com.example.demo_app.completeShare")
  override class var activityCategory: UIActivity.Category { .action }
  override var activityType: UIActivity.ActivityType? { Self.type }
  override var activityTitle: String? { "Complete share" }
  override var activityImage: UIImage? { UIImage(systemName: "checkmark.circle") }
  override func canPerform(withActivityItems activityItems: [Any]) -> Bool { true }
  override func perform() { activityDidFinish(true) }
}

/// Presents a native photo picker and reports to Flutter whether a photo was picked.
final class PhotoPicker: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate,
  PHPickerViewControllerDelegate {
  private static var current: PhotoPicker?
  private let result: FlutterResult

  private init(_ result: @escaping FlutterResult) {
    self.result = result
  }

  static func imagePicker(_ result: @escaping FlutterResult) -> UIViewController {
    let delegate = PhotoPicker(result)
    current = delegate
    let picker = UIImagePickerController()
    picker.sourceType = .photoLibrary
    picker.delegate = delegate
    return picker
  }

  static func phPicker(_ result: @escaping FlutterResult) -> UIViewController {
    let delegate = PhotoPicker(result)
    current = delegate
    var configuration = PHPickerConfiguration()
    configuration.filter = .images
    let picker = PHPickerViewController(configuration: configuration)
    picker.delegate = delegate
    return picker
  }

  private func finish(_ picker: UIViewController, picked: Bool) {
    picker.dismiss(animated: true)
    result(picked)
    PhotoPicker.current = nil
  }

  func imagePickerController(
    _ picker: UIImagePickerController,
    didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]
  ) {
    finish(picker, picked: true)
  }

  func imagePickerControllerDidCancel(_ picker: UIImagePickerController) {
    finish(picker, picked: false)
  }

  func picker(_ picker: PHPickerViewController, didFinishPicking results: [PHPickerResult]) {
    finish(picker, picked: !results.isEmpty)
  }
}
