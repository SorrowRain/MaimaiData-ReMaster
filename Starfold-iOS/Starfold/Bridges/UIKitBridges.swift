import AuthenticationServices
import CoreImage
import CryptoKit
import ImageIO
import Photos
import PhotosUI
import Security
import SwiftUI
import UIKit
import Vision
import VisionKit

@MainActor
enum KeyboardDismiss {
    static func hide() {
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
    }
}

/// Owns a shareable lossless export. ShareSheet's completion captures it while the system is using it.
final class TemporaryPNG: Identifiable, @unchecked Sendable {
    let url: URL

    private init(url: URL) { self.url = url }

    static func write(_ image: UIImage, fileNamePrefix: String = Bundle.appDisplayName) async throws -> TemporaryPNG {
        guard let data = image.pngData() else {
            throw CocoaError(.fileWriteUnknown)
        }
        let safePrefix = fileNamePrefix
            .replacingOccurrences(of: "[^A-Za-z0-9_-]", with: "_", options: .regularExpression)
        let resolvedPrefix = safePrefix.isEmpty ? Bundle.appDisplayName : safePrefix
        let export = TemporaryPNG(url: FileManager.default.temporaryDirectory
            .appendingPathComponent("\(resolvedPrefix)-\(UUID().uuidString).png"))
        try data.write(to: export.url, options: .atomic)
        return export
    }

    deinit { try? FileManager.default.removeItem(at: url) }
}

enum PhotoLibrarySaver {
    static func save(_ image: UIImage, fileNamePrefix: String = Bundle.appDisplayName) async throws {
        let status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard status == .authorized || status == .limited else {
            throw NSError(domain: Bundle.appDisplayName, code: 1, userInfo: [NSLocalizedDescriptionKey: "请在系统设置中允许访问相册权限"])
        }
        let png = try await TemporaryPNG.write(image, fileNamePrefix: fileNamePrefix)
        try await PHPhotoLibrary.shared().performChanges {
            PHAssetCreationRequest.forAsset().addResource(with: .photo, fileURL: png.url, options: nil)
        }
        withExtendedLifetime(png) {}
    }
}

struct ShareSheet: UIViewControllerRepresentable {
    let png: TemporaryPNG

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let controller = UIActivityViewController(activityItems: [png.url], applicationActivities: nil)
        controller.completionWithItemsHandler = { [png] _, _, _, _ in withExtendedLifetime(png) {} }
        return controller
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}

/// Observe the scroll view's own pan. No second recognizer competes with horizontal pagers or editing.
struct ScrollPullObserver: UIViewRepresentable {
    let threshold: CGFloat
    let enabled: Bool
    let change: (SyncPullPhase) -> Void
    let trigger: () -> Void

    func makeUIView(context: Context) -> Probe {
        let view = Probe()
        view.isUserInteractionEnabled = false
        view.isAccessibilityElement = false
        return view
    }

    func updateUIView(_ view: Probe, context: Context) {
        view.observer = self
        view.install()
    }

    static func dismantleUIView(_ view: Probe, coordinator: ()) { view.detach() }

    final class Probe: UIView {
        var observer: ScrollPullObserver? {
            didSet {
                if observer?.enabled != true { reset(notifyAsync: true) }
            }
        }
        private weak var scroll: UIScrollView?
        private var eligible = false
        private var phase: SyncPullPhase = .idle

        override func didMoveToWindow() {
            super.didMoveToWindow()
            if window == nil { detach() } else { install() }
        }

        func install() {
            guard window != nil, scroll == nil else { return }
            var next = superview
            while let view = next {
                if let parent = view as? UIScrollView,
                   !parent.isPagingEnabled,
                   parent.alwaysBounceVertical || (!parent.alwaysBounceHorizontal && parent.contentSize.height >= parent.bounds.height) {
                    scroll = parent
                    parent.panGestureRecognizer.addTarget(self, action: #selector(pan))
                    return
                }
                next = view.superview
            }
        }

        func detach() {
            scroll?.panGestureRecognizer.removeTarget(self, action: #selector(pan))
            scroll = nil
            reset(notifyAsync: true)
        }

        private func reset(notifyAsync: Bool = false) {
            eligible = false
            guard phase != .idle else { return }
            phase = .idle
            guard let change = observer?.change else { return }
            if notifyAsync {
                Task { @MainActor in change(.idle) }
            } else {
                change(.idle)
            }
        }

        @objc private func pan(_ recognizer: UIPanGestureRecognizer) {
            guard let scroll, let observer else { return }
            // If the previous sync finishes under a resting finger, wait for a new drag.
            if recognizer.state == .began { eligible = observer.enabled }
            guard eligible else { return }
            let distance = max(0, -scroll.contentOffset.y - scroll.adjustedContentInset.top)
            let current = SyncPullPhase.resolve(fraction: Double(distance / max(observer.threshold, 1)),
                                                enabled: observer.enabled, refreshing: false)
            if recognizer.state == .changed {
                guard phase != current else { return }
                phase = current
                observer.change(phase)
            } else if recognizer.state == .ended || recognizer.state == .cancelled || recognizer.state == .failed {
                let released = recognizer.state == .ended && phase == .armed && current == .armed
                reset()
                if released { observer.trigger() }
            }
        }
    }
}

struct ZoomableImageScrollView: UIViewRepresentable {
    let image: UIImage

