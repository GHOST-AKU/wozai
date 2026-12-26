@preconcurrency import AVFoundation
import PhotosUI
import SwiftUI
#if os(iOS)
import UIKit
#else
import AppKit
import Vision
#endif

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
    #if os(macOS)
    @State private var focusSupported = false
    #endif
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
                    #if os(macOS)
                    HStack {
                        Button("Refocus", systemImage: "scope") { focus = FocusTarget(point: nil) }
                            .disabled(!focusSupported)
                        Slider(value: $zoom, in: 1...5) { Text("Zoom") }
                            .frame(maxWidth: 220)
                        Spacer()
                        Button("Choose from Photos", systemImage: "photo.on.rectangle") { choosing = true }
                    }.padding([.horizontal, .bottom])
                    #else
                    Text("Point at the identity QR code. Tap to focus.")
                        .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                        .padding(.horizontal)
                    #endif
                } else if failed || authorization == .denied || authorization == .restricted {
                    ContentUnavailableView {
                        Label("Camera unavailable", systemImage: "camera.fill")
                    } description: {
                        Text("Camera unavailable. Read an exported QR image or compare the full code.")
                    } actions: {
                        if authorization == .denied {
                            Button("Open Settings") {
                                #if os(iOS)
                                if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                                #else
                                if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Camera") {
                                    openURL(url)
                                }
                                #endif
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
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                #if os(macOS)
                if !live {
                    ToolbarItem(placement: .primaryAction) {
                        Button("Choose from Photos", systemImage: "photo.on.rectangle") { choosing = true }
                    }
                }
                #else
                ToolbarItemGroup(placement: .bottomBar) {
                    Button("Choose from Photos", systemImage: "photo.on.rectangle") { choosing = true }
                    Spacer()
                    if live {
                        Button("Refocus", systemImage: "scope") { focus = FocusTarget(point: nil) }
                    }
                }
                #endif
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
            #if os(macOS)
            let feed = CameraFeed(zoom: max(1, min(5, zoom * pinch)), focus: focus,
                                  focusAvailable: { focusSupported = $0 },
                                  found: { if live { found($0) } },
                                  unavailable: { if live { failed = true } })
            #else
            let feed = CameraFeed(zoom: max(1, min(5, zoom * pinch)), focus: focus, found: { codes in
                if live { found(codes) }
            }, unavailable: { if live { failed = true } })
            #endif
            feed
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
            .onTapGesture { point in
                #if os(macOS)
                guard focusSupported else { return }
                #endif
                focus = FocusTarget(point: point)
            }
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
#if os(iOS)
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

#else
private struct CameraFeed: NSViewRepresentable {
    let zoom: CGFloat
    let focus: FocusTarget?
    let focusAvailable: (Bool) -> Void
    let found: ([String]) -> Void
    let unavailable: () -> Void

    func makeNSView(context: Context) -> Preview {
        let view = Preview()
        view.start(found: found, unavailable: unavailable, focusAvailable: focusAvailable)
        return view
    }

    func updateNSView(_ view: Preview, context: Context) {
        if view.zoom != zoom {
            view.zoom = zoom
            view.needsLayout = true
        }
        if let focus, view.lastFocus != focus.id {
            view.lastFocus = focus.id
            let point = focus.point ?? CGPoint(x: view.bounds.midX, y: view.bounds.midY)
            view.focus(at: point)
        }
    }

    static func dismantleNSView(_ view: Preview, coordinator: ()) { view.stop() }

    final class Preview: NSView {
        private let reader = QRReader()
        private lazy var video = AVCaptureVideoPreviewLayer(session: reader.session)
        private var failure: (() -> Void)?
        var lastFocus: UUID?
        var zoom: CGFloat = 1

        func start(found: @escaping ([String]) -> Void, unavailable: @escaping () -> Void,
                   focusAvailable: @escaping (Bool) -> Void) {
            wantsLayer = true
            layer?.masksToBounds = true
            video.videoGravity = .resizeAspectFill
            layer?.addSublayer(video)
            failure = unavailable
            for name in [AVCaptureSession.runtimeErrorNotification, AVCaptureSession.wasInterruptedNotification] {
                NotificationCenter.default.addObserver(self, selector: #selector(interrupted(_:)),
                                                       name: name, object: reader.session)
            }
            reader.start { [weak self] event in
                guard let self, self.failure != nil else { return }
                switch event {
                case .ready(let camera):
                    focusAvailable(camera.isFocusPointOfInterestSupported && camera.isFocusModeSupported(.autoFocus))
                    self.needsLayout = true
                case .codes(let codes): found(codes)
                case .unavailable: unavailable()
                }
            }
        }

        override func layout() {
            super.layout()
            guard bounds.width > 0, bounds.height > 0 else { return }
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            video.frame = bounds.insetBy(dx: (1 - zoom) * bounds.width / 2,
                                         dy: (1 - zoom) * bounds.height / 2)
            CATransaction.commit()
            guard video.connection != nil, let layer else { return }
            let viewport = video.convert(layer.bounds, from: layer)
            reader.setRegion(video.metadataOutputRectConverted(fromLayerRect: viewport))
        }

        func focus(at point: CGPoint) {
            guard let layer, video.connection != nil else { return }
            let local = CGPoint(x: point.x, y: isFlipped ? point.y : bounds.height - point.y)
            let pixel = video.convert(local, from: layer)
            reader.focus(at: video.captureDevicePointConverted(fromLayerPoint: pixel))
        }

        @objc private nonisolated func interrupted(_ notification: Notification) {
            DispatchQueue.main.async { [weak self] in self?.failure?() }
        }

        func stop() {
            failure = nil
            NotificationCenter.default.removeObserver(self)
            reader.stop()
        }
    }
}
#endif

/// One serial queue owns capture and recognition. No video frames are saved or exported.
private final class QRReader: NSObject, @unchecked Sendable {
    enum Event { case ready(AVCaptureDevice), codes([String]), unavailable }
    let session = AVCaptureSession()
    private let queue = DispatchQueue(label: "wozai.identity-camera", qos: .userInitiated)
    private var callback: (@MainActor (Event) -> Void)?
    private var device: AVCaptureDevice?
    private var resetFocus: DispatchWorkItem?

    func start(_ notify: @escaping @MainActor (Event) -> Void) {
        queue.async { [self] in
            callback = notify
            #if os(macOS)
            let selected = AVCaptureDevice.default(for: .video)
            let output = AVCaptureVideoDataOutput()
            output.alwaysDiscardsLateVideoFrames = true
            #else
            let selected = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back)
                ?? AVCaptureDevice.default(for: .video)
            let output = AVCaptureMetadataOutput()
            #endif
            guard let camera = selected, let input = try? AVCaptureDeviceInput(device: camera) else {
                send(.unavailable); return
            }
            session.beginConfiguration()
            if session.canSetSessionPreset(.high) { session.sessionPreset = .high }
            guard session.canAddInput(input) else { session.commitConfiguration(); send(.unavailable); return }
            session.addInput(input)
            guard session.canAddOutput(output) else { session.commitConfiguration(); send(.unavailable); return }
            session.addOutput(output)
            #if os(macOS)
            output.setSampleBufferDelegate(self, queue: queue)
            #else
            guard output.availableMetadataObjectTypes.contains(.qr) else {
                session.commitConfiguration(); send(.unavailable); return
            }
            output.metadataObjectTypes = [.qr]
            output.setMetadataObjectsDelegate(self, queue: queue)
            #endif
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

    #if os(macOS)
    private var nextFrame: Double = 0
    private var region: CGRect?

    // Preview coordinates start at the top left. Vision uses the lower left.
    func setRegion(_ visible: CGRect) {
        let rect = visible.intersection(CGRect(x: 0, y: 0, width: 1, height: 1))
        guard !rect.isEmpty else { return }
        queue.async { [self] in
            region = CGRect(x: rect.minX, y: 1 - rect.maxY, width: rect.width, height: rect.height)
        }
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer,
                       from connection: AVCaptureConnection) {
        let now = CMSampleBufferGetPresentationTimeStamp(sampleBuffer).seconds
        guard callback != nil, let region, now >= nextFrame,
              let pixels = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        nextFrame = now + 0.25
        let request = VNDetectBarcodesRequest()
        request.symbologies = [.qr]
        request.regionOfInterest = region
        do {
            try VNImageRequestHandler(cvPixelBuffer: pixels, options: [:]).perform([request])
            guard let results = request.results, results.count == 1,
                  let code = results.first?.payloadStringValue, code.utf8.count <= 128 else { return }
            send(.codes([code]))
            callback = nil
        } catch { return }
    }
    #else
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

    #endif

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

#if os(macOS)
extension QRReader: AVCaptureVideoDataOutputSampleBufferDelegate {}
#else
extension QRReader: AVCaptureMetadataOutputObjectsDelegate {}
#endif
