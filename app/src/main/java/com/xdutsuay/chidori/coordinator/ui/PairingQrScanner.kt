package com.xdutsuay.chidori.coordinator.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.xdutsuay.chidori.R
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Visible states of the S6b pairing QR scanner (spec §2.5/§2.6). */
enum class QrScannerUiState {
    SCANNING,
    RATIONALE,
    PERMANENT_DENIAL,
    NO_HARDWARE,
    DECODER_UNAVAILABLE,
    /** Non-chidori QR: inline hint while the camera keeps scanning. */
    INVALID_QR,
    /** Existing `pairingLinkError` from the parser; camera already released. */
    LINK_ERROR,
}

/**
 * Full-screen S6b camera scanner. Mounted only after the user taps "Scan QR code", so
 * [Manifest.permission.CAMERA] is requested at tap time (never on screen entry or start).
 *
 * CameraX `Preview` + `ImageAnalysis` (STRATEGY_KEEP_ONLY_LATEST) are bound only while
 * permission is granted and the lifecycle is resumed; `unbindAll()` runs on pause and
 * on dispose. ZXing decoding runs on the single-threaded analysis executor, never the
 * main thread, and the raw `chidori://pair` payload is handed to [onPayloadDecoded]
 * (which routes through `ChidoriViewModel.acceptPairingLink`).
 */
@Composable
fun PairingQrScanner(
    onDismiss: () -> Unit,
    onPayloadDecoded: (String) -> Unit,
    onPasteLinkInstead: () -> Unit,
    linkError: String? = null,
    qrCameraAvailable: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val throttle = remember { QrScanThrottle() }
    val currentOnPayload by rememberUpdatedState(onPayloadDecoded)
    val currentOnPaste by rememberUpdatedState(onPasteLinkInstead)

    var permissionDecision by remember { mutableStateOf<QrPermissionDecision?>(null) }
    var lifecycleResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var surfaceRequest by remember { mutableStateOf<SurfaceRequest?>(null) }
    var cameraBindFailed by remember { mutableStateOf(false) }
    var decoderUnavailable by remember { mutableStateOf(false) }
    var invalidQrMessage by remember { mutableStateOf<String?>(null) }
    var cameraStopped by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { analysisExecutor.shutdownNow() }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionDecision = cameraPermissionState(
            hasCameraFeature = qrCameraAvailable,
            permissionGranted = granted,
            permissionAskedBefore = true,
            shouldShowRationale = activity?.shouldShowRequestPermissionRationale(
                Manifest.permission.CAMERA,
            ) == true,
        )
    }

    // This composable only exists while the scanner sheet is open (tap-time request).
    LaunchedEffect(qrCameraAvailable) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        permissionDecision = cameraPermissionState(
            hasCameraFeature = qrCameraAvailable,
            permissionGranted = granted,
            permissionAskedBefore = false,
            shouldShowRationale = activity?.shouldShowRequestPermissionRationale(
                Manifest.permission.CAMERA,
            ) == true,
        )
        if (permissionDecision == QrPermissionDecision.REQUEST) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Foreground-only camera binding: pause unbinds immediately, resume rebinds.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> lifecycleResumed = true
                Lifecycle.Event.ON_PAUSE -> lifecycleResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val bindCamera = permissionDecision == QrPermissionDecision.GRANTED &&
        lifecycleResumed &&
        !cameraBindFailed &&
        !decoderUnavailable &&
        !cameraStopped

    DisposableEffect(bindCamera, lifecycleOwner) {
        var provider: ProcessCameraProvider? = null
        var preview: Preview? = null
        var disposed = false
        if (bindCamera) {
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener(
                {
                    if (disposed) return@addListener
                    try {
                        val resolved = future.get()
                        provider = resolved
                        val builtPreview = Preview.Builder().build()
                        preview = builtPreview
                        val analysis = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                        analysis.setAnalyzer(analysisExecutor) { image ->
                            analyzePairingFrame(
                                image = image,
                                throttle = throttle,
                                onPairingPayload = { payload ->
                                    mainHandler.post {
                                        if (disposed) return@post
                                        // Release the camera on a pairing payload; the
                                        // ViewModel decides whether to close the sheet or
                                        // keep it up with the parser's inline error.
                                        cameraStopped = true
                                        invalidQrMessage = null
                                        currentOnPayload(payload)
                                    }
                                },
                                onNonPairingPayload = {
                                    mainHandler.post {
                                        if (!disposed) {
                                            invalidQrMessage = context.getString(
                                                R.string.pairing_qr_not_pairing_code,
                                            )
                                        }
                                    }
                                },
                                onDecoderUnavailable = {
                                    mainHandler.post {
                                        if (!disposed) decoderUnavailable = true
                                    }
                                },
                            )
                        }
                        resolved.unbindAll()
                        resolved.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            builtPreview,
                            analysis,
                        )
                        builtPreview.setSurfaceProvider { request ->
                            if (!disposed) surfaceRequest = request
                        }
                    } catch (_: Exception) {
                        if (!disposed) cameraBindFailed = true
                    }
                },
                ContextCompat.getMainExecutor(context),
            )
        }
        onDispose {
            disposed = true
            preview?.setSurfaceProvider(null)
            provider?.unbindAll()
            surfaceRequest = null
        }
    }

    val viewState = when {
        !qrCameraAvailable || permissionDecision == QrPermissionDecision.NO_HARDWARE ->
            QrScannerUiState.NO_HARDWARE
        permissionDecision == QrPermissionDecision.RATIONALE -> QrScannerUiState.RATIONALE
        permissionDecision == QrPermissionDecision.PERMANENTLY_DENIED ->
            QrScannerUiState.PERMANENT_DENIAL
        cameraBindFailed || decoderUnavailable -> QrScannerUiState.DECODER_UNAVAILABLE
        linkError != null -> QrScannerUiState.LINK_ERROR
        invalidQrMessage != null -> QrScannerUiState.INVALID_QR
        else -> QrScannerUiState.SCANNING
    }

    PairingQrScannerChrome(
        viewState = viewState,
        message = linkError ?: invalidQrMessage,
        onDismiss = onDismiss,
        onPasteLinkInstead = onPasteLinkInstead,
        onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
        onOpenSettings = {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                currentOnPaste()
            }
        },
        onEnterCodeInstead = onDismiss,
        preview = { previewModifier ->
            val request = surfaceRequest
            if (request != null) {
                CameraXViewfinder(surfaceRequest = request, modifier = previewModifier)
            }
        },
        modifier = modifier,
    )
}

