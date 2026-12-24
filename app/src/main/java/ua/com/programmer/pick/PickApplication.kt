package ua.com.programmer.pick

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import ua.com.programmer.pick.core.scanner.BarcodeService
import ua.com.programmer.pick.core.util.AppLog
import ua.com.programmer.pick.core.util.CrashReporter
import ua.com.programmer.pick.core.util.FileLogger
import ua.com.programmer.pick.data.debug.AppStartReporter
import ua.com.programmer.pick.data.notice.NewDocumentNotifier
import ua.com.programmer.pick.data.notice.QueueNoticeNotifier
import ua.com.programmer.pick.data.notice.QueueNoticeService
import ua.com.programmer.pick.data.remote.transport.SyncTransport
import ua.com.programmer.pick.data.sync.SyncOrchestrator
import ua.com.programmer.pick.data.sync.SyncScheduler
import ua.com.programmer.pick.domain.repository.CourierRepository
import ua.com.programmer.pick.domain.repository.UserRepository
import javax.inject.Inject

@HiltAndroidApp
class PickApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var syncScheduler: SyncScheduler

    @Inject
    lateinit var syncOrchestrator: SyncOrchestrator

    @Inject
    lateinit var barcodeService: BarcodeService

    @Inject
    lateinit var transport: SyncTransport

    @Inject
    lateinit var userRepository: UserRepository

    @Inject
    lateinit var appStartReporter: AppStartReporter

    @Inject
    lateinit var newDocumentNotifier: NewDocumentNotifier

    @Inject
    lateinit var queueNoticeNotifier: QueueNoticeNotifier

    @Inject
    lateinit var courierRepository: CourierRepository

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()

        // Initialize file logger as early as possible so subsequent init is captured
        FileLogger.initialize(this)

        // No-op unless the build was made with app/google-services.json present
        CrashReporter.initialize(this)

        // Report the previous process's exit reason and install the crash
        // handler before any other init code can throw
        appStartReporter.onAppStart()

        // Initialize sync orchestrator
        syncOrchestrator.initialize()
        courierRepository.start()

        // Schedule periodic background sync
        syncScheduler.schedulePeriodicSync()
        syncScheduler.scheduleDebugJournalWork()

        // Initialize barcode service
        barcodeService.initialize()

        // Start hardware scanner so we receive scanner intents (registers receiver)
        barcodeService.startHardwareScanner()

        // Foreground-resume sync hook: when the app returns to the foreground
        // and reference data has aged past FOREGROUND_RESYNC_THRESHOLD_MS,
        // request a delta sync. Covers the gap when WorkManager periodic sync
        // is throttled by Doze/app-standby and ERP-side box catalog updates
        // would otherwise be invisible until the next 15-min cycle.
        // The notice poll is the service's reason to exist: it starts once the
        // server reports the option on (an answer that arrives with the app in
        // front, which is the only place Android lets a foreground service start).
        newDocumentNotifier.active
            .filter { it }
            .onEach {
                if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    QueueNoticeService.start(this)
                }
            }
            .launchIn(appScope)

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                // Probe the transport first: a long Doze sleep freezes the PING
                // timer, so connectionState can read Connected while the socket
                // is dead — making the next lock attempt time out. Force a
                // reconnect if the socket is stale.
                transport.verifyConnectionHealth()
                appScope.launch {
                    try {
                        // Re-establish auth if the session lapsed (process was
                        // killed, or a disconnect cleared it). The REST transport
                        // does not re-authenticate on its own, so without this the
                        // sync below bails on the "not authenticated" gate.
                        if (!transport.isUserAuthenticated()) {
                            userRepository.autoLogin()
                        }
                        syncOrchestrator.requestDeltaSyncIfStale(FOREGROUND_RESYNC_THRESHOLD_MS)
                    } catch (e: Exception) {
                        AppLog.w("PickApplication", "foreground resync failed: ${e.message}")
                    }
                }
                queueNoticeNotifier.clear()
                newDocumentNotifier.start()
            }

            override fun onStop(owner: LifecycleOwner) {
                newDocumentNotifier.onBackgrounded()
            }
        })
    }

    private companion object {
        const val FOREGROUND_RESYNC_THRESHOLD_MS = 60_000L
    }
}
