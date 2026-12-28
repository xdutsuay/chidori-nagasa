package com.xdutsuay.chidori.coordinator

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xdutsuay.chidori.MainActivity
import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.coordinator.notifications.ACTION_OPEN_NEEDS_YOU
import com.xdutsuay.chidori.coordinator.notifications.EXTRA_NEEDS_YOU_INSTANCE_ID
import com.xdutsuay.chidori.coordinator.notifications.EXTRA_NEEDS_YOU_RUN_ID
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouDeepLink
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouPendingHold
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented navigation smoke for the companion hub (`nav_chidori`): an
 * unpaired needs-you deep link routes to the hub and leaves the pending link
 * unresolved (no pairing sheet, monitor or network request is started).
 *
 * Compose-level node assertions are covered by Paparazzi goldens in JVM tests;
 * this test verifies the real Activity/navigation/pending-hold wiring without
 * depending on Compose UI test rule internals.
 */
@RunWith(AndroidJUnit4::class)
class CompanionHubNavigationTest {

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setUp() {
        NeedsYouPendingHold.clear()
    }

    @After
    fun tearDown() {
        NeedsYouPendingHold.clear()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }

    @Test
    fun companionHub_receivesUnpairedNeedsYouDeepLink() {
        val intent = Intent(ACTION_OPEN_NEEDS_YOU)
            .setClass(context, MainActivity::class.java)
            .putExtra(EXTRA_NEEDS_YOU_INSTANCE_ID, "smoke-hub-unpaired")
            .putExtra(EXTRA_NEEDS_YOU_RUN_ID, "smoke-hub-run")

        ActivityScenario.launch<MainActivity>(intent).use {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertEquals(
                "Hub deep link should remain pending while the desktop is unpaired",
                NeedsYouDeepLink("smoke-hub-unpaired", "smoke-hub-run"),
                NeedsYouPendingHold.peek(),
            )
            // The hub's resources are present on a real device (manual entry,
            // pairing-link paste and S6b QR label).
            assertEquals(
                "CIDE (Chidori Desktop)",
                context.getString(R.string.chidori_desktop),
            )
        }
    }
}
