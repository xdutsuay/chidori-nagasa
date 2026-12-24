package com.xdutsuay.chidori.coordinator.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.xdutsuay.chidori.coordinator.media.DesktopScreenCapability

/**
 * Feature flag for the desktop -> phone screen viewer (§3.4 item 2).
 *
 * Deliberately OFF: the viewer component, lease, capability gate and test
 * coverage land phone-side first, with no desktop/wire changes and no live
 * endpoints called. Consumers (future monitor/chat entry points, once
 * `lclreason` signs off on §3) render [DesktopScreenViewerLauncher] rather
 * than [DesktopScreenViewer] directly so this single flag hides the surface
 * until the desktop advertises support.
 */
const val DESKTOP_SCREEN_VIEWER_ENABLED = false

/**
 * Feature-flagged call site for the fullscreen desktop screen viewer.
 * Renders nothing while [DESKTOP_SCREEN_VIEWER_ENABLED] is false; the
 * [frameSource] is never touched in that case.
 */
@Composable
fun DesktopScreenViewerLauncher(
    desktopName: String,
    capability: DesktopScreenCapability,
    frameSource: DesktopFrameSource,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    isForeground: () -> Boolean = { true },
) {
    if (!DESKTOP_SCREEN_VIEWER_ENABLED) return
    DesktopScreenViewer(
        desktopName = desktopName,
        capability = capability,
        frameSource = frameSource,
        onClose = onClose,
        modifier = modifier,
        isForeground = isForeground,
    )
}
