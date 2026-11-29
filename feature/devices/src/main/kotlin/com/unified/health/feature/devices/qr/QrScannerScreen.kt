package com.unified.health.feature.devices.qr

import android.Manifest
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.unified.health.core.designsystem.permission.RuntimePermissions
import com.unified.health.core.designsystem.theme.Gaps
import com.unified.health.core.designsystem.theme.Spacing
import com.unified.health.feature.devices.R
import com.unified.health.feature.devices.openAppSettings
import java.net.URI
import java.util.concurrent.Executors
import com.unified.health.core.designsystem.R as DesignSystemR

/**
 * "Pair with QR code" camera screen: CameraX preview + [ImageAnalysis] decoded with ZXing core
 * ([QrCodeAnalyzer]). Calls [onResult] once with the raw decoded text and does not call it again;
 * the caller is responsible for dismissing this screen (which tears down the camera).
 */
@Composable
internal fun QrScannerScreen(onResult: (String) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var hasPermission by rememberSaveable {
        mutableStateOf(RuntimePermissions.allGranted(context, RuntimePermissions.camera))
    }
    var hasRequestedOnce by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
        hasRequestedOnce = true
    }

    // Opaque root: this composable is hosted in a full-screen Dialog whose window is transparent,
    // so without a surface the scanner (and the permission rationale) drew straight over the
    // Devices screen. The camera preview fills it when permission is granted.
    Surface(
        modifier = Modifier.fillMaxSize().testTag("qr_scanner"),
        color = MaterialTheme.colorScheme.background,
    ) {
        if (hasPermission) {
            QrCameraPreview(
                onResult = { raw ->
                    logQrPayloadShape(raw)
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onResult(raw)
                },
                onCancel = onCancel,
            )
        } else {
            val activity = context as? Activity
            val permanentlyDenied = hasRequestedOnce &&
                activity != null &&
                !activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
            QrPermissionRationale(
                permanentlyDenied = permanentlyDenied,
                onRequest = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                onOpenSettings = { context.openAppSettings() },
                onCancel = onCancel,
            )
        }
    }
}

private const val QR_LOG_TAG = "QrScanner"
private val QR_LOG_KEY = Regex("[A-Za-z][A-Za-z0-9_.-]{0,31}")

/**
 * Debug-build diagnostic for a scanned vendor QR (e.g. a new Huawei watch model): logs only the URI
 * host and the query parameter *keys*, never a value — the Huawei cloud token in `r` is a query
 * value and must not reach logcat. Enable with `adb shell setprop log.tag.QrScanner DEBUG`.
 */
private fun logQrPayloadShape(raw: String) {
    if (!Log.isLoggable(QR_LOG_TAG, Log.DEBUG)) return
    val trimmed = raw.trim()
    val host = runCatching { URI(trimmed) }.getOrNull()?.host.orEmpty()
    val query = when {
        '?' in trimmed -> trimmed.substringAfter('?')
        "://" in trimmed -> ""
        else -> trimmed
    }
    val keys = query.substringBefore('#')
        .split('&')
        .filter { '=' in it }
        .map { it.substringBefore('=').trim() }
        .filter { QR_LOG_KEY.matches(it) }
    Log.d(QR_LOG_TAG, "Scanned QR: host=\"$host\" keys=$keys")
}

@Composable
private fun QrCameraPreview(onResult: (String) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var cameraControl by remember { mutableStateOf<CameraControl?>(null) }
    var hasTorch by remember { mutableStateOf(false) }
    var torchOn by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val analysisExecutor = Executors.newSingleThreadExecutor()
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener(
            {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { useCase ->
                        useCase.setAnalyzer(analysisExecutor, QrCodeAnalyzer { raw -> mainHandler.post { onResult(raw) } })
                    }
                runCatching {
                    provider.unbindAll()
                    val camera = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                    cameraControl = camera.cameraControl
                    hasTorch = camera.cameraInfo.hasFlashUnit()
                }
            },
            ContextCompat.getMainExecutor(context),
        )
        onDispose {
            analysisExecutor.shutdown()
            runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() }
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        ViewfinderOverlay(Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize().statusBarsPadding().padding(Spacing.md)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton(onClick = onCancel, modifier = Modifier.testTag("qr_scanner_cancel")) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(DesignSystemR.string.action_cancel), tint = Color.White)
                }
                if (hasTorch) {
                    IconButton(
                        onClick = {
                            torchOn = !torchOn
                            cameraControl?.enableTorch(torchOn)
                        },
                        modifier = Modifier.testTag("qr_scanner_torch"),
                    ) {
                        Icon(
                            if (torchOn) Icons.Outlined.FlashOff else Icons.Outlined.FlashOn,
                            contentDescription = if (torchOn) stringResource(R.string.qr_scanner_torch_off) else stringResource(R.string.qr_scanner_torch_on),
                            tint = Color.White,
                        )
                    }
                }
            }
            Text(
                stringResource(R.string.qr_scanner_instructions),
                color = Color.White,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = Spacing.xl),
            )
        }
    }
}

@Composable
private fun ViewfinderOverlay(modifier: Modifier = Modifier) {
    val scrim = Color.Black.copy(alpha = 0.55f)
    Canvas(modifier) {
        val boxSize = size.minDimension * 0.65f
        val left = (size.width - boxSize) / 2f
        val top = (size.height - boxSize) / 2f
        drawRect(scrim, topLeft = Offset.Zero, size = Size(size.width, top))
        drawRect(scrim, topLeft = Offset(0f, top + boxSize), size = Size(size.width, size.height - top - boxSize))
        drawRect(scrim, topLeft = Offset(0f, top), size = Size(left, boxSize))
        drawRect(scrim, topLeft = Offset(left + boxSize, top), size = Size(size.width - left - boxSize, boxSize))
        drawRect(
            Color.White,
            topLeft = Offset(left, top),
            size = Size(boxSize, boxSize),
            style = Stroke(width = 3.dp.toPx()),
        )
    }
}

@Composable
private fun QrPermissionRationale(
    permanentlyDenied: Boolean,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
    onCancel: () -> Unit,
) {
    // An opaque themed surface is what the rationale was missing: it lives inside a full-screen
    // scanner dialog whose window is transparent until the camera preview composes, so the plain
    // Column used to render straight over the Devices screen (unreadable in both themes). The
    // camera preview is only composed once permission is granted, so this blocks that slot until
    // the user answers.
    Surface(
        modifier = Modifier.fillMaxSize().testTag("qr_permission_dialog"),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(Gaps.screenHorizontal),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ElevatedCard(Modifier.widthIn(max = 480.dp).fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(Gaps.cardPadding),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Gaps.sectionGap),
                ) {
                    Text(
                        stringResource(R.string.camera_permission_title),
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("qr_permission_title"),
                    )
                    Text(
                        stringResource(R.string.camera_permission_message),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    if (permanentlyDenied) {
                        ElevatedButton(
                            onClick = onOpenSettings,
                            modifier = Modifier.fillMaxWidth().testTag("qr_permission_settings"),
                        ) { Text(stringResource(R.string.open_settings)) }
                    } else {
                        ElevatedButton(
                            onClick = onRequest,
                            modifier = Modifier.fillMaxWidth().testTag("qr_permission_allow"),
                        ) { Text(stringResource(R.string.camera_permission_grant)) }
                    }
                    TextButton(
                        onClick = onCancel,
                        modifier = Modifier.testTag("qr_permission_cancel"),
                    ) { Text(stringResource(DesignSystemR.string.action_cancel)) }
                }
            }
        }
    }
}
