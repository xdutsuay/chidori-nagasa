package com.xdutsuay.chidori.coordinator.ui

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer

/** Matches PairingLink's 2048-character cap; oversized QR payloads never reach the parser. */
const val MAX_QR_PAYLOAD_LENGTH = 2048

/** Close button and every scanner control keeps a 48dp touch target (accessibility). */
const val PAIRING_QR_MIN_TOUCH_TARGET_DP = 48

/** One decode in flight and at most one attempt every [DEFAULT_MIN_INTERVAL_MILLIS]. */
const val DEFAULT_QR_DECODE_INTERVAL_MILLIS = 350L

/** Identical non-pairing QR payloads are not re-reported for this long. */
const val DEFAULT_QR_DUPLICATE_COOLDOWN_MILLIS = 1_500L

/**
 * Pure payload sanitization before `PairingLink.parse` / `ChidoriViewModel.acceptPairingLink`.
 * Strips outer whitespace and zero-width/BOM characters added by QR encoders, then rejects
 * any remaining whitespace or ISO control characters (which the parser rejects anyway).
 * Returns null for empty or oversized payloads; never modifies the link's interior.
 */
fun sanitizeQrPayload(raw: String): String? {
    val cleaned = raw.trim().trim('\uFEFF', '\u200B', '\u200C', '\u200D')
    if (cleaned.isEmpty() || cleaned.length > MAX_QR_PAYLOAD_LENGTH) return null
    if (cleaned.any { it.isISOControl() || it.isWhitespace() }) return null
    return cleaned
}

/**
 * Cheap pre-filter so an unrelated QR (URL, Wi-Fi, plain text) produces the scanner's
 * "not a chidori pairing code" hint instead of the parser's malformed-link error.
 * Anything starting with `chidori://pair` goes to `acceptPairingLink` unchanged so
 * malformed, secret-bearing and expired links use the existing inline error state.
 */
fun isPairingQrPayload(payload: String): Boolean =
    payload.startsWith("chidori://pair")

/** Decision for the tap-time CAMERA permission flow (spec §2.5). */
enum class QrPermissionDecision {
    /** Camera hardware is absent: no permission request, paste/code fallbacks only. */
    NO_HARDWARE,
    /** Permission already granted: bind CameraX. */
    GRANTED,
    /** First tap: launch RequestPermission directly. */
    REQUEST,
    /** Denied once with rationale available: explain before re-requesting. */
    RATIONALE,
    /** Denied with "Don't ask again": no re-request loop, offer Android settings. */
    PERMANENTLY_DENIED,
}

/**
 * Pure state decision; [shouldShowRationale] is `Activity.shouldShowRequestPermissionRationale`.
 * Android returns true after a soft denial and false once the user checked "Don't ask again".
 */
fun cameraPermissionState(
    hasCameraFeature: Boolean,
    permissionGranted: Boolean,
    permissionAskedBefore: Boolean,
    shouldShowRationale: Boolean,
): QrPermissionDecision = when {
    !hasCameraFeature -> QrPermissionDecision.NO_HARDWARE
    permissionGranted -> QrPermissionDecision.GRANTED
    shouldShowRationale -> QrPermissionDecision.RATIONALE
    permissionAskedBefore -> QrPermissionDecision.PERMANENTLY_DENIED
    else -> QrPermissionDecision.REQUEST
}

/**
 * Frame-level throttle: one decode at a time on the analysis executor, plus duplicate
 * payload suppression. Pure JVM logic with an injectable clock for deterministic tests.
 */
class QrScanThrottle(
    private val minIntervalMillis: Long = DEFAULT_QR_DECODE_INTERVAL_MILLIS,
    private val duplicateCooldownMillis: Long = DEFAULT_QR_DUPLICATE_COOLDOWN_MILLIS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private var inFlight = false
    private var lastStartMs: Long? = null
    private var lastPayload: String? = null
    private var lastPayloadMs: Long? = null

    /** True when the caller may decode this frame; always pair with [endDecode]. */
    fun beginDecode(nowMs: Long = clock()): Boolean {
        if (inFlight) return false
        val last = lastStartMs
        if (last != null && nowMs - last < minIntervalMillis) return false
        inFlight = true
        lastStartMs = nowMs
        return true
    }

    fun endDecode() {
        inFlight = false
    }

    /** False for the same payload inside the duplicate cooldown window. */
    fun shouldEmit(payload: String, nowMs: Long = clock()): Boolean {
        if (payload != lastPayload) return true
        val last = lastPayloadMs ?: return true
        return nowMs - last >= duplicateCooldownMillis
    }

    fun markEmitted(payload: String, nowMs: Long = clock()) {
        lastPayload = payload
        lastPayloadMs = nowMs
    }
}

/**
 * Decodes a CameraX `YUV_420_888` frame directly with the existing `zxing-core` dependency.
 * Respects row/pixel strides and CameraX's clockwise [rotationDegrees], converting to
 * upright ARGB pixels for [RGBLuminanceSource] + [HybridBinarizer], restricted to QR codes.
 * Pure JVM function (no CameraX types) so YUV/rotation handling is unit-testable.
 *
 * Callers own the `ImageProxy` and must always close it in `finally`.
 */
fun decodeQrFromYuv420(
    yBuffer: ByteArray,
    uBuffer: ByteArray,
    vBuffer: ByteArray,
    width: Int,
    height: Int,
    yRowStride: Int,
    uvRowStride: Int,
    uvPixelStride: Int,
    rotationDegrees: Int,
): String? {
    if (width <= 0 || height <= 0 || yRowStride < width || uvRowStride <= 0 || uvPixelStride <= 0) {
        return null
    }
    val rotation = ((rotationDegrees % 360) + 360) % 360
    val swapped = rotation == 90 || rotation == 270
    val outWidth = if (swapped) height else width
    val outHeight = if (swapped) width else height
    val rgb = IntArray(outWidth * outHeight)

    for (oy in 0 until outHeight) {
        for (ox in 0 until outWidth) {
            // Inverse of the clockwise rotation from sensor coordinates to display coordinates.
            val (x, y) = when (rotation) {
                90 -> oy to (outWidth - 1 - ox)
                180 -> (width - 1 - ox) to (height - 1 - oy)
                270 -> (width - 1 - oy) to ox
                else -> ox to oy
            }
            val yIndex = y * yRowStride + x
            if (yIndex !in yBuffer.indices) continue
            val uvIndex = (y / 2) * uvRowStride + (x / 2) * uvPixelStride
            val luma = yBuffer[yIndex].toInt() and 0xFF
            val u = (uBuffer.getOrElse(uvIndex) { 128.toByte() }.toInt() and 0xFF) - 128
            val v = (vBuffer.getOrElse(uvIndex) { 128.toByte() }.toInt() and 0xFF) - 128
            val r = clampByte(luma + 1.402 * v)
            val g = clampByte(luma - 0.344136 * u - 0.714136 * v)
            val b = clampByte(luma + 1.772 * u)
            rgb[oy * outWidth + ox] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
    return decodeQrFromRgb(outWidth, outHeight, rgb)
}

private fun clampByte(value: Double): Int = value.toInt().coerceIn(0, 255)

private fun decodeQrFromRgb(width: Int, height: Int, rgb: IntArray): String? =
    try {
        val source = RGBLuminanceSource(width, height, rgb)
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        val hints = mapOf<DecodeHintType, Any>(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true,
        )
        MultiFormatReader().decode(bitmap, hints).text
    } catch (_: ReaderException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
