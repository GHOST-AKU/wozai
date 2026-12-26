package dev.ghost.nearbyim

import android.os.SystemClock
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.viewfinder.compose.MutableCoordinateTransformer
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.Observer
import dev.ghost.nearbyim.verification.QrCodes
import kotlinx.coroutines.*
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal enum class ScanFocus { UNAVAILABLE, IDLE, FOCUSING, FOCUSED, FAILED }

/** One session per resumed scanner. Camera and Compose state are owned by the main thread. */
internal class QrScanner(private val owner: ComponentActivity) {
    private val main = ContextCompat.getMainExecutor(owner)
    private val preview = Preview.Builder().build()
    private var surface by mutableStateOf<SurfaceRequest?>(null)
    private var camera: Camera? = null
    private var focusJob: Job? = null
    private var scope: CoroutineScope? = null
    var focus by mutableStateOf(ScanFocus.UNAVAILABLE)
        private set
    var indicator by mutableStateOf<Offset?>(null)
        private set

    suspend fun run(decoded: (String) -> Unit, unavailable: () -> Unit) = coroutineScope {
        val provider = ProcessCameraProvider.awaitInstance(owner)
        val selector = when {
            provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
            provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
            else -> return@coroutineScope unavailable()
        }
        val resolution = ResolutionSelector.Builder().setResolutionStrategy(
            ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
        ).build()
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(resolution)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        val worker = Executors.newSingleThreadExecutor()
        val observer = Observer<CameraState> { state ->
            if (isActive && state.error != null) unavailable()
        }
        scope = this
        var delivered = false
        try {
            preview.setSurfaceProvider(main) { request ->
                if (isActive) surface = request else request.willNotProvideSurface()
            }
            analysis.setAnalyzer(worker, QrAnalyzer { text ->
                main.execute {
                    if (isActive && !delivered && !owner.isFinishing &&
                        owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        delivered = true
                        decoded(text)
                    }
                }
            })
            val bound = provider.bindToLifecycle(owner, selector, preview, analysis)
            camera = bound
            bound.cameraInfo.cameraState.observe(owner, observer)
            focus = ScanFocus.IDLE
            awaitCancellation()
        } finally {
            camera?.cameraInfo?.cameraState?.removeObserver(observer)
            focusJob?.cancel()
            camera = null
            scope = null
            analysis.clearAnalyzer()
            preview.setSurfaceProvider(null)
            provider.unbind(preview, analysis)
            surface = null
            worker.shutdown()
        }
    }

    @Composable
    fun Viewfinder(description: String, modifier: Modifier) {
        val request = surface ?: return
        val transformer = remember(request) { MutableCoordinateTransformer() }
        CameraXViewfinder(
            surfaceRequest = request,
            coordinateTransformer = transformer,
            modifier = modifier.semantics { contentDescription = description }
                .pointerInput(request) {
                    detectTapGestures { tap ->
                        // The viewfinder's inverse transform accounts for rotation, crop and mirroring.
                        val point = with(transformer) { tap.transform() }
                        focusAt(point, tap)
                    }
                }
        )
    }

    fun refocus() {
        val size = surface?.resolution ?: return
        focusAt(Offset(size.width / 2f, size.height / 2f), null)
    }

    private fun focusAt(position: Offset, tap: Offset?) {
        val device = camera ?: return
        val size = surface?.resolution ?: return
        val w = size.width.toFloat()
        val h = size.height.toFloat()
        if (!position.x.isFinite() || !position.y.isFinite()) return
        val point = SurfaceOrientedMeteringPointFactory(w, h, preview)
            .createPoint(position.x.coerceIn(0f, w), position.y.coerceIn(0f, h))
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3, TimeUnit.SECONDS).build()
        focusJob?.cancel()
        focusJob = scope?.launch {
            indicator = tap
            focus = ScanFocus.FOCUSING
            try {
                val future = device.cameraControl.startFocusAndMetering(action)
                val success = suspendCancellableCoroutine { continuation ->
                    future.addListener({
                        if (continuation.isActive) continuation.resumeWith(runCatching { future.get().isFocusSuccessful })
                    }, main)
                }
                focus = if (success) ScanFocus.FOCUSED else ScanFocus.FAILED
            } catch (_: Exception) {
                ensureActive()
                focus = ScanFocus.FAILED
            }
            delay(1800)
            indicator = null
            focus = ScanFocus.IDLE
        }
    }
}

/** Read the Y plane directly, including row padding. Never retain an ImageProxy between frames. */
private class QrAnalyzer(private val onCode: (String) -> Unit) : ImageAnalysis.Analyzer {
    private var nextFrame = 0L
    private var pixels = ByteArray(0)

    override fun analyze(image: ImageProxy) {
        try {
            val now = SystemClock.elapsedRealtime()
            if (now < nextFrame) return
            nextFrame = now + 250
            val plane = image.planes.firstOrNull() ?: return
            val crop = image.cropRect
            val width = crop.width()
            val height = crop.height()
            if (width !in 1..2048 || height !in 1..2048 || plane.pixelStride < 1) return
            val buffer = plane.buffer.duplicate()
            val start = buffer.position() + crop.top * plane.rowStride + crop.left * plane.pixelStride
            val last = start.toLong() + (height - 1L) * plane.rowStride + (width - 1L) * plane.pixelStride
            if (start < 0 || last >= buffer.limit()) return
            if (pixels.size < width * height) pixels = ByteArray(width * height)
            for (y in 0 until height) {
                val row = start + y * plane.rowStride
                if (plane.pixelStride == 1) {
                    buffer.position(row)
                    buffer.get(pixels, y * width, width)
                } else {
                    for (x in 0 until width) pixels[y * width + x] = buffer.get(row + x * plane.pixelStride)
                }
            }
            QrCodes.decodeLuma(pixels, width, height)?.let(onCode)
        } catch (_: RuntimeException) {
            // Discard an unreadable frame. A camera state error is handled by the lifecycle observer.
        } finally {
            image.close()
        }
    }
}
