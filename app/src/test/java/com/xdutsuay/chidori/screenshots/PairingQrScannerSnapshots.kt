package com.xdutsuay.chidori.screenshots

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import com.xdutsuay.chidori.coordinator.ui.PairingQrScannerChrome
import com.xdutsuay.chidori.coordinator.ui.QrScannerUiState
import com.xdutsuay.chidori.theme.PlaygroundTheme
import org.junit.Rule
import org.junit.Test

/**
 * Layout evidence for the S6b camera QR scanner states. Renders the camera-free
 * [PairingQrScannerChrome] directly with a preview-less branch so Paparazzi needs
 * neither CameraX hardware nor an ActivityResultRegistry. Excluded from
 * `-PskipScreenshots`; record with
 * `recordPaparazziDebug --tests '*PairingQrScannerSnapshots*'`.
 */
class PairingQrScannerSnapshots {

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5,
        renderingMode = SessionParams.RenderingMode.NORMAL,
        showSystemUi = false,
    )

    private fun snapshot(
        state: QrScannerUiState,
        message: String? = null,
        darkTheme: Boolean = true,
    ) {
        paparazzi.snapshot {
            PlaygroundTheme(isDarkTheme = darkTheme, isDynamicColor = false) {
                PairingQrScannerChrome(
                    viewState = state,
                    message = message,
                    onDismiss = {},
                    onPasteLinkInstead = {},
                    onRequestPermission = {},
                    onOpenSettings = {},
                )
            }
        }
    }

    @Test
    fun scanner_scanningFrame() {
        snapshot(QrScannerUiState.SCANNING)
    }

    @Test
    fun scanner_permissionRationaleDialog() {
        snapshot(QrScannerUiState.RATIONALE)
    }

    @Test
    fun scanner_permanentDenialSettingsHint() {
        snapshot(QrScannerUiState.PERMANENT_DENIAL)
    }

    @Test
    fun scanner_invalidOrExpiredLinkError() {
        snapshot(
            state = QrScannerUiState.LINK_ERROR,
            message = "This pairing link expired (5-minute limit). Generate a new one on the desktop.",
        )
    }

    @Test
    fun scanner_noCameraHardware() {
        snapshot(QrScannerUiState.NO_HARDWARE)
    }
}
