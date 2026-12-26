#if os(iOS)
@preconcurrency import AVFoundation
import PhotosUI
import SwiftUI
import UIKit

@MainActor
struct MobileQRScanner: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @Environment(\.openURL) private var openURL
    @Binding var photo: PhotosPickerItem?
    let found: ([String]) -> Void
    @State private var authorization = AVCaptureDevice.authorizationStatus(for: .video)
    @State private var failed = false
    @State private var choosing = false
    @State private var focus: FocusTarget?
    @State private var zoom: CGFloat = 1
    @GestureState private var pinch: CGFloat = 1
    private var live: Bool {
        phase == .active && authorization == .authorized && !failed && !choosing && photo == nil
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                if live {
                    viewfinder
                    Text("Point at the identity QR code. Tap to focus.")
                        .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                        .padding(.horizontal)
                } else if failed || authorization == .denied || authorization == .restricted {
                    ContentUnavailableView {
                        Label("Camera unavailable", systemImage: "camera.fill")
                    } description: {
                        Text("Camera unavailable. Read an exported QR image or compare the full code.")
                    } actions: {
                        if authorization == .denied {
                            Button("Open Settings") {
                                if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                            }
                        } else if failed {
                            Button("Try again") { failed = false }
                        }
                    }
                } else {
                    ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
            .navigationTitle("Scan QR code")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItemGroup(placement: .bottomBar) {
                    Button("Choose from Photos", systemImage: "photo.on.rectangle") { choosing = true }
                    Spacer()
                    if live {
                        Button("Refocus", systemImage: "scope") { focus = FocusTarget(point: nil) }
                    }
                }
            }
            .photosPicker(isPresented: $choosing, selection: $photo, matching: .images)
            .onChange(of: photo) { _, selection in
                if selection != nil { dismiss() }
            }
            .task(id: phase) {
                guard phase == .active else { return }
                if AVCaptureDevice.authorizationStatus(for: .video) == .notDetermined {
                    _ = await AVCaptureDevice.requestAccess(for: .video)
                }
                authorization = AVCaptureDevice.authorizationStatus(for: .video)
            }
        }
    }

    private var viewfinder: some View {
        GeometryReader { proxy in
            let size = proxy.size
            let side = min(size.width, size.height) * 0.72
            CameraFeed(zoom: max(1, min(5, zoom * pinch)), focus: focus, found: { codes in
                if live { found(codes) }
            }, unavailable: { if live { failed = true } })
            .frame(width: size.width, height: size.height)
            .background(.black)
            .overlay {
                RoundedRectangle(cornerRadius: 24, style: .continuous)
                    .stroke(.white.opacity(0.8), lineWidth: 2).frame(width: side, height: side)
                if let focus {
                    let point = focus.point ?? CGPoint(x: size.width / 2, y: size.height / 2)
                    RoundedRectangle(cornerRadius: 8).stroke(.yellow, lineWidth: 2)
                        .frame(width: 66, height: 66).position(point)
                        .task(id: focus.id) {
                            try? await Task.sleep(for: .seconds(1.5))
                            if !Task.isCancelled, self.focus?.id == focus.id { self.focus = nil }
                        }
                }
            }
            .contentShape(Rectangle())
            .onTapGesture { point in focus = FocusTarget(point: point) }
            .simultaneousGesture(MagnifyGesture()
                .updating($pinch) { value, scale, _ in scale = value.magnification }
                .onEnded { zoom = max(1, min(5, zoom * $0.magnification)) })
            .accessibilityLabel("Point at the identity QR code. Tap to focus.")
            .onDisappear { focus = nil }
        }
    }
}

private struct FocusTarget: Identifiable {
    let id = UUID()
    let point: CGPoint?
}

/// AVFoundation requires a preview layer. Gestures, controls and presentation belong to SwiftUI.
private struct CameraFeed: UIViewRepresentable {
    let zoom: CGFloat
    let focus: FocusTarget?
    let found: ([String]) -> Void
    let unavailable: () -> Void

    func makeUIView(context: Context) -> Preview {
        let preview = Preview()
        preview.start(found: found, unavailable: unavailable)
        return preview
    }

    func updateUIView(_ view: Preview, context: Context) {
        if view.zoom != zoom {
            view.zoom = zoom
            view.reader.zoom(to: zoom)
        }
        if let focus, view.lastFocus != focus.id {
            view.lastFocus = focus.id
            let point = focus.point ?? CGPoint(x: view.bounds.midX, y: view.bounds.midY)
            view.reader.focus(at: view.video.captureDevicePointConverted(fromLayerPoint: point))
        }
    }

    static func dismantleUIView(_ view: Preview, coordinator: ()) { view.stop() }

    final class Preview: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var video: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
        let reader = QRReader()
        var lastFocus: UUID?
        var zoom: CGFloat = 1
        private var active = false
        private var rotation: AVCaptureDevice.RotationCoordinator?
        private var observation: NSKeyValueObservation?

