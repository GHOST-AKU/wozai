package dev.ghost.nearbyim

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.ghost.nearbyim.next.AppIcon
import dev.ghost.nearbyim.next.t

class NextQrScanActivity : NextToolActivity() {
    private lateinit var preview: QrCameraPreview
    private var granted by mutableStateOf(false)
    private var cameraUnavailable by mutableStateOf(false)
    private var focusState by mutableStateOf(QrCameraFocus.State.UNAVAILABLE)
    private var focusIndicator by mutableStateOf<Rect?>(null)
    private var manualFocus by mutableStateOf(false)
    private var imageUnavailable by mutableStateOf(false)
    private var permissionRequested = false

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        granted = allowed
        if (allowed) preview.retry()
    }
    private val selectImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && uri.scheme == "content") {
            setResult(RESULT_OK, Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        granted = hasPermission()
        permissionRequested = savedInstanceState?.getBoolean("cameraPermissionRequested") ?: false
        preview = QrCameraPreview(this, AndroidText.get(this, "verificationFocusHint"), object : QrCameraPreview.Listener {
            override fun decoded(code: String) {
                setResult(RESULT_OK, Intent().putExtra("code", code))
                finish()
            }

            override fun unavailable() { cameraUnavailable = true }

            override fun focusChanged(state: QrCameraFocus.State, indicator: Rect?, manual: Boolean) {
                focusState = state
                focusIndicator = indicator
                manualFocus = manual
            }
        })
        setToolContent { ScanPage() }
        if (!granted && savedInstanceState == null) requestCamera()
    }

    override fun onResume() {
        super.onResume()
        granted = hasPermission()
        cameraUnavailable = false
        preview.start()
    }

    override fun onPause() {
        preview.stop()
        super.onPause()
    }

    override fun onDestroy() {
        preview.close()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("cameraPermissionRequested", permissionRequested)
        super.onSaveInstanceState(outState)
    }

    private fun hasPermission(): Boolean = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun requestCamera() {
        if (permissionRequested && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } else {
            permissionRequested = true
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun chooseImage() {
        imageUnavailable = false
        try { selectImage.launch(arrayOf("image/*")) }
        catch (_: ActivityNotFoundException) { imageUnavailable = true }
    }

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
    @Composable
    private fun ScanPage() {
        Column(Modifier.fillMaxSize().testTag("next-qr-scanner"), horizontalAlignment = Alignment.CenterHorizontally) {
            TopAppBar(title = { Text(t("verificationScan")) }, windowInsets = WindowInsets(0),
                navigationIcon = { IconButton(onClick = ::finish) { AppIcon(R.drawable.outline_arrow_back_24, t("close")) } })
            Box(Modifier.weight(1f).widthIn(max = 840.dp).fillMaxWidth().background(Color.Black),
                contentAlignment = Alignment.Center) {
                AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize())
                if (granted && !cameraUnavailable) ScanGuide(focusState, focusIndicator.takeIf { manualFocus })
                else Icon(painterResource(R.drawable.outline_qr_code_scanner_24), null,
                    modifier = Modifier.size(36.dp), tint = Color.White)
            }
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val status = when {
                    imageUnavailable -> t("verificationReadFailed")
                    !granted -> t("verificationCameraPermission")
                    cameraUnavailable -> t("verificationCameraUnavailable")
                    manualFocus && focusState == QrCameraFocus.State.FOCUSING -> t("verificationFocusing")
                    manualFocus && focusState == QrCameraFocus.State.FOCUSED -> t("verificationFocusLocked")
                    manualFocus && focusState == QrCameraFocus.State.FAILED -> t("verificationFocusFailed")
                    else -> stringResource(R.string.next_scan_position)
                }
                Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (granted && !cameraUnavailable) {
                        OutlinedButton(onClick = preview::refocus, enabled = focusState != QrCameraFocus.State.UNAVAILABLE) {
                            AppIcon(R.drawable.outline_refresh_24)
                            Spacer(Modifier.width(8.dp))
                            Text(t("verificationRefocus"))
                        }
                    } else if (!granted) {
                        OutlinedButton(onClick = ::requestCamera) {
                            Text(stringResource(R.string.next_scan_allow_camera))
                        }
                    } else {
                        OutlinedButton(onClick = { cameraUnavailable = false; preview.retry() }) { Text(t("attachmentRetry")) }
                    }
                    TextButton(onClick = ::chooseImage) { Text(t("verificationImage")) }
                }
            }
        }
    }
}

@Composable
private fun ScanGuide(focus: QrCameraFocus.State, indicator: Rect?) {
    Canvas(Modifier.fillMaxSize()) {
        val side = minOf(300.dp.toPx(), size.minDimension * .72f)
        val left = (size.width - side) / 2f
        val top = (size.height - side) / 2f
        val right = left + side
        val bottom = top + side
        val shade = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
            addRect(androidx.compose.ui.geometry.Rect(left, top, right, bottom))
        }
        drawPath(shade, Color.Black.copy(alpha = .42f))
        val corner = side * .14f
        val brackets = Path().apply {
            moveTo(left, top + corner); lineTo(left, top); lineTo(left + corner, top)
            moveTo(right - corner, top); lineTo(right, top); lineTo(right, top + corner)
            moveTo(right, bottom - corner); lineTo(right, bottom); lineTo(right - corner, bottom)
            moveTo(left + corner, bottom); lineTo(left, bottom); lineTo(left, bottom - corner)
        }
        drawPath(brackets, Color.White, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
        if (indicator != null) {
            val color = when (focus) {
                QrCameraFocus.State.FOCUSED -> Color(0xFF9DE9AF)
                QrCameraFocus.State.FAILED -> Color(0xFFFFBAA9)
                else -> Color.White
            }
            drawRoundRect(color, Offset(indicator.left.toFloat(), indicator.top.toFloat()),
                Size(indicator.width().toFloat(), indicator.height().toFloat()), CornerRadius(8.dp.toPx()),
                style = Stroke(width = 2.dp.toPx()))
        }
    }
}
