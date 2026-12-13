package io.github.kursatkaankara.continuewatch.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.kursatkaankara.continuewatch.AppVisibility
import io.github.kursatkaankara.continuewatch.ContinueWatchApp
import io.github.kursatkaankara.continuewatch.core.Coordinator
import io.github.kursatkaankara.continuewatch.core.MqttTransport
import io.github.kursatkaankara.continuewatch.core.OEmbedTitleFetcher
import io.github.kursatkaankara.continuewatch.core.PlayerPort
import io.github.kursatkaankara.continuewatch.defaultDeviceName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Keeps the widget current while the app is closed (Android runs it about every 15 minutes). */
object WidgetSync {
    private const val PERIODIC = "widget-sync"
    private const val ONCE = "widget-sync-now"

    fun hasWidgets(context: Context): Boolean = WidgetRenderer.widgetIds(context).isNotEmpty()

    fun schedule(context: Context, now: Boolean) {
        val wm = WorkManager.getInstance(context)
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        wm.enqueueUniquePeriodicWork(
            PERIODIC,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<WidgetSyncWorker>(15, TimeUnit.MINUTES).setConstraints(constraints).build(),
        )
        if (now) {
            wm.enqueueUniqueWork(ONCE, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<WidgetSyncWorker>().setConstraints(constraints).build())
        }
    }

    fun cancel(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(PERIODIC)
        wm.cancelUniqueWork(ONCE)
    }

    /** Asks the launcher to place the widget (Android 8+ launchers that support it). */
    fun requestPin(context: Context): Boolean {
        val mgr = AppWidgetManager.getInstance(context)
        if (!mgr.isRequestPinAppWidgetSupported) return false
        return mgr.requestPinAppWidget(ComponentName(context, ResumeWidget::class.java), null, null)
    }
}

class WidgetSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as ContinueWatchApp
        withContext(Dispatchers.Main) { BackgroundSync.run(app) }
        WidgetRenderer.update(app)
        return Result.success()
    }
}

/**
 * Connects for a few seconds while the app is closed to pick up the latest shared state
 * and scene frame. Uses the same store as the app, so the next launch starts from it.
 * Main thread only.
 */
object BackgroundSync {
    private const val LISTEN_MS = 10_000L

    private var coordinator: Coordinator? = null
    private var job: Job? = null

    suspend fun run(app: ContinueWatchApp) {
        if (AppVisibility.foreground || job != null) return
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val c = Coordinator(
            scope = scope,
            store = app.store,
            player = NoopPlayer,
            titleFetcher = OEmbedTitleFetcher(app.http),
            transportFactory = { MqttTransport(it, app.http) },
            platform = "android",
            defaultDeviceName = defaultDeviceName(app),
        )
        c.onFrame = { f -> app.ioScope.launch { app.frames.saveRemote(f) } }
        coordinator = c
        val j = scope.launch {
            c.start()
            delay(LISTEN_MS)
        }
        job = j
        try {
            j.join()
        } finally {
            if (coordinator === c) stop()
            scope.cancel()
            Log.d("ContinueWatch", "background sync done")
        }
    }

    /** Disconnects right away (the app came to the foreground and connects itself). */
    fun stop() {
        coordinator?.onBackground()
        coordinator = null
        job?.cancel()
        job = null
    }

    private object NoopPlayer : PlayerPort {
        override fun cue(videoId: String, start: Double, rate: Double) {}
        override fun load(videoId: String, start: Double, rate: Double) {}
        override fun play() {}
        override fun pause() {}
        override fun seek(seconds: Double) {}
        override fun stop() {}
        override fun setRate(rate: Double) {}
        override fun resolvePlaylist(listId: String, requestId: Int) {}
    }
}