/**
 * Camera-free presentation of the scanner states (also used by Paparazzi snapshots).
 * [preview] is supplied by [PairingQrScanner] when CameraX is bound; snapshots pass
 * the default no-op so no camera hardware is needed.
 */
@Composable
fun PairingQrScannerChrome(
    viewState: QrScannerUiState,
    onDismiss: () -> Unit,
    onPasteLinkInstead: () -> Unit,
    message: String? = null,
    onRequestPermission: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onEnterCodeInstead: () -> Unit = onDismiss,
    preview: @Composable (Modifier) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .systemBarsPadding(),
    ) {
        if (viewState == QrScannerUiState.SCANNING || viewState == QrScannerUiState.INVALID_QR) {
            preview(Modifier.fillMaxSize())
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f)),
        )

        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.pairing_qr_title),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(PAIRING_QR_MIN_TOUCH_TARGET_DP.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.pairing_qr_close),
                    tint = Color.White,
                )
            }
        }

        when (viewState) {
            QrScannerUiState.SCANNING, QrScannerUiState.INVALID_QR -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val frameDescription = stringResource(R.string.pairing_qr_frame_description)
                    Box(
                        modifier = Modifier
                            .size(260.dp)
                            .border(3.dp, Color.White, RoundedCornerShape(16.dp))
                            .semantics(mergeDescendants = true) {
                                contentDescription = frameDescription
                            },
                    )
                    Spacer(Modifier.height(20.dp))
                    Text(
                        text = stringResource(R.string.pairing_qr_instructions),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                    )
                    if (message != null) {
                        val errorDescription = stringResource(
                            R.string.pairing_qr_link_error_description,
                            message,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Assertive
                                contentDescription = errorDescription
                            },
                        )
                    }
                }
            }

            QrScannerUiState.LINK_ERROR -> ScannerMessageCard(
                title = stringResource(R.string.pairing_link_stage_failed),
                body = message ?: stringResource(R.string.pairing_link_error_malformed),
                onPasteLinkInstead = onPasteLinkInstead,
                modifier = Modifier.align(Alignment.Center),
            )

            QrScannerUiState.NO_HARDWARE -> ScannerMessageCard(
                title = stringResource(R.string.pairing_qr_no_hardware_title),
                body = stringResource(R.string.pairing_qr_no_hardware_body),
                onPasteLinkInstead = onPasteLinkInstead,
                onEnterCodeInstead = onEnterCodeInstead,
                modifier = Modifier.align(Alignment.Center),
            )

            QrScannerUiState.DECODER_UNAVAILABLE -> ScannerMessageCard(
                title = stringResource(R.string.pairing_qr_decoder_unavailable_title),
                body = stringResource(R.string.pairing_qr_decoder_unavailable_body),
                onPasteLinkInstead = onPasteLinkInstead,
                onEnterCodeInstead = onEnterCodeInstead,
                modifier = Modifier.align(Alignment.Center),
            )

            QrScannerUiState.PERMANENT_DENIAL -> ScannerMessageCard(
                title = stringResource(R.string.pairing_qr_permanent_denial_title),
                body = stringResource(R.string.pairing_qr_permanent_denial_body),
                onPasteLinkInstead = onPasteLinkInstead,
                onOpenSettings = onOpenSettings,
                onEnterCodeInstead = onEnterCodeInstead,
                modifier = Modifier.align(Alignment.Center),
            )

            QrScannerUiState.RATIONALE -> Unit // Rendered as an AlertDialog below.
        }

        if (viewState == QrScannerUiState.SCANNING || viewState == QrScannerUiState.INVALID_QR) {
            TextButton(
                onClick = onPasteLinkInstead,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp)
                    .heightIn(min = PAIRING_QR_MIN_TOUCH_TARGET_DP.dp),
            ) {
                Text(stringResource(R.string.pairing_qr_paste_action), color = Color.White)
            }
        }
    }

    if (viewState == QrScannerUiState.RATIONALE) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.pairing_qr_permission_rationale_title)) },
            text = { Text(stringResource(R.string.pairing_qr_permission_rationale_body)) },
            confirmButton = {
                TextButton(
                    onClick = onRequestPermission,
                    modifier = Modifier.heightIn(min = PAIRING_QR_MIN_TOUCH_TARGET_DP.dp),
                ) {
                    Text(stringResource(R.string.pairing_qr_allow_camera))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onPasteLinkInstead,
                    modifier = Modifier.heightIn(min = PAIRING_QR_MIN_TOUCH_TARGET_DP.dp),
                ) {
                    Text(stringResource(R.string.pairing_qr_paste_action))
                }
            },
        )
    }
}

