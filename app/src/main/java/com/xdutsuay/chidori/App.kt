package com.xdutsuay.chidori

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.os.Bundle
import com.druk.llamacpp.InferenceClient
import com.druk.llamacpp.LlamaCpp
import com.xdutsuay.chidori.cloud.CloudClient
import com.xdutsuay.chidori.cloud.CloudKeyStore
import com.xdutsuay.chidori.cloud.CloudProviderRepository
import com.xdutsuay.chidori.cloud.EncryptedCloudKeyStore
import com.xdutsuay.chidori.computer.desktop.LocalDesktopBridge
import com.xdutsuay.chidori.coordinator.CoordinatorRepository
import com.xdutsuay.chidori.coordinator.notifications.CompanionWidgetUpdater
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouBadgePoller
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouEventConsumer
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouNotification
import com.xdutsuay.chidori.coordinator.notifications.NeedsYouOwnership
import com.xdutsuay.chidori.coordinator.notifications.RunResultNotifications
import com.xdutsuay.chidori.coordinator.ui.CompanionMonitorDriver
import com.xdutsuay.chidori.coordinator.ui.CompanionSessions
import com.xdutsuay.chidori.data.AppDatabase
import com.xdutsuay.chidori.data.ChatRepository
import com.xdutsuay.chidori.data.SystemPromptRepository
import com.xdutsuay.chidori.data.UsageRepository
import com.xdutsuay.chidori.download.DownloadNotificationManager
import com.xdutsuay.chidori.inference.LlamaService
import com.xdutsuay.chidori.inference.ProcessUtils
import com.xdutsuay.chidori.storage.LegacyDownloadCleanup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlin.concurrent.thread

class App : Application() {

    lateinit var inferenceClient: InferenceClient
        private set
    lateinit var llamaCpp: LlamaCpp
        private set
    lateinit var chatRepository: ChatRepository
        private set
    lateinit var systemPromptRepository: SystemPromptRepository
        private set
    lateinit var cloudKeyStore: CloudKeyStore
        private set
    lateinit var cloudProviderRepository: CloudProviderRepository
        private set
    lateinit var usageRepository: UsageRepository
        private set
    lateinit var cloudClient: CloudClient
        private set

    // chidori desktop companion features (net/coordinator, see CHIDORI_PROTOCOL.md §2/§3.4).
    // Construction is cheap (no I/O in the stub implementations) so it's safe to eagerly
    // create here like the other repositories; discovery/pairing/transport are unimplemented
    // stubs as of this first draft — see coordinator/README.md.
    lateinit var coordinatorRepository: CoordinatorRepository
        private set

    /**
     * Process-wide monitor sessions (M6): a configuration change or a second
     * Chidori ViewModel (tablet detail pane) reuses the same open sessions
     * instead of losing their status, runs and needs-you cursor. Surface
     * leases inside decide what is allowed to poll.
     */
    internal lateinit var companionSessions: CompanionSessions
        private set

    /**
     * Process-wide needs-you ownership and shared `/notifications` cursor
     * (plan §4.2 rule 9): exactly one owner polls a desktop at a time.
     */
    internal lateinit var needsYouOwnership: NeedsYouOwnership
        private set

    /**
     * Process-wide monitor + needs-you loop driver (M6 hardening), keyed by
     * [CompanionSessions] surface leases and [isAppInForeground]. ViewModel
     * recreation never restarts polls or loses cursors/backoff.
     */
    internal lateinit var companionDriver: CompanionMonitorDriver
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var needsYouBadgePoller: NeedsYouBadgePoller? = null

    /**
     * True while any activity is in the started..stopped window, i.e. the
     * UI is visible to the user. Used to decide whether to play the
     * response-ready chime (only when the app is backgrounded). Updated by
     * the lifecycle callbacks below; only meaningful in the main process.
     */
    @Volatile
    var isAppInForeground: Boolean = false
        private set
    private var startedActivityCount = 0

    override fun onCreate() {
        super.onCreate()
        // App.onCreate runs in *every* process the app spawns. The :llama
        // process only needs to host LlamaService — skip Room, repos, and
        // the inference-client binding (no service to bind from there).
        if (ProcessUtils.isLlamaProcess()) return

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivityCount++
                if (!isAppInForeground) {
                    isAppInForeground = true
                    companionDriver.onForeground()
                    needsYouBadgePoller?.onForegroundChanged()
                }
            }
            override fun onActivityStopped(activity: Activity) {
                startedActivityCount--
                if (startedActivityCount <= 0) {
                    startedActivityCount = 0
                    if (isAppInForeground) {
                        isAppInForeground = false
                        companionDriver.onBackground()
                        needsYouBadgePoller?.onForegroundChanged()
                    }
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })

        inferenceClient = InferenceClient(
            appContext = applicationContext,
            serviceComponent = ComponentName(this, LlamaService::class.java),
        )
        inferenceClient.bind()
        llamaCpp = LlamaCpp(inferenceClient)

        DownloadNotificationManager.createChannel(this)

        // Reclaim space from model files the old download flow may have
        // orphaned in app-private storage (see LegacyDownloadCleanup). Runs off
        // the main thread; cheap no-op once the dirs are clean.
        val appContext = applicationContext
        thread(isDaemon = true, name = "legacy-download-cleanup") {
            LegacyDownloadCleanup.run(appContext)
        }

        // CP2: publish the COS desktop runtime for the chat tools (DesktopBridges.bridge).
        // get() reads the rootfs install marker, so keep it off the main thread.
        thread(isDaemon = true, name = "cos-desktop-bridge") {
            LocalDesktopBridge.get(appContext)
        }

        val database = AppDatabase.getInstance(this)
        chatRepository = ChatRepository(database.chatDao())
        systemPromptRepository = SystemPromptRepository(database.systemPromptDao())
        cloudKeyStore = EncryptedCloudKeyStore.create(this)
        cloudProviderRepository = CloudProviderRepository(
            database.cloudProviderDao(),
            cloudKeyStore,
        )
        usageRepository = UsageRepository(database.usageEventDao())
        cloudClient = CloudClient()

        coordinatorRepository = CoordinatorRepository(this)
        companionSessions = CompanionSessions()
        needsYouOwnership = NeedsYouOwnership()
        val needsYouEvents = NeedsYouEventConsumer(
            ownership = needsYouOwnership,
            poster = { instanceId, displayName, runId, reason ->
                NeedsYouNotification.post(this, instanceId, displayName, runId, reason)
            },
            runResultsEnabled = { RunResultNotifications.isEnabled(this) },
            resultPoster = { instanceId, displayName, event ->
                NeedsYouNotification.postRunResult(this, instanceId, displayName, event)
            },
        )
        CompanionWidgetUpdater.install(this)
        companionDriver = CompanionMonitorDriver(
            coordinator = coordinatorRepository,
            sessions = companionSessions,
            ownership = needsYouOwnership,
            events = needsYouEvents,
            scope = appScope,
            isAppInForeground = { isAppInForeground },
            widgetContext = this,
        ).also { it.start() }
        needsYouBadgePoller = NeedsYouBadgePoller(
            coordinator = coordinatorRepository,
            ownership = needsYouOwnership,
            events = needsYouEvents,
            scope = appScope,
            isAppInForeground = { isAppInForeground },
            widgetContext = this,
        ).also { it.start() }
    }
}
