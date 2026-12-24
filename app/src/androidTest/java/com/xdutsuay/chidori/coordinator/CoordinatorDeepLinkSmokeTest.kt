package com.xdutsuay.chidori.coordinator

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.NavHostFragment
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
import com.xdutsuay.chidori.coordinator.pairing.PairingLinkPendingHold
import com.xdutsuay.chidori.coordinator.ui.ChidoriFragment
import com.xdutsuay.chidori.coordinator.ui.ChidoriViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device smoke for [MainActivity]'s coordinator deep-link handling:
 * - `chidori://pair?...` via ACTION_VIEW (cold onCreate and warm onNewIntent)
 * - `ACTION_OPEN_NEEDS_YOU` with instance + run id (notification tap)
 * - `ACTION_OPEN_NEEDS_YOU` without a run id (widget / inbox tap)
 *
 * Asserts the process-wide pending holds, intent scrubbing (no replay on
 * rotation) and NavController destination. No live desktop is required:
 * the cold `chidori://pair` link uses a loopback host so the parser rejects it
 * locally (no network call), and the needs-you intents use an unpaired instance
 * id so no run-monitor poll is triggered.
 */
@RunWith(AndroidJUnit4::class)
class CoordinatorDeepLinkSmokeTest {

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setUp() {
        PairingLinkPendingHold.clear()
        NeedsYouPendingHold.clear()
    }

    @After
    fun tearDown() {
        PairingLinkPendingHold.clear()
        NeedsYouPendingHold.clear()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }

    private fun mainActivityIntent(action: String? = null, data: Uri? = null): Intent =
        Intent(action, data).setClass(context, MainActivity::class.java)

    /** onNewIntent is protected; invoke reflectively on the scenario's Activity. */
    private fun deliverNewIntent(scenario: ActivityScenario<MainActivity>, intent: Intent) {
        scenario.onActivity { activity ->
            MainActivity::class.java
                .getDeclaredMethod("onNewIntent", Intent::class.java)
                .apply { isAccessible = true }
                .invoke(activity, intent)
        }
    }

    private fun currentNavDestination(scenario: ActivityScenario<MainActivity>): Int? {
        var destinationId: Int? = null
        scenario.onActivity { activity ->
            val navHost = activity.supportFragmentManager
                .findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
            destinationId = navHost?.navController?.currentDestination?.id
        }
        return destinationId
    }

    private fun hubViewModel(scenario: ActivityScenario<MainActivity>): ChidoriViewModel? {
        var viewModel: ChidoriViewModel? = null
        scenario.onActivity { activity ->
            val navHost = activity.supportFragmentManager
                .findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
            val fragment = navHost?.childFragmentManager?.fragments
                ?.firstOrNull { it is ChidoriFragment } as? ChidoriFragment
            viewModel = fragment?.let { ViewModelProvider(it).get(ChidoriViewModel::class.java) }
        }
        return viewModel
    }