@Composable
private fun ScannerMessageCard(
    title: String,
    body: String,
    onPasteLinkInstead: () -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    onEnterCodeInstead: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(body, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
            if (onOpenSettings != null) {
                Button(
                    onClick = onOpenSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = PAIRING_QR_MIN_TOUCH_TARGET_DP.dp),
                ) {
                    Text(stringResource(R.string.pairing_qr_open_settings))
                }
                Spacer(Modifier.height(8.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onPasteLinkInstead,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = PAIRING_QR_MIN_TOUCH_TARGET_DP.dp),
                ) {
                    Text(stringResource(R.string.pairing_qr_paste_action))
                }
                if (onEnterCodeInstead != null) {
                    TextButton(
                        onClick = onEnterCodeInstead,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = PAIRING_QR_MIN_TOUCH_TARGET_DP.dp),
                    ) {
                        Text(stringResource(R.string.pairing_qr_enter_code_action))
                    }
                }
            }
        }
    }
}

/** Runs on [analysisExecutor]; never decodes or throws on the main thread. */
private fun analyzePairingFrame(
    image: ImageProxy,
    throttle: QrScanThrottle,
    onPairingPayload: (String) -> Unit,
    onNonPairingPayload: () -> Unit,
    onDecoderUnavailable: () -> Unit,
) {
    try {
        if (!throttle.beginDecode()) return
        try {
            val payload = decodeImageProxy(image)?.let(::sanitizeQrPayload)
            if (payload != null && throttle.shouldEmit(payload)) {
                throttle.markEmitted(payload)
                if (isPairingQrPayload(payload)) {
                    onPairingPayload(payload)
                } else {
                    onNonPairingPayload()
                }
            }
        } catch (_: LinkageError) {
            // ZXing classes stripped/minified away: surface the paste fallback.
            onDecoderUnavailable()
        } finally {
            throttle.endDecode()
        }
    } finally {
        image.close()
    }
}

private fun decodeImageProxy(image: ImageProxy): String? {
    if (image.format != ImageFormat.YUV_420_888 || image.planes.size < 3) return null
    val yPlane = image.planes[0]
    val uPlane = image.planes[1]
    val vPlane = image.planes[2]
    fun copy(buffer: ByteBuffer): ByteArray {
        val duplicate = buffer.duplicate()
        duplicate.rewind()
        val bytes = ByteArray(duplicate.remaining())
        duplicate.get(bytes)
        return bytes
    }
    return decodeQrFromYuv420(
        yBuffer = copy(yPlane.buffer),
        uBuffer = copy(uPlane.buffer),
        vBuffer = copy(vPlane.buffer),
        width = image.width,
        height = image.height,
        yRowStride = yPlane.rowStride,
        uvRowStride = uPlane.rowStride,
        uvPixelStride = uPlane.pixelStride,
        rotationDegrees = image.imageInfo.rotationDegrees,
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