    func makeCoordinator() -> Coordinator {
        Coordinator()
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UIScrollView, context: Context) -> CGSize? {
        proposal.replacingUnspecifiedDimensions()
    }

    func makeUIView(context: Context) -> UIScrollView {
        let scrollView = UIScrollView()
        scrollView.delegate = context.coordinator
        scrollView.minimumZoomScale = 1.0
        scrollView.maximumZoomScale = 4.5
        scrollView.bouncesZoom = true
        scrollView.showsHorizontalScrollIndicator = false
        scrollView.showsVerticalScrollIndicator = false
        scrollView.contentInsetAdjustmentBehavior = .never
        scrollView.backgroundColor = .clear

        let imageView = UIImageView(image: image)
        imageView.contentMode = .scaleAspectFit
        imageView.translatesAutoresizingMaskIntoConstraints = false
        imageView.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        imageView.setContentCompressionResistancePriority(.defaultLow, for: .vertical)
        imageView.setContentHuggingPriority(.defaultLow, for: .horizontal)
        imageView.setContentHuggingPriority(.defaultLow, for: .vertical)
        scrollView.addSubview(imageView)

        NSLayoutConstraint.activate([
            imageView.leadingAnchor.constraint(equalTo: scrollView.contentLayoutGuide.leadingAnchor),
            imageView.trailingAnchor.constraint(equalTo: scrollView.contentLayoutGuide.trailingAnchor),
            imageView.topAnchor.constraint(equalTo: scrollView.contentLayoutGuide.topAnchor),
            imageView.bottomAnchor.constraint(equalTo: scrollView.contentLayoutGuide.bottomAnchor),
            imageView.widthAnchor.constraint(equalTo: scrollView.frameLayoutGuide.widthAnchor),
            imageView.heightAnchor.constraint(equalTo: scrollView.frameLayoutGuide.heightAnchor)
        ])

        context.coordinator.imageView = imageView
        context.coordinator.scrollView = scrollView

        let doubleTap = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.handleDoubleTap(_:)))
        doubleTap.numberOfTapsRequired = 2
        scrollView.addGestureRecognizer(doubleTap)

        return scrollView
    }

    func updateUIView(_ uiView: UIScrollView, context: Context) {
        if context.coordinator.imageView?.image !== image {
            context.coordinator.imageView?.image = image
            uiView.setZoomScale(1.0, animated: false)
        }
    }

    final class Coordinator: NSObject, UIScrollViewDelegate {
        weak var imageView: UIImageView?
        weak var scrollView: UIScrollView?

        func viewForZooming(in scrollView: UIScrollView) -> UIView? {
            imageView
        }

        @objc func handleDoubleTap(_ gesture: UITapGestureRecognizer) {
            guard let scrollView, let imageView else { return }
            if scrollView.zoomScale > 1.05 {
                scrollView.setZoomScale(1.0, animated: true)
            } else {
                let point = gesture.location(in: imageView)
                let targetScale: CGFloat = 2.6
                let width = scrollView.bounds.width / targetScale
                let height = scrollView.bounds.height / targetScale
                let rect = CGRect(x: point.x - width / 2, y: point.y - height / 2, width: width, height: height)
                scrollView.zoom(to: rect, animated: true)
            }
        }
    }
}

/// Adds a subtle GPU cross-dissolve to the enclosing `UITabBarController`'s content view
/// when switching tabs, keeping rendered buffers 100% opaque (preventing any white window flash)
/// without touching `UITabBarController.delegate` or the native Liquid Glass `UITabBar`.
struct TabCrossfadeBridge: UIViewControllerRepresentable {
    let selectedTab: Int

    func makeCoordinator() -> Coordinator {
        Coordinator(lastTab: selectedTab)
    }

    func makeUIViewController(context: Context) -> ProbeViewController {
        let vc = ProbeViewController()
        vc.onResolveTabBarController = { [weak coordinator = context.coordinator] tbc in
            coordinator?.tabBarController = tbc
        }
        return vc
    }

