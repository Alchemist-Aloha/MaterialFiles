/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.file

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.NotificationIds
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.compat.stopForegroundCompat
import me.zhanghai.android.files.util.NotificationChannelTemplate
import me.zhanghai.android.files.util.NotificationTemplate
import me.zhanghai.android.files.util.WakeWifiLock

val openFileServiceNotificationTemplate =
    NotificationTemplate(
        NotificationChannelTemplate(
            "open_file",
            R.string.notification_channel_open_file_name,
            NotificationManagerCompat.IMPORTANCE_LOW,
            descriptionRes = R.string.notification_channel_open_file_description,
            showBadge = false
        ),
        colorRes = R.color.color_primary,
        smallIcon = R.drawable.notification_icon,
        contentTitleRes = R.string.open_file_notification_title,
        ongoing = true,
        onlyAlertOnce = true,
        category = NotificationCompat.CATEGORY_SERVICE,
        priority = NotificationCompat.PRIORITY_LOW
    )

// Keeps the process in the foreground while external apps hold files opened through FileProvider
// so Android does not destroy active SFTP/SMB TCP sockets mid-stream.
class OpenFileService : Service() {
    override fun onCreate() {
        super.onCreate()

        instance = this
        startForeground(
            NotificationIds.OPEN_FILE, openFileServiceNotificationTemplate.createBuilder(this).build()
        )
    }

    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (tracker.openCount == 0) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()

        stopForegroundCompat(ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (instance === this) {
            instance = null
        }
    }

    companion object {
        private const val TAG = "OpenFileService"

        private val handler = Handler(Looper.getMainLooper())
        private var instance: OpenFileService? = null

        // Players see a local file, so they won't keep Wi-Fi awake by themselves.
        private val wakeWifiLock by lazy { WakeWifiLock(OpenFileService::class.java.simpleName) }

        private val idleCheckRunnable = Runnable { tracker.onIdleCheck() }

        private val tracker: OpenFileTracker = OpenFileTracker(
            startService = ::startService,
            stopService = { instance?.stopSelf() },
            setLocked = { wakeWifiLock.isAcquired = it },
            scheduleIdleCheck = {
                handler.removeCallbacks(idleCheckRunnable)
                handler.postDelayed(idleCheckRunnable, it)
            },
            currentTimeMillis = SystemClock::elapsedRealtime
        )

        private fun startService(): Boolean =
            try {
                ContextCompat.startForegroundService(
                    application, Intent(application, OpenFileService::class.java)
                )
                true
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Unable to start foreground service", e)
                false
            }

        fun onFileOpened() {
            handler.post { tracker.onFileOpened() }
        }

        fun onFileRead() {
            if (tracker.shouldNotifyRead()) {
                handler.post { tracker.onFileRead() }
            }
        }

        fun onFileReleased() {
            handler.post { tracker.onFileReleased() }
        }
    }
}
