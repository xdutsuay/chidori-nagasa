package com.xdutsuay.chidori.coordinator.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.coordinator.media.DesktopScreenBudget
import com.xdutsuay.chidori.coordinator.media.DesktopScreenCapability
import com.xdutsuay.chidori.coordinator.media.DesktopScreenFrameDecision
import com.xdutsuay.chidori.coordinator.media.DesktopScreenFrameMeta
import com.xdutsuay.chidori.coordinator.media.DesktopScreenLease
import com.xdutsuay.chidori.coordinator.media.DesktopScreenLeaseCloseReason
import com.xdutsuay.chidori.coordinator.media.canRequestDesktopScreenFrame
import com.xdutsuay.chidori.coordinator.media.checkDesktopScreenFrame
import kotlinx.coroutines.delay

/** One JPEG frame plus the metadata needed for the §3.2 budget check. */
data class DesktopScreenFrame(
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int,
    val capturedAtEpochMillis: Long = 0L,
    val sequence: Long = 0L,
    val mimeType: String = "image/jpeg",
) {
    fun toMeta(): DesktopScreenFrameMeta = DesktopScreenFrameMeta(
        width = width,
        height = height,
        byteCount = jpegBytes.size,
        capturedAtEpochMillis = capturedAtEpochMillis,
        sequence = sequence,
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DesktopScreenFrame) return false
        return jpegBytes.contentEquals(other.jpegBytes) &&
            width == other.width &&
            height == other.height &&
            capturedAtEpochMillis == other.capturedAtEpochMillis &&
            sequence == other.sequence &&
            mimeType == other.mimeType
    }

    override fun hashCode(): Int {
        var result = jpegBytes.contentHashCode()
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + capturedAtEpochMillis.hashCode()
        result = 31 * result + sequence.hashCode()
        result = 31 * result + mimeType.hashCode()
        return result
    }
}

/** Bounded frame request sent to a [DesktopFrameSource] (no live transport yet). */
data class DesktopScreenFrameRequest(
    val maxEdgePx: Int,
    val quality: Int,
    val fps: Int,
    val format: String = "jpeg",
)

/** Outcome of one frame fetch. Mirrors the future §3.1 status responses without calling them. */
sealed interface DesktopFrameResult {
    data class Frame(val frame: DesktopScreenFrame) : DesktopFrameResult
    data object RequiresDesktopUpdate : DesktopFrameResult
    data object Disconnected : DesktopFrameResult
    data class Error(val detail: String? = null) : DesktopFrameResult
}

/**
 * In-memory frame source injected into the viewer. Replacing this with a
 * repository/transport implementation is a separate, desktop-gated step;
 * until then every test and snapshot runs entirely without a desktop.
 */
interface DesktopFrameSource {
    suspend fun nextFrame(request: DesktopScreenFrameRequest): DesktopFrameResult
    suspend fun stop() = Unit
}

/** Simple scripted source for JVM tests and Compose previews. */
class InMemoryDesktopFrameSource(
    private val frames: List<DesktopScreenFrame>,
    private val terminalResult: DesktopFrameResult = DesktopFrameResult.Disconnected,
) : DesktopFrameSource {
    private var index = 0
    var stopCalls = 0
        private set

    override suspend fun nextFrame(request: DesktopScreenFrameRequest): DesktopFrameResult =
        if (index < frames.size) DesktopFrameResult.Frame(frames[index++]) else terminalResult

    override suspend fun stop() {
        stopCalls++
    }
}

/** Visible progression of the fullscreen desktop screen viewer. */
enum class DesktopScreenViewerPhase {
    /** Capability confirmed; waiting for the user's explicit Start tap. */
    START_PROMPT,
    ACTIVE,
    REQUIRES_DESKTOP_UPDATE,
    REQUIRES_APP_UPDATE,
    CAPABILITY_UNKNOWN,
    ERROR,
    CLOSED,
}