    func updateUIViewController(_ uiViewController: ProbeViewController, context: Context) {
        if let tbc = uiViewController.tabBarController {
            context.coordinator.tabBarController = tbc
        }
        guard context.coordinator.lastTab != selectedTab else { return }
        context.coordinator.lastTab = selectedTab

        guard !AppRootTab.usesPhoneBar,
              !UIAccessibility.isReduceMotionEnabled,
              let tbc = context.coordinator.tabBarController ?? uiViewController.tabBarController else {
            return
        }
        let contentView = tbc.view.subviews.first { !($0 is UITabBar) } ?? tbc.view
        let transition = CATransition()
        transition.type = .fade
        transition.duration = 0.15
        transition.timingFunction = CAMediaTimingFunction(name: .easeInEaseOut)
        contentView?.layer.add(transition, forKey: "maimaiTabCrossfade")
    }

    final class Coordinator {
        var lastTab: Int
        weak var tabBarController: UITabBarController?

        init(lastTab: Int) {
            self.lastTab = lastTab
        }
    }

    final class ProbeViewController: UIViewController {
        var onResolveTabBarController: ((UITabBarController) -> Void)?

        override func viewDidLoad() {
            super.viewDidLoad()
            view.isHidden = true
            view.isUserInteractionEnabled = false
        }

        override func didMove(toParent parent: UIViewController?) {
            super.didMove(toParent: parent)
            if let tbc = tabBarController {
                onResolveTabBarController?(tbc)
            }
        }
    }
}

enum WebAuthSessionError: LocalizedError {
    case cancelled
    case missingCallbackURL
    case failedToStart

    var errorDescription: String? {
        switch self {
        case .cancelled:
            return nil
        case .missingCallbackURL:
            return "未收到授权回调地址"
        case .failedToStart:
            return "无法启动系统授权窗口，请稍后重试"
        }
    }
}

/// Runs an OAuth 2.0 `ASWebAuthenticationSession` bound to the active key window.
@MainActor
final class WebAuthSessionRunner: NSObject, ASWebAuthenticationPresentationContextProviding {
    private var activeSession: ASWebAuthenticationSession?
    private var activeContinuation: CheckedContinuation<URL, Error>?

    func authenticate(url: URL, callbackScheme: String) async throws -> URL {
        cancelActiveSession()

        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                self.activeContinuation = continuation
                let session = ASWebAuthenticationSession(
                    url: url,
                    callbackURLScheme: callbackScheme
                ) { [weak self] callbackURL, error in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        if let error {
                            if let authError = error as? ASWebAuthenticationSessionError,
                               authError.code == .canceledLogin {
                                self.finish(with: .failure(WebAuthSessionError.cancelled))
                            } else {
                                self.finish(with: .failure(error))
                            }
                            return
                        }
                        guard let callbackURL else {
                            self.finish(with: .failure(WebAuthSessionError.missingCallbackURL))
                            return
                        }
                        self.finish(with: .success(callbackURL))
                    }
                }
                session.presentationContextProvider = self
                session.prefersEphemeralWebBrowserSession = false
                self.activeSession = session
                if !session.start() {
                    self.finish(with: .failure(WebAuthSessionError.failedToStart))
                }
            }
        } onCancel: {
            Task { @MainActor [weak self] in
                self?.cancelActiveSession()
            }
        }
    }

    private func cancelActiveSession() {
        let session = activeSession
        activeSession = nil
        session?.cancel()
        if let continuation = activeContinuation {
            activeContinuation = nil
            continuation.resume(throwing: WebAuthSessionError.cancelled)
        }
    }

    private func finish(with result: Result<URL, Error>) {
        activeSession = nil
        guard let continuation = activeContinuation else { return }
        activeContinuation = nil
        continuation.resume(with: result)
    }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        if let keyWindow = scenes
            .first(where: { $0.activationState == .foregroundActive })?
            .windows
            .first(where: \.isKeyWindow) {
            return keyWindow
        }
        if let anyWindow = scenes.flatMap(\.windows).first {
            return anyWindow
        }
        if let scene = scenes.first {
            return UIWindow(windowScene: scene)
        }
        return ASPresentationAnchor()
    }
}

enum PKCEHelper {
    static func randomURLSafeString(byteCount: Int = 32) throws -> String {
        var bytes = [UInt8](repeating: 0, count: byteCount)
        guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else {
            throw MaimaiAPIError.oauthDenied("无法生成安全的授权参数，请稍后重试")
        }
        return base64URLEncode(Data(bytes))
    }

    static func generateCodeVerifier() throws -> String {
        try randomURLSafeString(byteCount: 48)
    }

    static func codeChallengeS256(for verifier: String) -> String {
        let digest = SHA256.hash(data: Data(verifier.utf8))
        return base64URLEncode(Data(digest))
    }

