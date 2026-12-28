package com.xdutsuay.chidori.screenshots

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import com.xdutsuay.chidori.coordinator.media.DesktopScreenLeaseCloseReason
import com.xdutsuay.chidori.coordinator.ui.DesktopScreenFrame
import com.xdutsuay.chidori.coordinator.ui.DesktopScreenViewerContent
import com.xdutsuay.chidori.coordinator.ui.DesktopScreenViewerPhase
import com.xdutsuay.chidori.coordinator.ui.DesktopScreenViewerState
import com.xdutsuay.chidori.theme.PlaygroundTheme
import java.io.ByteArrayOutputStream
import org.junit.Rule
import org.junit.Test

/**
 * Layout evidence for the feature-flagged desktop -> phone screen viewer
 * (COMPANION-FEATURE-GAPS.md §3.4 item 2). Uses an in-memory fake JPEG frame,
 * never a desktop or live endpoint. Excluded from `-PskipScreenshots`; record
 * with `recordPaparazziDebug --tests '*DesktopScreenViewerSnapshots*'`.
 */
class DesktopScreenViewerSnapshots {

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5,
        renderingMode = SessionParams.RenderingMode.NORMAL,
        showSystemUi = false,
    )

    /** Synthetic IDE-like desktop screenshot encoded as JPEG bytes. */
    private fun fakeFrame(): DesktopScreenFrame {
        val width = 960
        val height = 600
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(Color.rgb(24, 28, 36))

        // Top bar + left project sidebar.
        paint.color = Color.rgb(36, 42, 54)
        canvas.drawRect(0f, 0f, width.toFloat(), 42f, paint)
        paint.color = Color.rgb(30, 35, 45)
        canvas.drawRect(0f, 42f, 210f, height.toFloat(), paint)
        paint.color = Color.rgb(55, 64, 80)
        canvas.drawRect(209f, 42f, 211f, height.toFloat(), paint)

        // Editor lines.
        val lineColors = listOf(
            Color.rgb(120, 170, 255), Color.rgb(160, 190, 130),
            Color.rgb(230, 180, 110), Color.rgb(190, 150, 220),
        )
        for (row in 0 until 18) {
            val y = 76f + row * 27f
            paint.color = lineColors[row % lineColors.size]
            val indent = if (row % 3 == 0) 0f else if (row % 3 == 1) 24f else 48f
            val lineWidth = 120f + ((row * 73) % 420).toFloat()
            canvas.drawRect(240f + indent, y, 240f + indent + lineWidth, y + 10f, paint)
        }

        // A visible approval dialog (why the user wants to look at the screen).
        paint.color = Color.rgb(0, 0, 0)
        paint.alpha = 110
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.alpha = 255
        paint.color = Color.rgb(46, 52, 66)
        canvas.drawRoundRect(260f, 170f, 700f, 430f, 16f, 16f, paint)
        paint.color = Color.rgb(125, 175, 255)
        canvas.drawRoundRect(260f, 170f, 700f, 218f, 16f, 16f, paint)
        paint.color = Color.WHITE
        paint.textSize = 20f
        canvas.drawText("Approve file edits?", 285f, 201f, paint)
        paint.color = Color.rgb(205, 212, 224)
        paint.textSize = 15f
        canvas.drawText("Chidori Agent wants to update DesktopScreenViewer.kt", 285f, 256f, paint)
        canvas.drawText("2 files changed on branch feat/companion-multi-desktop", 285f, 282f, paint)
        paint.color = Color.rgb(125, 175, 255)
        canvas.drawRoundRect(285f, 345f, 455f, 393f, 8f, 8f, paint)
        paint.color = Color.rgb(66, 74, 90)
        canvas.drawRoundRect(475f, 345f, 645f, 393f, 8f, 8f, paint)

        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 75, out)
        return DesktopScreenFrame(
            jpegBytes = out.toByteArray(),
            width = width,
            height = height,
            capturedAtEpochMillis = 0L,
            sequence = 1L,
        )
    }

    private fun snapshot(state: DesktopScreenViewerState) {
        paparazzi.snapshot {
            PlaygroundTheme(isDarkTheme = true, isDynamicColor = false) {
                DesktopScreenViewerContent(state = state)
            }
        }
    }

    @Test
    fun viewer_activeFrame() {
        snapshot(
            DesktopScreenViewerState(
                phase = DesktopScreenViewerPhase.ACTIVE,
                desktopName = "Studio PC",
                frame = fakeFrame(),
            ),
        )
    }

    @Test
    fun viewer_activeZoomedAndRotated() {
        snapshot(
            DesktopScreenViewerState(
                phase = DesktopScreenViewerPhase.ACTIVE,
                desktopName = "Studio PC",
                frame = fakeFrame(),
                zoom = 1.5f,
                rotationDegrees = 90f,
                frameDropped = true,
            ),
        )
    }

    @Test
    fun viewer_requiresDesktopUpdate() {
        snapshot(
            DesktopScreenViewerState(
                phase = DesktopScreenViewerPhase.REQUIRES_DESKTOP_UPDATE,
                desktopName = "Workshop mini",
            ),
        )
    }

    @Test
    fun viewer_startPrompt() {
        snapshot(
            DesktopScreenViewerState(
                phase = DesktopScreenViewerPhase.START_PROMPT,
                desktopName = "Studio PC",
            ),
        )
    }

    @Test
    fun viewer_error() {
        snapshot(
            DesktopScreenViewerState(
                phase = DesktopScreenViewerPhase.ERROR,
                desktopName = "Studio PC",
                detail = "Desktop did not answer in time (HTTP 404)",
            ),
        )
    }

    @Test
    fun viewer_idleClosed() {
        snapshot(
            DesktopScreenViewerState(
                phase = DesktopScreenViewerPhase.CLOSED,
                desktopName = "Studio PC",
                closeReason = DesktopScreenLeaseCloseReason.IDLE_TIMEOUT,
            ),
        )
    }
}