    @Test
    fun chidoriPairDeepLink_coldAndWarm_capturesRawLinkAndClearsIntentData() {
        // Loopback host => PairingLink.parse rejects locally with INVALID_HOST;
        // MainActivity still holds the raw URI verbatim for the hub ViewModel.
        val coldLink = "chidori://pair?v=1&host=127.0.0.1&port=8027" +
            "&instance_id=smoke-inst&name=Studio&pv=1.2.0" +
            "&exp=${System.currentTimeMillis() / 1_000L + 300}" +
            "&code=SmokeCode1234567890123456"
        val warmLink = "chidori://pair?smoke=warm"

        ActivityScenario.launch<MainActivity>(
            mainActivityIntent(Intent.ACTION_VIEW, Uri.parse(coldLink)),
        ).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()

            scenario.onActivity { activity ->
                assertNull("intent.data must be cleared to prevent replay", activity.intent.data)
                assertEquals(Intent.ACTION_MAIN, activity.intent.action)
            }
            assertEquals(R.id.nav_chidori, currentNavDestination(scenario))
            // The hub ViewModel consumes the held link on resume; either the
            // hold is already taken or it is waiting for that resume.
            val coldHeld = PairingLinkPendingHold.take()
            assertTrue(
                "Cold link must be held or already consumed by the hub",
                coldHeld == null || coldHeld == coldLink,
            )
            assertEquals(
                "Hub ViewModel should surface the locally rejected deep link",
                context.getString(R.string.pairing_link_error_invalid_host),
                hubViewModel(scenario)?.pairingLinkError?.value,
            )

            // Warm path via onNewIntent (singleTop): already on nav_chidori, so
            // no fragment resume consumes the hold before we inspect it.
            val warmIntent = mainActivityIntent(Intent.ACTION_VIEW, Uri.parse(warmLink))
            deliverNewIntent(scenario, warmIntent)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()

            assertNull("Warm intent.data must be cleared", warmIntent.data)
            assertEquals(Intent.ACTION_MAIN, warmIntent.action)
            assertEquals(warmLink, PairingLinkPendingHold.take())
            assertNull("Pending link must be consumed once", PairingLinkPendingHold.take())
        }
    }

    @Test
    fun needsYouNotificationIntent_holdsLinkAndRoutesToCompanionHub() {
        val expected = NeedsYouDeepLink("smoke-inst", "run-77")
        val intent = mainActivityIntent(ACTION_OPEN_NEEDS_YOU)
            .putExtra(EXTRA_NEEDS_YOU_INSTANCE_ID, expected.instanceId)
            .putExtra(EXTRA_NEEDS_YOU_RUN_ID, expected.runId)

        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()

            scenario.onActivity { activity ->
                assertEquals(Intent.ACTION_MAIN, activity.intent.action)
                assertNull(activity.intent.getStringExtra(EXTRA_NEEDS_YOU_INSTANCE_ID))
                assertNull(activity.intent.getStringExtra(EXTRA_NEEDS_YOU_RUN_ID))
            }
            assertEquals(R.id.nav_chidori, currentNavDestination(scenario))
            val coldHeld = NeedsYouPendingHold.peek()
            assertTrue(
                "Cold needs-you link must be held or resolved by the hub",
                coldHeld == null || coldHeld == expected,
            )

            // Warm path via onNewIntent (singleTop notification tap) while the
            // hub is already resumed: hold is deterministic.
            val warm = NeedsYouDeepLink("smoke-inst", "run-88")
            val warmIntent = mainActivityIntent(ACTION_OPEN_NEEDS_YOU)
                .putExtra(EXTRA_NEEDS_YOU_INSTANCE_ID, warm.instanceId)
                .putExtra(EXTRA_NEEDS_YOU_RUN_ID, warm.runId)
            deliverNewIntent(scenario, warmIntent)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()

            assertEquals(Intent.ACTION_MAIN, warmIntent.action)
            assertNull(warmIntent.getStringExtra(EXTRA_NEEDS_YOU_INSTANCE_ID))
            assertNull(warmIntent.getStringExtra(EXTRA_NEEDS_YOU_RUN_ID))
            assertEquals(warm, NeedsYouPendingHold.peek())
            assertEquals(warm, NeedsYouPendingHold.takeIfResolved(setOf(warm.instanceId)))
            assertNull(NeedsYouPendingHold.peek())
        }
    }

    @Test
    fun needsYouInboxIntent_withoutRunId_routesToInboxWithoutHoldingLink() {
        val intent = mainActivityIntent(ACTION_OPEN_NEEDS_YOU)
            .putExtra(EXTRA_NEEDS_YOU_INSTANCE_ID, "smoke-inst")

        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()

            scenario.onActivity { activity ->
                assertEquals(Intent.ACTION_MAIN, activity.intent.action)
                assertNull(activity.intent.getStringExtra(EXTRA_NEEDS_YOU_INSTANCE_ID))
                assertNull(activity.intent.getStringExtra(EXTRA_NEEDS_YOU_RUN_ID))
            }
            assertNull("Inbox tap must not hold a run deep link", NeedsYouPendingHold.peek())
            assertEquals(R.id.nav_needs_you, currentNavDestination(scenario))

            val warmIntent = mainActivityIntent(ACTION_OPEN_NEEDS_YOU)
                .putExtra(EXTRA_NEEDS_YOU_INSTANCE_ID, "smoke-inst")
            deliverNewIntent(scenario, warmIntent)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()

            assertNull(NeedsYouPendingHold.peek())
            assertEquals(R.id.nav_needs_you, currentNavDestination(scenario))
        }
    }
}