    private static func base64URLEncode(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}

/// Only the selected asset is loaded. ImageIO applies EXIF orientation while downsampling;
/// no full-size UIImage or original photo is retained by the form.
enum AlbumQRReader {
    static func payloads(from item: PhotosPickerItem) async throws -> [String] {
        guard let data = try await item.loadTransferable(type: Data.self) else {
            throw CocoaError(.fileReadCorruptFile)
        }
        try Task.checkCancellation()
        let task = Task.detached(priority: .userInitiated) { try detect(in: data) }
        return try await withTaskCancellationHandler {
            try await task.value
        } onCancel: {
            task.cancel()
        }
    }

    static func detect(in data: Data) throws -> [String] {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let metadata = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = metadata[kCGImagePropertyPixelWidth] as? Int,
              let height = metadata[kCGImagePropertyPixelHeight] as? Int,
              width > 0, height > 0 else { throw CocoaError(.fileReadCorruptFile) }
        // Bound decoded memory, but keep enough resolution across a scrolling screenshot.
        let aspect = Double(max(width, height)) / Double(min(width, height))
        let edge = min(12_288, Int(sqrt(4_194_304 * aspect)))
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: min(max(width, height), edge),
            kCGImageSourceShouldCacheImmediately: true
        ]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
        else { throw CocoaError(.fileReadCorruptFile) }

        let short = min(image.width, image.height)
        let long = max(image.width, image.height)
        guard short >= 21 else { return [] }
        if long <= short * 2 { return try scan(image) }
        // Overlap by a full short edge so a QR straddling a tile boundary is still visible.
        var values: [String] = []
        var start = 0
        while true {
            try Task.checkCancellation()
            let rect = image.height > image.width
                ? CGRect(x: 0, y: start, width: short, height: short * 2)
                : CGRect(x: start, y: 0, width: short * 2, height: short)
            if let tile = image.cropping(to: rect) {
                values += try autoreleasepool { try scan(tile) }
            }
            if start + short * 2 >= long { break }
            start = min(start + short, long - short * 2)
        }
        return values
    }

    private static func scan(_ image: CGImage) throws -> [String] {
        try Task.checkCancellation()
        let request = VNDetectBarcodesRequest()
        request.symbologies = [.qr]
        var codes: [String] = []
        do {
            try VNImageRequestHandler(cgImage: image, options: [:]).perform([request])
            codes = request.results?.compactMap(\.payloadStringValue) ?? []
            if (try? CNDirectSyncEngine.normalizedScannedQRCode(codes, clockSkew: 0)) != nil { return codes }
        } catch {
            // A Vision request can fail for an otherwise decodable image.
            try Task.checkCancellation()
        }
        let fallback = CIDetector(ofType: CIDetectorTypeQRCode, context: nil,
                                  options: [CIDetectorAccuracy: CIDetectorAccuracyHigh])
        let additional = fallback?.features(in: CIImage(cgImage: image)).compactMap {
            ($0 as? CIQRCodeFeature)?.messageString
        } ?? []
        return codes + additional
    }
}

struct QRScannerView: UIViewControllerRepresentable {
    let onScan: (String) -> Void
    let onUnavailable: () -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onScan: onScan)
    }

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let scanner = DataScannerViewController(
            recognizedDataTypes: [.barcode(symbologies: [.qr])],
            recognizesMultipleItems: false,
            isHighlightingEnabled: true
        )
        scanner.delegate = context.coordinator
        do {
            try scanner.startScanning()
        } catch {
            DispatchQueue.main.async { onUnavailable() }
        }
        return scanner
    }

    func updateUIViewController(_ scanner: DataScannerViewController, context: Context) {}

    static func dismantleUIViewController(_ scanner: DataScannerViewController, coordinator: Coordinator) {
        scanner.stopScanning()
    }

    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        let onScan: (String) -> Void
        private var didScan = false

        init(onScan: @escaping (String) -> Void) {
            self.onScan = onScan
        }

        func dataScanner(_ dataScanner: DataScannerViewController, didAdd addedItems: [RecognizedItem], allItems: [RecognizedItem]) {
            guard !didScan else { return }
            for item in addedItems {
                if case .barcode(let barcode) = item, let value = barcode.payloadStringValue {
                    didScan = true
                    dataScanner.stopScanning()
                    onScan(value)
                    return
                }
            }
        }
    }
}

// The enabled icon belongs to the device and is independent of score profiles.
@MainActor
extension AppIconChoice {
    static var supportsAlternates: Bool { UIApplication.shared.supportsAlternateIcons }

    static var current: Self {
        Self(alternateName: UIApplication.shared.alternateIconName)
    }

    func activate() async throws {
        try await UIApplication.shared.setAlternateIconName(alternateName)
    }
}
