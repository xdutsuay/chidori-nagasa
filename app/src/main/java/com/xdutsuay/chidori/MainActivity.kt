package com.xdutsuay.chidori

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.navigation.fragment.NavHostFragment
import com.xdutsuay.chidori.coordinator.notifications.ACTION_OPEN_NEEDS_YOU
import com.xdutsuay.chidori.coordinator.notifications.EXTRA_NEEDS_YOU_INSTANCE_ID
import com.xdutsuay.chidori.coordinator.notifications.EXTRA_NEEDS_YOU_RUN_ID
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouPendingHold
import com.xdutsuay.chidori.coordinator.notifications.parseNeedsYouDeepLink
import com.xdutsuay.chidori.coordinator.pairing.PairingLinkPendingHold
import com.xdutsuay.chidori.storage.StorageDocuments

class MainActivity : AppCompatActivity() {

    private var folderPickerCallback: ((Uri?) -> Unit)? = null

    val folderPickerLauncher: ActivityResultLauncher<Uri?> = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        uri?.let {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        folderPickerCallback?.invoke(uri)
        folderPickerCallback = null
    }

    fun launchFolderPicker(callback: (Uri?) -> Unit) {
        folderPickerCallback = callback
        try {
            folderPickerLauncher.launch(null)
        } catch (_: ActivityNotFoundException) {
            // Some devices ship without (or with disabled) DocumentsUI —
            // OPEN_DOCUMENT_TREE has no handler and ActivityResultLauncher
            // throws synchronously. No file-manager app can stand in for it,
            // so fall back to the app-private models directory instead of
            // leaving the user wedged on the mandatory folder-setup dialog.
            folderPickerCallback = null
            val fallbackUri = StorageDocuments.appStorageFallbackUri(this)
            if (fallbackUri != null) {
                Toast.makeText(
                    this,
                    R.string.storage_fallback_used,
                    Toast.LENGTH_LONG,
                ).show()
                callback(fallbackUri)
            } else {
                Toast.makeText(
                    this,
                    R.string.folder_picker_unavailable,
                    Toast.LENGTH_LONG,
                ).show()
                callback(null)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContentView(R.layout.content_main)
        handlePairingLinkIntent(intent)
        handleNeedsYouIntent(intent)
        handleNeedsYouInboxIntent(intent)
        handleComputerDeepLink(intent)
        handleLibraryDeepLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePairingLinkIntent(intent)
        handleNeedsYouIntent(intent)
        handleNeedsYouInboxIntent(intent)
        handleComputerDeepLink(intent)
        handleLibraryDeepLink(intent)
    }

    /**
     * S6a: `chidori://pair?...` via ACTION_VIEW (cold start on singleTop or
     * warm `onNewIntent`). Capture the raw link once, clear intent.data so
     * rotation/MAIN recreation cannot replay it, hold it for the Chidori
     * ViewModel, and navigate to the companion hub. Parsing happens in
     * [com.xdutsuay.chidori.coordinator.pairing.PairingLink.parse] — the
     * Activity never interprets or logs the payload.
     */
    private fun handlePairingLinkIntent(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        if (uri.scheme != "chidori" || uri.host != "pair") return
        val raw = uri.toString()
        intent.data = null
        intent.action = Intent.ACTION_MAIN
        PairingLinkPendingHold.offer(raw)

        val navHost = supportFragmentManager
            .findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
            ?: return
        val nav = navHost.navController
        if (nav.currentDestination?.id != R.id.nav_chidori) {
            window.decorView.post {
                if (nav.currentDestination?.id != R.id.nav_chidori) {
                    runCatching { nav.navigate(R.id.nav_chidori) }
                }
            }
        }
    }

    /**
     * Dogfood / adb: `chidori-nagasa://computer` opens [ComputerFragment] without
     * UI taps or KEYCODE_BACK (which previously risked leaving the app for Imou).
     */
    private fun handleComputerDeepLink(intent: Intent?) {
        if (intent == null) return
        val uri = intent.data ?: return
        if (uri.scheme != "chidori-nagasa" || uri.host != "computer") return
        intent.data = null
        val navHost = supportFragmentManager
            .findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
            ?: return
        val nav = navHost.navController
        window.decorView.post {
            if (nav.currentDestination?.id != R.id.nav_computer) {
                runCatching { nav.navigate(R.id.nav_computer) }
            }
        }
    }

    /**
     * Dogfood / adb: `chidori-nagasa://library` opens [LibraryFragment], the
     * same in-app deep-link pattern as [handleComputerDeepLink].
     */
    private fun handleLibraryDeepLink(intent: Intent?) {
        if (intent == null) return
        val uri = intent.data ?: return
        if (uri.scheme != "chidori-nagasa" || uri.host != "library") return
        intent.data = null
        val navHost = supportFragmentManager
            .findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
            ?: return
        val nav = navHost.navController
        window.decorView.post {
            if (nav.currentDestination?.id != R.id.nav_library) {
                runCatching { nav.navigate(R.id.nav_library) }
            }
        }
    }

    /**
     * needs_you notification tap (KMA-288 follow-on): stash the deep link
     * and navigate to Chidori Desktop so the ViewModel can open the run
     * once paired instances are loaded. Pairing itself is not modified.
     */
    private fun handleNeedsYouIntent(intent: Intent?) {
        if (intent == null) return
        val link = parseNeedsYouDeepLink(
            action = intent.action,
            instanceId = intent.getStringExtra(EXTRA_NEEDS_YOU_INSTANCE_ID),
            runId = intent.getStringExtra(EXTRA_NEEDS_YOU_RUN_ID),
        ) ?: return
        NeedsYouPendingHold.offer(link)
        // Drop deep-link fields so a later MAIN recreation cannot re-open.
        intent.action = Intent.ACTION_MAIN
        intent.removeExtra(EXTRA_NEEDS_YOU_INSTANCE_ID)
        intent.removeExtra(EXTRA_NEEDS_YOU_RUN_ID)

        val navHost = supportFragmentManager
            .findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
            ?: return
        val nav = navHost.navController
        if (nav.currentDestination?.id != R.id.nav_chidori) {
            // Post so the NavHost finishes the first layout/startDestination
            // before we push Chidori (cold start from notification).
            window.decorView.post {
                if (nav.currentDestination?.id != R.id.nav_chidori) {
                    runCatching { nav.navigate(R.id.nav_chidori) }
                }
            }
        }
    }

    /**
     * Home-screen widget tap: [ACTION_OPEN_NEEDS_YOU] without a run id opens
     * the Needs-you inbox (a notification tap carries instance + run ids and
     * is handled by [handleNeedsYouIntent]). The optional instance-id extra is
     * consumed here so no stale deep link survives a later MAIN recreation.
     */
    private fun handleNeedsYouInboxIntent(intent: Intent?) {
        if (intent == null || intent.action != ACTION_OPEN_NEEDS_YOU) return
        if (!intent.getStringExtra(EXTRA_NEEDS_YOU_RUN_ID).isNullOrBlank()) return
        intent.action = Intent.ACTION_MAIN
        intent.removeExtra(EXTRA_NEEDS_YOU_INSTANCE_ID)

        val navHost = supportFragmentManager
            .findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
            ?: return
        val nav = navHost.navController
        if (nav.currentDestination?.id != R.id.nav_needs_you) {
            window.decorView.post {
                if (nav.currentDestination?.id != R.id.nav_needs_you) {
                    runCatching { nav.navigate(R.id.nav_needs_you) }
                }
            }
        }
    }
}
