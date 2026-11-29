package com.voidlauncher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.movtery.zalithlauncher.R
import com.voidlauncher.model.DownloadState
import com.voidlauncher.util.Net
import com.voidlauncher.util.VoidPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Downloads keep running after VOID is closed. The UI observes the same app-scoped
 * repositories, so returning to the app always shows the true live progress.
 */
class DownloadService : Service() {

    companion object {
        private const val CHANNEL = "void_downloads"
        private const val NOTIFICATION_ID = 41
        const val ACTION_VERSION = "void.action.install_version"
        const val ACTION_JAVA = "void.action.download_java"
        const val ACTION_CANCEL = "void.action.cancel_download"
        const val EXTRA_ID = "void.extra.id"
        const val EXTRA_MAJOR = "void.extra.major"
        const val EXTRA_COMPONENT = "void.extra.component"

        private fun start(context: Context, intent: Intent) {
            val canNotify = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
            if (canNotify) context.startForegroundService(intent) else context.startService(intent)
        }

        fun startVersion(context: Context, id: String) {
            start(context, Intent(context, DownloadService::class.java).apply {
                action = ACTION_VERSION
                putExtra(EXTRA_ID, id)
            })
        }

        fun startJava(context: Context, component: String, major: Int) {
            start(context, Intent(context, DownloadService::class.java).apply {
                action = ACTION_JAVA
                putExtra(EXTRA_COMPONENT, component)
                putExtra(EXTRA_MAJOR, major)
            })
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var workJob: Job? = null
    private var observerJob: Job? = null
    private lateinit var notifications: NotificationManager

    override fun onCreate() {
        super.onCreate()
        // A failed download must never take down the whole app.
        runCatching {
            workJob = workJob // no-op, keeps structure simple
        }
        notifications = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW),
            )
        }
        var started = false
        val canNotify = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        if (canNotify) {
            started = runCatching {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification("Starting download", 0f, 0L, 0L),
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    } else {
                        0
                    },
                )
            }.isSuccess
            if (!started) {
                // Some OEM ROMs reject the typed FGS call or the vector small icon. Retry with
                // the plain call and a system icon before giving up.
                started = runCatching {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        notification("Starting download", 0f, 0L, 0L, systemIcon = true),
                        0,
                    )
                }.isSuccess
            }
        }
        if (canNotify && !started) {
            // Never let a notification failure crash VOID; stop cleanly instead.
            stopSelf()
        }
        // When notification permission is denied the download still runs in-process without a
        // notification. No startForeground call means no RemoteServiceException on Android 16.
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        workJob?.cancel()
        observerJob?.cancel()

        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_CANCEL -> {
                workJob?.cancel()
                observerJob?.cancel()
                runCatching { (application as VoidApplication).versions.cancelInstall() }
                finish("Download cancelled")
                return START_NOT_STICKY
            }
            ACTION_VERSION -> {
                val id = intent.getStringExtra(EXTRA_ID)
                if (id.isNullOrBlank()) {
                    finish("No version specified")
                    return START_NOT_STICKY
                }
                // Reset any stale completed state before observing.
                val repo = (application as VoidApplication).versions
                workJob = scope.launch { repo.install(id).join() }
                observerJob = scope.launch { observe(repo.download) }
                return START_REDELIVER_INTENT
            }
            ACTION_JAVA -> {
                val major = intent.getIntExtra(EXTRA_MAJOR, 17)
                val component = intent.getStringExtra(EXTRA_COMPONENT) ?: "jre-legacy"
                val repo = (application as VoidApplication).javaRepo
                workJob = scope.launch {
                    val result = repo.downloadRuntime(component, major)
                    finish(
                        if (result.isSuccess) "Runtime ready" else "Runtime failed: ${result.exceptionOrNull()?.message}"
                    )
                }
                observerJob = scope.launch { observe(repo.download) }
            }
            else -> finish("Unknown download task")
        }
        return START_NOT_STICKY
    }

    private suspend fun observe(flow: StateFlow<DownloadState>) {
        var sawActive = false
        flow.collect { state ->
            when {
                state.active -> {
                    sawActive = true
                    update(
                        state.stage.ifBlank { "Downloading" }, state.percent, state.bytesDone, state.bytesTotal,
                    )
                }
                sawActive && state.success -> {
                    update("Download complete", 1f, state.bytesDone, state.bytesTotal)
                    finish("Download complete")
                }
                sawActive && state.error != null -> {
                    update("Download failed: ${state.error}", 0f, state.bytesDone, state.bytesTotal)
                    finish("Download failed: ${state.error}")
                }
            }
        }
    }

    private fun update(text: String, progress: Float, done: Long, total: Long) {
        notifications.notify(NOTIFICATION_ID, notification(text, progress, done, total))
    }

    private fun notification(
        text: String,
        progress: Float,
        done: Long,
        total: Long,
        systemIcon: Boolean = false,
    ): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val percent = (progress * 100).toInt().coerceIn(0, 100)
        val detail = if (total > 0) {
            "$percent%  ${Net.formatBytes(done)} / ${Net.formatBytes(total)}"
        } else "$percent%"
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(if (systemIcon) android.R.drawable.stat_sys_download else R.drawable.ic_stat_download)
            .setContentTitle("VOID · $text")
            .setContentText(detail)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_delete, "Cancel", cancel)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent, total <= 0)
            .build()
    }

    private fun finish(message: String) {
        update(message, 1f, 0L, 0L)
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        workJob?.cancel()
        observerJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }
}