data class DesktopScreenViewerState(
    val phase: DesktopScreenViewerPhase = DesktopScreenViewerPhase.CAPABILITY_UNKNOWN,
    val desktopName: String = "",
    val frame: DesktopScreenFrame? = null,
    val closeReason: DesktopScreenLeaseCloseReason? = null,
    val detail: String? = null,
    val zoom: Float = 1f,
    val rotationDegrees: Float = 0f,
    val frameDropped: Boolean = false,
)

fun initialDesktopScreenViewerPhase(capability: DesktopScreenCapability): DesktopScreenViewerPhase =
    when (capability) {
        DesktopScreenCapability.SUPPORTED -> DesktopScreenViewerPhase.START_PROMPT
        DesktopScreenCapability.REQUIRES_DESKTOP_UPDATE -> DesktopScreenViewerPhase.REQUIRES_DESKTOP_UPDATE
        DesktopScreenCapability.REQUIRES_APP_UPDATE -> DesktopScreenViewerPhase.REQUIRES_APP_UPDATE
        DesktopScreenCapability.UNKNOWN -> DesktopScreenViewerPhase.CAPABILITY_UNKNOWN
    }

const val DESKTOP_SCREEN_MIN_ZOOM = 1f
const val DESKTOP_SCREEN_MAX_ZOOM = 4f

fun clampDesktopScreenZoom(zoom: Float): Float = zoom.coerceIn(DESKTOP_SCREEN_MIN_ZOOM, DESKTOP_SCREEN_MAX_ZOOM)

fun normalizeDesktopScreenRotation(degrees: Float): Float = ((degrees % 360f) + 360f) % 360f

fun rotateDesktopScreenQuarterTurn(degrees: Float): Float =
    normalizeDesktopScreenRotation(degrees + 90f)

fun applyDesktopScreenTransform(
    zoom: Float,
    rotationDegrees: Float,
    zoomChange: Float,
    rotationChange: Float,
): Pair<Float, Float> =
    clampDesktopScreenZoom(zoom * zoomChange) to normalizeDesktopScreenRotation(rotationDegrees + rotationChange)

/**
 * Fullscreen desktop -> phone screen viewer (§3.3 / §3.4 item 2).
 *
 * The lease is foreground-only, explicitly started by the user, capped at
 * 30 s idle / 5 min hard expiry, and allows only one frame in flight. The
 * capability gate must be [DesktopScreenCapability.SUPPORTED] before any
 * [DesktopFrameSource.nextFrame] call is made — older 1.2.0 desktops never
 * see a `/screen/frame` request.
 *
 * Feature-flagged off at the launcher call site until `lclreason` signs off
 * on the media plane; nothing in monitor/chat UI calls this yet.
 */