        func start(found: @escaping ([String]) -> Void, unavailable: @escaping () -> Void) {
            active = true
            video.videoGravity = .resizeAspectFill
            video.session = reader.session
            for name in [AVCaptureSession.runtimeErrorNotification, AVCaptureSession.wasInterruptedNotification] {
                NotificationCenter.default.addObserver(self, selector: #selector(interrupted(_:)),
                                                       name: name, object: reader.session)
            }
            onFailure = unavailable
            reader.start { [weak self] event in
                guard let self, self.active else { return }
                switch event {
                case .ready(let device):
                    self.rotation = AVCaptureDevice.RotationCoordinator(device: device, previewLayer: self.video)
                    self.observation = self.rotation?.observe(\.videoRotationAngleForHorizonLevelPreview, options: [.initial, .new]) {
                        [weak self] _, _ in
                        DispatchQueue.main.async { self?.updateRotation() }
                    }
                case .codes(let values): found(values)
                case .unavailable: unavailable()
                }
            }
        }

        private var onFailure: (() -> Void)?
        @objc private nonisolated func interrupted(_ notification: Notification) {
            DispatchQueue.main.async { [weak self] in self?.onFailure?() }
        }

        private func updateRotation() {
            guard let angle = rotation?.videoRotationAngleForHorizonLevelPreview,
                  let connection = video.connection, connection.isVideoRotationAngleSupported(angle) else { return }
            connection.videoRotationAngle = angle
        }

        func stop() {
            active = false
            onFailure = nil
            NotificationCenter.default.removeObserver(self)
            observation = nil
            rotation = nil
            reader.stop()
        }
    }
}

/// A single serial queue owns the session, device configuration and metadata callbacks.
/// The output supplies QR strings only. No video frames are recorded or exported.
private final class QRReader: NSObject, AVCaptureMetadataOutputObjectsDelegate, @unchecked Sendable {
    enum Event { case ready(AVCaptureDevice), codes([String]), unavailable }
    let session = AVCaptureSession()
    private let queue = DispatchQueue(label: "wozai.identity-camera", qos: .userInitiated)
    private var callback: (@MainActor (Event) -> Void)?
    private var device: AVCaptureDevice?
    private var resetFocus: DispatchWorkItem?

    func start(_ notify: @escaping @MainActor (Event) -> Void) {
        queue.async { [self] in
            callback = notify
            guard let camera = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back)
                    ?? AVCaptureDevice.default(for: .video),
                  let input = try? AVCaptureDeviceInput(device: camera) else { send(.unavailable); return }
            let output = AVCaptureMetadataOutput()
            session.beginConfiguration()
            if session.canSetSessionPreset(.high) { session.sessionPreset = .high }
            guard session.canAddInput(input) else { session.commitConfiguration(); send(.unavailable); return }
            session.addInput(input)
            guard session.canAddOutput(output) else { session.commitConfiguration(); send(.unavailable); return }
            session.addOutput(output)
            guard output.availableMetadataObjectTypes.contains(.qr) else {
                session.commitConfiguration(); send(.unavailable); return
            }
            output.metadataObjectTypes = [.qr]
            output.setMetadataObjectsDelegate(self, queue: queue)
            session.commitConfiguration()
            device = camera
            session.startRunning()
            send(session.isRunning ? .ready(camera) : .unavailable)
        }
    }

    private func send(_ event: Event) {
        guard let callback else { return }
        DispatchQueue.main.async { callback(event) }
    }

    func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject],
                        from connection: AVCaptureConnection) {
        let values = objects.compactMap { ($0 as? AVMetadataMachineReadableCodeObject)?.stringValue }
        guard values.count == 1, let text = values.first, text.utf8.count <= 128 else { return }
        send(.codes(values))
        callback = nil
    }

    func zoom(to factor: CGFloat) {
        queue.async { [self] in
            guard let device, (try? device.lockForConfiguration()) != nil else { return }
            defer { device.unlockForConfiguration() }
            device.videoZoomFactor = max(device.minAvailableVideoZoomFactor, min(device.maxAvailableVideoZoomFactor, factor))
        }
    }

    func focus(at point: CGPoint) {
        queue.async { [self] in
            resetFocus?.cancel()
            meter(at: point, continuous: false)
            let reset = DispatchWorkItem { [weak self] in
                self?.meter(at: CGPoint(x: 0.5, y: 0.5), continuous: true)
            }
            resetFocus = reset
            queue.asyncAfter(deadline: .now() + 3, execute: reset)
        }
    }

    private func meter(at point: CGPoint, continuous: Bool) {
        guard let device, (try? device.lockForConfiguration()) != nil else { return }
        defer { device.unlockForConfiguration() }
        if device.isFocusPointOfInterestSupported { device.focusPointOfInterest = point }
        let mode: AVCaptureDevice.FocusMode = continuous ? .continuousAutoFocus : .autoFocus
        if device.isFocusModeSupported(mode) { device.focusMode = mode }
        if device.isExposurePointOfInterestSupported, device.isExposureModeSupported(.continuousAutoExposure) {
            device.exposurePointOfInterest = point
            device.exposureMode = .continuousAutoExposure
        }
    }

    func stop() {
        queue.async { [self] in
            callback = nil
            resetFocus?.cancel()
            session.stopRunning()
            device = nil
        }
    }
}
#endif
