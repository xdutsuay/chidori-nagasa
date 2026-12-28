package com.xdutsuay.chidori.coordinator.ui

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM coverage for S6b frame throttling, payload sanitization, permission decisions and ZXing YUV decoding. */
class PairingQrScanLogicTest {

    private val sampleLink =
        "chidori://pair?v=1&host=192.168.1.23&port=8027" +
            "&instance_id=4f3a9c12-8b6e-4d05-9a11-2c7e6b8f1d03" +
            "&name=Studio-MacBook&pv=1.3.0&exp=1798064100&code=k9VvQ2mR7xL4bN8wT1pZ0A"

    @Test
    fun `sanitize trims outer whitespace and zero width characters`() {
        assertEquals(sampleLink, sanitizeQrPayload("  \n\uFEFF\u200B$sampleLink\u200C \t"))
        assertEquals(sampleLink, sanitizeQrPayload(sampleLink))
    }

    @Test
    fun `sanitize rejects empty oversized and interior whitespace or control characters`() {
        assertNull(sanitizeQrPayload(""))
        assertNull(sanitizeQrPayload("   \uFEFF  "))
        assertNull(sanitizeQrPayload("a".repeat(MAX_QR_PAYLOAD_LENGTH + 1)))
        assertEquals(MAX_QR_PAYLOAD_LENGTH, sanitizeQrPayload("a".repeat(MAX_QR_PAYLOAD_LENGTH))?.length)
        assertNull(sanitizeQrPayload("chidori://pair?a=1\n&b=2"))
        assertNull(sanitizeQrPayload("chidori://pair?a=1\u0000"))
        assertNull(sanitizeQrPayload("https://example.com/with space"))
    }

    @Test
    fun `pairing payload filter only accepts chidori pair target`() {
        assertTrue(isPairingQrPayload(sampleLink))
        assertTrue(isPairingQrPayload("chidori://pair?broken"))
        assertFalse(isPairingQrPayload("https://example.com"))
        assertFalse(isPairingQrPayload("chidori-nagasa://pair?v=1"))
        assertFalse(isPairingQrPayload("WIFI:S:guest;;"))
    }

    @Test
    fun `camera permission state covers hardware grant rationale permanent denial and first tap`() {
        assertEquals(
            QrPermissionDecision.NO_HARDWARE,
            cameraPermissionState(
                hasCameraFeature = false,
                permissionGranted = true,
                permissionAskedBefore = true,
                shouldShowRationale = true,
            ),
        )
        assertEquals(
            QrPermissionDecision.GRANTED,
            cameraPermissionState(
                hasCameraFeature = true,
                permissionGranted = true,
                permissionAskedBefore = true,
                shouldShowRationale = false,
            ),
        )
        assertEquals(
            QrPermissionDecision.REQUEST,
            cameraPermissionState(
                hasCameraFeature = true,
                permissionGranted = false,
                permissionAskedBefore = false,
                shouldShowRationale = false,
            ),
        )
        assertEquals(
            QrPermissionDecision.RATIONALE,
            cameraPermissionState(
                hasCameraFeature = true,
                permissionGranted = false,
                permissionAskedBefore = true,
                shouldShowRationale = true,
            ),
        )
        assertEquals(
            QrPermissionDecision.PERMANENTLY_DENIED,
            cameraPermissionState(
                hasCameraFeature = true,
                permissionGranted = false,
                permissionAskedBefore = true,
                shouldShowRationale = false,
            ),
        )
    }

    @Test
    fun `throttle allows one decode in flight and enforces minimum interval`() {
        val throttle = QrScanThrottle(
            minIntervalMillis = 350L,
            duplicateCooldownMillis = 1_500L,
            clock = { 1_000L },
        )
        assertTrue(throttle.beginDecode(1_000L))
        assertFalse("second frame before endDecode is dropped", throttle.beginDecode(1_000L))
        throttle.endDecode()
        assertFalse("next frame inside min interval is dropped", throttle.beginDecode(1_200L))
        assertTrue(throttle.beginDecode(1_350L))
        throttle.endDecode()
    }

    @Test
    fun `throttle suppresses duplicate payloads inside cooldown but allows new ones`() {
        val throttle = QrScanThrottle(
            minIntervalMillis = 0L,
            duplicateCooldownMillis = 1_500L,
            clock = { 5_000L },
        )
        assertTrue(throttle.shouldEmit(sampleLink, 5_000L))
        throttle.markEmitted(sampleLink, 5_000L)
        assertFalse(throttle.shouldEmit(sampleLink, 6_499L))
        assertTrue(throttle.shouldEmit(sampleLink, 6_500L))
        assertTrue("a different QR is never suppressed", throttle.shouldEmit("https://elsewhere", 5_001L))
    }

    @Test
    fun `yuv decoder round trips a real QR at every camera rotation`() {
        val size = 240
        val matrix = QRCodeWriter().encode(
            sampleLink,
            BarcodeFormat.QR_CODE,
            size,
            size,
            mapOf(EncodeHintType.MARGIN to 2),
        )
        val yRowStride = size + 8 // Non-tight stride, as CameraX commonly returns.
        val uvRowStride = yRowStride / 2
        val uvPixelStride = 2 // Semi-planar interleaved U/V stride.

        for (rotation in listOf(0, 90, 180, 270)) {
            val y = ByteArray(yRowStride * size) { 255.toByte() }
            for (sy in 0 until size) {
                for (sx in 0 until size) {
                    val (ox, oy) = sensorToDisplay(sx, sy, size, rotation)
                    val luma = if (matrix.get(ox, oy)) 0 else 255
                    y[sy * yRowStride + sx] = luma.toByte()
                }
            }
            val neutralUv = ByteArray(uvRowStride * (size / 2)) { 128.toByte() }
            assertEquals(
                "rotation $rotation",
                sampleLink,
                decodeQrFromYuv420(
                    yBuffer = y,
                    uBuffer = neutralUv,
                    vBuffer = neutralUv,
                    width = size,
                    height = size,
                    yRowStride = yRowStride,
                    uvRowStride = uvRowStride,
                    uvPixelStride = uvPixelStride,
                    rotationDegrees = rotation,
                ),
            )
        }
    }

    @Test
    fun `yuv decoder returns null for blank frames and invalid geometry`() {
        val size = 64
        val blank = ByteArray(size * size) { 255.toByte() }
        val uv = ByteArray((size / 2) * (size / 2)) { 128.toByte() }
        assertNull(
            decodeQrFromYuv420(
                yBuffer = blank,
                uBuffer = uv,
                vBuffer = uv,
                width = size,
                height = size,
                yRowStride = size,
                uvRowStride = size / 2,
                uvPixelStride = 1,
                rotationDegrees = 0,
            ),
        )
        assertNull(
            decodeQrFromYuv420(
                yBuffer = blank,
                uBuffer = uv,
                vBuffer = uv,
                width = 0,
                height = size,
                yRowStride = 0,
                uvRowStride = size / 2,
                uvPixelStride = 1,
                rotationDegrees = 90,
            ),
        )
    }

    /** Forward sensor-to-upright mapping matching the clockwise rotation CameraX reports. */
    private fun sensorToDisplay(x: Int, y: Int, size: Int, rotation: Int): Pair<Int, Int> =
        when (rotation) {
            90 -> (size - 1 - y) to x
            180 -> (size - 1 - x) to (size - 1 - y)
            270 -> y to (size - 1 - x)
            else -> x to y
        }
}