@Composable
fun DesktopScreenViewer(
    desktopName: String,
    capability: DesktopScreenCapability,
    frameSource: DesktopFrameSource,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    budget: DesktopScreenBudget = DesktopScreenBudget(),
    isForeground: () -> Boolean = { true },
    clock: () -> Long = { System.currentTimeMillis() },
) {
    val lease = remember(budget, clock, isForeground) {
        DesktopScreenLease(budget = budget, clock = clock, isForeground = isForeground)
    }
    var generation by remember { mutableIntStateOf(0) }
    var phase by remember(capability) { mutableStateOf(initialDesktopScreenViewerPhase(capability)) }
    var frame by remember { mutableStateOf<DesktopScreenFrame?>(null) }
    var frameDropped by remember { mutableStateOf(false) }
    var errorDetail by remember { mutableStateOf<String?>(null) }
    var closeReason by remember { mutableStateOf<DesktopScreenLeaseCloseReason?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var rotation by remember { mutableFloatStateOf(0f) }
    var closeNotified by remember { mutableStateOf(false) }

    fun closeWith(reason: DesktopScreenLeaseCloseReason?) {
        if (closeNotified) return
        closeNotified = true
        lease.stop(clock())
        closeReason = reason
        phase = DesktopScreenViewerPhase.CLOSED
        onClose()
    }

    // A probe arriving after mount can revoke capability; never keep an active lease.
    LaunchedEffect(capability) {
        if (capability != DesktopScreenCapability.SUPPORTED) {
            if (lease.snapshot(clock()).isActive) {
                lease.onCapabilityUnavailable(clock())
                closeWith(DesktopScreenLeaseCloseReason.CAPABILITY_UNAVAILABLE)
            } else {
                phase = initialDesktopScreenViewerPhase(capability)
            }
        } else if (phase != DesktopScreenViewerPhase.ACTIVE && phase != DesktopScreenViewerPhase.CLOSED) {
            phase = DesktopScreenViewerPhase.START_PROMPT
        }
    }

    // Idle/hard expiry and foreground watchdog.
    LaunchedEffect(generation) {
        if (phase != DesktopScreenViewerPhase.ACTIVE) return@LaunchedEffect
        while (true) {
            val reason = lease.check(clock())
            if (reason != null) {
                closeWith(reason)
                return@LaunchedEffect
            }
            delay(1_000L)
        }
    }

    // Frame pump: capability-gated, foreground-gated, rate-limited, single frame in flight.
    LaunchedEffect(generation, frameSource, capability) {
        if (phase != DesktopScreenViewerPhase.ACTIVE) return@LaunchedEffect
        try {
            while (true) {
                val now = clock()
                val expiry = lease.check(now)
                if (expiry != null || closeNotified ||
                    !canRequestDesktopScreenFrame(capability, isForeground(), lease.beginFrame(now))
                ) {
                    if (expiry != null) closeWith(expiry)
                    else if (closeNotified) return@LaunchedEffect
                    else {
                        delay(250L)
                        continue
                    }
                    return@LaunchedEffect
                }
                when (val result = frameSource.nextFrame(
                    DesktopScreenFrameRequest(
                        maxEdgePx = budget.maxEdgePx,
                        quality = budget.quality,
                        fps = budget.fps,
                    ),
                )) {
                    is DesktopFrameResult.Frame -> {
                        val decision = checkDesktopScreenFrame(result.frame.toMeta(), budget, now = clock())
                        lease.endFrame(decision)
                        if (decision == DesktopScreenFrameDecision.ACCEPT) {
                            frame = result.frame
                            frameDropped = false
                            errorDetail = null
                        } else {
                            frameDropped = true
                        }
                    }
                    DesktopFrameResult.RequiresDesktopUpdate -> {
                        lease.onCapabilityUnavailable(clock())
                        phase = DesktopScreenViewerPhase.REQUIRES_DESKTOP_UPDATE
                        return@LaunchedEffect
                    }
                    DesktopFrameResult.Disconnected -> {
                        lease.onDisconnect(clock())
                        closeWith(DesktopScreenLeaseCloseReason.DISCONNECT)
                        return@LaunchedEffect
                    }
                    is DesktopFrameResult.Error -> {
                        lease.endFrame(DesktopScreenFrameDecision.ERROR)
                        phase = DesktopScreenViewerPhase.ERROR
                        errorDetail = result.detail
                        return@LaunchedEffect
                    }
                }
                delay(lease.millisUntilNextFrame(clock()).coerceIn(50L, 1_000L))
            }
        } finally {
            frameSource.stop()
        }
    }

    DesktopScreenViewerContent(
        state = DesktopScreenViewerState(
            phase = phase,
            desktopName = desktopName,
            frame = frame,
            closeReason = closeReason,
            detail = errorDetail,
            zoom = zoom,
            rotationDegrees = rotation,
            frameDropped = frameDropped,
        ),
        onStart = {
            if (capability == DesktopScreenCapability.SUPPORTED && lease.start(clock())) {
                closeNotified = false
                frame = null
                frameDropped = false
                errorDetail = null
                closeReason = null
                zoom = 1f
                rotation = 0f
                phase = DesktopScreenViewerPhase.ACTIVE
                generation++
            }
        },
        onStop = { closeWith(DesktopScreenLeaseCloseReason.USER_STOP) },
        onClose = { closeWith(closeReason) },
        onTransform = { zoomChange, rotationChange ->
            if (lease.onInteraction(clock()) == null) {
                val next = applyDesktopScreenTransform(zoom, rotation, zoomChange, rotationChange)
                zoom = next.first
                rotation = next.second
            }
        },
        onRotate = {
            if (lease.onInteraction(clock()) == null) rotation = rotateDesktopScreenQuarterTurn(rotation)
        },
        onResetZoom = {
            if (lease.onInteraction(clock()) == null) {
                zoom = 1f
                rotation = 0f
            }
        },
        onRetry = {
            phase = initialDesktopScreenViewerPhase(capability)
            errorDetail = null
        },
        modifier = modifier,
    )
}

/**
 * Stateless rendering of [DesktopScreenViewer], separated so Paparazzi can
 * snapshot every state with a fake JPEG frame without starting a coroutine.
 */
@Composable
fun DesktopScreenViewerContent(
    state: DesktopScreenViewerState,
    onStart: () -> Unit = {},
    onStop: () -> Unit = {},
    onRotate: () -> Unit = {},
    onResetZoom: () -> Unit = {},
    onRetry: () -> Unit = {},
    onClose: () -> Unit = {},
    onInteraction: () -> Unit = {},
    onTransform: (zoomChange: Float, rotationChange: Float) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        when (state.phase) {
            DesktopScreenViewerPhase.ACTIVE -> {
                val bitmap = rememberDecodedFrame(state.frame)
                if (bitmap == null) {
                    // Never show a provenance "screen shared" banner without a decoded frame.
                    StateCard(
                        state = state.copy(phase = DesktopScreenViewerPhase.ERROR, detail = null),
                        onStart = onStart,
                        onRetry = onRetry,
                        onClose = onClose,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                    )
                } else {
                    ImageFrame(
                        bitmap = bitmap,
                        desktopName = state.desktopName,
                        zoom = state.zoom,
                        rotationDegrees = state.rotationDegrees,
                        onInteraction = onInteraction,
                        onTransform = onTransform,
                        modifier = Modifier.fillMaxSize(),
                    )

                    // Stationary provenance banner naming the desktop, plus a 48dp Stop target.
                    Surface(
                        color = Color.Black.copy(alpha = 0.82f),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.desktop_screen_provenance, state.desktopName),
                                color = Color.White,
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = " · ",
                                color = Color.White.copy(alpha = 0.7f),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            val stopDescription = stringResource(R.string.desktop_screen_stop_description)
                            TextButton(
                                onClick = onStop,
                                modifier = Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .semantics { contentDescription = stopDescription },
                            ) {
                                Text(
                                    text = stringResource(R.string.desktop_screen_stop),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.72f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        if (state.frameDropped) {
                            Text(
                                text = stringResource(R.string.desktop_screen_frame_dropped),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.desktop_screen_zoom_label,
                                    state.zoom,
                                    state.rotationDegrees.toInt(),
                                ),
                                color = Color.White,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            val rotateDescription = stringResource(R.string.desktop_screen_rotate_description)
                            TextButton(
                                onClick = onRotate,
                                modifier = Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .semantics { contentDescription = rotateDescription },
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.RotateRight,
                                    contentDescription = null,
                                    modifier = Modifier.sizeIn(minWidth = 24.dp, minHeight = 24.dp),
                                )
                                Spacer(modifier = Modifier.padding(4.dp))
                                Text(stringResource(R.string.desktop_screen_rotate))
                            }
                            val resetDescription = stringResource(R.string.desktop_screen_reset_zoom_description)
                            TextButton(
                                onClick = onResetZoom,
                                modifier = Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .semantics { contentDescription = resetDescription },
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = null)
                                Spacer(modifier = Modifier.padding(4.dp))
                                Text(stringResource(R.string.desktop_screen_reset_zoom))
                            }
                        }
                    }
                }
            }

            else -> {
                // Non-active states share a calm centred card so the banner/provenance
                // never implies a screen is being shared when it isn't.
                StateCard(
                    state = state,
                    onStart = onStart,
                    onRetry = onRetry,
                    onClose = onClose,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                )
            }
        }
    }
}

