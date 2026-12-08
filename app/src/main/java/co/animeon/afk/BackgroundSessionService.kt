package co.animeon.afk

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import java.util.Locale

/**
 * User-started foreground session for keeping AnimeOn's WebView audio available while the
 * screen is off. The timed wake lock is deliberately capped at eight hours.
 */
class BackgroundSessionService : Service() {

    companion object {
        const val ACTION_START = "co.animeon.afk.action.START_SESSION"
        const val ACTION_STOP = "co.animeon.afk.action.STOP_SESSION"
        const val EXTRA_ROOM_LABEL = "co.animeon.afk.extra.ROOM_LABEL"

        const val PREFS_NAME = "animeon_background_session"
        const val PREF_START_ELAPSED = "start_elapsed"
        const val PREF_END_ELAPSED = "end_elapsed"
        const val PREF_ROOM_LABEL = "room_label"
        private const val PREF_BOOT_COUNT = "boot_count"

        const val SESSION_LENGTH_MS = 8L * 60L * 60L * 1000L

        private const val CHANNEL_ID = "animeon_background_session"
        private const val NOTIFICATION_ID = 8108
        private const val NOTIFICATION_UPDATE_MS = 60_000L
    }

    inner class LocalBinder : Binder() {
        fun getService(): BackgroundSessionService = this@BackgroundSessionService
    }

    private val localBinder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val preferences by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private var sessionStartElapsed = 0L
    private var sessionEndElapsed = 0L
    private var roomLabel = "Зал клана AFK"
    private var sessionActive = false
    private var foreground = false
    private var wakeLock: PowerManager.WakeLock? = null

    private val notificationTicker = object : Runnable {
        override fun run() {
            if (!sessionActive) return

            if (remainingMillis() <= 0L) {
                stopSession()
                return
            }

            notificationManager().notify(NOTIFICATION_ID, buildNotification())
            mainHandler.postDelayed(this, NOTIFICATION_UPDATE_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder = localBinder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSession()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                startNewSession(intent.getStringExtra(EXTRA_ROOM_LABEL))
            }

            else -> restoreSessionOrStop()
        }

        return if (sessionActive) START_STICKY else START_NOT_STICKY
    }

    fun isSessionActive(): Boolean = sessionActive && remainingMillis() > 0L

    fun remainingMillis(): Long {
        if (!sessionActive) return 0L
        return (sessionEndElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
    }

    /** Called by the bound Activity's explicit Stop button. */
    fun stopByUser() = stopSession()

    private fun startNewSession(label: String?) {
        releaseWakeLock()
        val now = SystemClock.elapsedRealtime()
        sessionStartElapsed = now
        sessionEndElapsed = now + SESSION_LENGTH_MS
        roomLabel = label?.trim()?.takeIf { it.isNotEmpty() }?.take(48) ?: "Зал клана AFK"

        val editor = preferences.edit()
            .putLong(PREF_START_ELAPSED, sessionStartElapsed)
            .putLong(PREF_END_ELAPSED, sessionEndElapsed)
            .putString(PREF_ROOM_LABEL, roomLabel)
        val bootCount = currentBootCount()
        if (bootCount != null) editor.putInt(PREF_BOOT_COUNT, bootCount)
        else editor.remove(PREF_BOOT_COUNT)
        editor.apply()

        activateSession()
    }

    /** Try to resume the same eight-hour window if Android restarts this sticky service. */
    private fun restoreSessionOrStop() {
        val now = SystemClock.elapsedRealtime()
        val savedStart = preferences.getLong(PREF_START_ELAPSED, 0L)
        val savedEnd = preferences.getLong(PREF_END_ELAPSED, 0L)
        val savedBootCount = preferences.getInt(PREF_BOOT_COUNT, -1)
        val currentBootCount = currentBootCount()
        val deviceRebooted = savedBootCount >= 0 && currentBootCount != null &&
            savedBootCount != currentBootCount

        // elapsedRealtime resets on reboot; never restore a session from before that reboot.
        if (savedStart <= 0L || savedEnd <= now || now < savedStart || deviceRebooted) {
            clearSavedSession()
            stopSelf()
            return
        }

        sessionStartElapsed = savedStart
        sessionEndElapsed = savedEnd
        roomLabel = preferences.getString(PREF_ROOM_LABEL, null) ?: "Зал клана AFK"
        activateSession()
    }

    private fun activateSession() {
        sessionActive = true
        createNotificationChannel()

        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        foreground = true

        acquireTimedWakeLock(remainingMillis())
        mainHandler.removeCallbacks(notificationTicker)
        mainHandler.postDelayed(notificationTicker, NOTIFICATION_UPDATE_MS)
    }

    private fun acquireTimedWakeLock(timeoutMs: Long) {
        if (timeoutMs <= 0L) return
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        val lock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "$packageName:AnimeOnBackgroundSession"
        )
        lock.setReferenceCounted(false)
        lock.acquire(timeoutMs)
        wakeLock = lock
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock ->
            if (lock.isHeld) lock.release()
        }
        wakeLock = null
    }

    fun stopSession() {
        val hadSession = sessionActive || foreground || wakeLock?.isHeld == true
        sessionActive = false
        sessionStartElapsed = 0L
        sessionEndElapsed = 0L
        mainHandler.removeCallbacks(notificationTicker)
        releaseWakeLock()
        clearSavedSession()

        if (foreground) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            foreground = false
        }

        if (hadSession) stopSelf()
    }

    private fun currentBootCount(): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return null
        return try {
            Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT)
                .takeIf { it >= 0 }
        } catch (_: Settings.SettingNotFoundException) {
            null
        }
    }

    private fun clearSavedSession() {
        preferences.edit()
            .remove(PREF_START_ELAPSED)
            .remove(PREF_END_ELAPSED)
            .remove(PREF_ROOM_LABEL)
            .remove(PREF_BOOT_COUNT)
            .apply()
    }

    private fun buildNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            this,
            1,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, BackgroundSessionService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val remaining = formatDuration(remainingMillis())
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        builder
            .setSmallIcon(R.drawable.ic_stat_headphones)
            .setContentTitle("AnimeOn · фоновая сессия")
            .setContentText("$roomLabel · осталось $remaining")
            .setSubText("Сеанс до 8 часов")
            .setContentIntent(openAppPendingIntent)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPriority(Notification.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setColor(0xFF8B6DFF.toInt())
            .addAction(android.R.drawable.ic_media_pause, "Остановить", stopPendingIntent)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setSilent(true)
        }
        return builder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            "Фоновый режим AnimeOn",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Уведомление о запущенной фоновой сессии AnimeOn"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        notificationManager().createNotificationChannel(channel)
    }

    private fun notificationManager(): NotificationManager =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun formatDuration(milliseconds: Long): String {
        val totalSeconds = (milliseconds.coerceAtLeast(0L) / 1000L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // The WebView belongs to the Activity. If its task is explicitly dismissed, stop the
        // session too instead of keeping an orphaned wake lock after the player is gone.
        stopSession()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(notificationTicker)
        releaseWakeLock()
        if (sessionActive) {
            sessionActive = false
            clearSavedSession()
        }
        super.onDestroy()
    }
}