@Composable
private fun StateCard(
    state: DesktopScreenViewerState,
    onStart: () -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(24.dp),
        ) {
            Text(
                text = stringResource(R.string.desktop_screen_viewer_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(12.dp))
            when (state.phase) {
                DesktopScreenViewerPhase.START_PROMPT -> {
                    Text(
                        text = stringResource(R.string.desktop_screen_start_detail),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                DesktopScreenViewerPhase.REQUIRES_DESKTOP_UPDATE -> {
                    Text(
                        text = stringResource(R.string.desktop_screen_requires_update),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(
                            R.string.desktop_screen_requires_update_detail,
                            state.desktopName,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                DesktopScreenViewerPhase.REQUIRES_APP_UPDATE -> {
                    Text(
                        text = stringResource(R.string.desktop_screen_requires_app_update),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(
                            R.string.desktop_screen_requires_app_update_detail,
                            state.desktopName,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                DesktopScreenViewerPhase.CAPABILITY_UNKNOWN -> {
                    CircularProgressIndicator(modifier = Modifier.padding(8.dp))
                    Text(
                        text = stringResource(R.string.desktop_screen_capability_unknown, state.desktopName),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                DesktopScreenViewerPhase.ERROR -> {
                    Text(
                        text = stringResource(R.string.desktop_screen_error),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                    state.detail?.let {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                DesktopScreenViewerPhase.CLOSED -> {
                    Text(
                        text = closeMessage(state.desktopName, state.closeReason),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                DesktopScreenViewerPhase.ACTIVE -> Unit
            }
            Spacer(modifier = Modifier.height(16.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val closeDescription = stringResource(R.string.desktop_screen_close_description)
                OutlinedButton(
                    onClick = onClose,
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { contentDescription = closeDescription },
                ) {
                    Icon(Icons.Filled.Close, contentDescription = null)
                    Spacer(modifier = Modifier.padding(4.dp))
                    Text(stringResource(R.string.desktop_screen_stop))
                }
                if (state.phase == DesktopScreenViewerPhase.START_PROMPT ||
                    state.phase == DesktopScreenViewerPhase.ERROR
                ) {
                    Button(
                        onClick = if (state.phase == DesktopScreenViewerPhase.START_PROMPT) onStart else onRetry,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (state.phase == DesktopScreenViewerPhase.START_PROMPT) {
                                    R.string.desktop_screen_start
                                } else {
                                    R.string.desktop_screen_retry
                                },
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun closeMessage(desktopName: String, reason: DesktopScreenLeaseCloseReason?): String =
    when (reason) {
        DesktopScreenLeaseCloseReason.IDLE_TIMEOUT -> stringResource(R.string.desktop_screen_idle_closed)
        DesktopScreenLeaseCloseReason.HARD_EXPIRY -> stringResource(R.string.desktop_screen_expiry_closed)
        DesktopScreenLeaseCloseReason.BACKGROUND -> stringResource(R.string.desktop_screen_background_closed)
        DesktopScreenLeaseCloseReason.DISCONNECT -> stringResource(R.string.desktop_screen_disconnected, desktopName)
        DesktopScreenLeaseCloseReason.CAPABILITY_UNAVAILABLE ->
            stringResource(R.string.desktop_screen_capability_lost, desktopName)
        DesktopScreenLeaseCloseReason.USER_STOP, null ->
            stringResource(R.string.desktop_screen_stopped, desktopName)
    }

@Composable
private fun rememberDecodedFrame(frame: DesktopScreenFrame?): ImageBitmap? =
    remember(frame) {
        val bytes = frame?.jpegBytes?.takeIf { it.isNotEmpty() } ?: return@remember null
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        } catch (_: Exception) {
            null
        }
    }

@Composable
private fun ImageFrame(
    bitmap: ImageBitmap,
    desktopName: String,
    zoom: Float,
    rotationDegrees: Float,
    onInteraction: () -> Unit,
    onTransform: (zoomChange: Float, rotationChange: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Image(
        bitmap = bitmap,
        contentDescription = stringResource(R.string.desktop_screen_frame_description, desktopName),
        modifier = modifier
            .graphicsLayer(
                scaleX = zoom,
                scaleY = zoom,
                rotationZ = rotationDegrees,
            )
            .pointerInput(onTransform) {
                detectTransformGestures { _, _, zoomChange, rotationChange ->
                    onInteraction()
                    onTransform(zoomChange, rotationChange)
                }
            },
    )
}
