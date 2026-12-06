package com.earguard.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.earguard.app.R
import com.earguard.app.audio.AudioOutputDevice
import com.earguard.app.audio.DeviceClassifier
import com.earguard.app.data.DailyStat
import com.earguard.app.data.EarGuardPrefs
import com.earguard.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class EarGuardService : Service() {

    private lateinit var prefs: EarGuardPrefs
    private lateinit var audioManager: AudioManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var classifier: DeviceClassifier

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tickerJob: Job? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var elapsedSeconds: Int = 0
    private var restingSeconds: Int = 0
    private var hasAlertedThisSession: Boolean = false
    private var secondsSinceLastAlert: Int = 0
    private var lastTickElapsedRealtime: Long = 0L

    private var cachedActiveDevice: AudioOutputDevice? = null
    private var lastDeviceQueryRealtimeMs: Long = 0L
    private var cachedWeeklyStats: List<DailyStat> = emptyList()
    private var lastStatsRefreshMinute: Int = -1

    private var lastNotifUpdateMs: Long = 0L
    private var lastNotifMode: MonitorMode? = null
    private var lastNotifSummary: String = ""

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            evaluateNow(refreshDevice = true, forceNotifUpdate = true)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            evaluateNow(refreshDevice = true, forceNotifUpdate = true)
        }
    }

    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            evaluateNow(refreshDevice = false, forceNotifUpdate = true)
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = EarGuardPrefs(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        classifier = DeviceClassifier(this, prefs)

        createNotificationChannels()
        startForegroundSafely(buildStatusNotification("护耳监测已启动", "正在识别音频输出通道…"))

        audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
        audioManager.registerAudioPlaybackCallback(playbackCallback, mainHandler)

        lastTickElapsedRealtime = SystemClock.elapsedRealtime()
        cachedWeeklyStats = prefs.getLast7DaysStats()
        evaluateNow(refreshDevice = true, forceNotifUpdate = true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RESET -> {
                resetSession()
                notificationManager.cancel(NOTIF_ALERT_ID)
                evaluateNow(refreshDevice = true, forceNotifUpdate = true)
            }
            ACTION_TEST_ALERT -> {
                triggerBreakAlert(isTest = true)
            }
            ACTION_REFRESH -> {
                evaluateNow(refreshDevice = true, forceNotifUpdate = true)
            }
            ACTION_UI_VISIBILITY -> {
                evaluateNow(refreshDevice = false, forceNotifUpdate = false)
            }
            ACTION_STOP -> {
                prefs.monitoringEnabled = false
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                evaluateNow(refreshDevice = true, forceNotifUpdate = true)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopTicker()
        try {
            audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        } catch (_: Exception) {
        }
        try {
            audioManager.unregisterAudioPlaybackCallback(playbackCallback)
        } catch (_: Exception) {
        }
        serviceScope.cancel()

        val activeDevice = try {
            classifier.getCurrentActiveOutput()
        } catch (_: Exception) {
            cachedActiveDevice
        }
        EarGuardStateBus.update(
            EarGuardUiState(
                mode = MonitorMode.STOPPED,
                elapsedSeconds = 0,
                targetSeconds = prefs.reminderMinutes * 60,
                restingSeconds = 0,
                resetThresholdSeconds = prefs.resetMinutes * 60,
                activeDevice = activeDevice,
                isAudioPlaying = false,
                todayTotalSeconds = prefs.getTodayListeningSeconds(),
                todayReminderCount = prefs.getTodayReminderCount(),
                weeklyStats = prefs.getLast7DaysStats(),
                serviceRunning = false
            )
        )
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundSafely(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_STATUS_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_STATUS_ID, notification)
        }
    }

    /**
     * Event-driven ticker:
     * - Stopped completely in IDLE mode (0 CPU wakeups while no in-ear audio is playing).
     * - 1s interval when MainActivity is visible on screen for smooth UI ring updates.
     * - Adaptive 5s interval (clamped to exact reminder/reset deadline) when running in background.
     */
    private fun ensureTickerRunning() {
        if (tickerJob?.isActive == true) return
        lastTickElapsedRealtime = SystemClock.elapsedRealtime()
        tickerJob = serviceScope.launch {
            while (isActive) {
                val sleepMs = computeNextSleepMs()
                delay(sleepMs)
                evaluateNow(refreshDevice = false, forceNotifUpdate = false)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    @Synchronized
    private fun computeNextSleepMs(): Long {
        if (EarGuardStateBus.isUiVisible) return 1000L

        val targetSeconds = prefs.reminderMinutes * 60
        val resetThresholdSeconds = prefs.resetMinutes * 60
        val repeatSeconds = prefs.repeatMinutes * 60

        val remainSec = when {
            lastNotifMode == MonitorMode.COUNTING -> (targetSeconds - elapsedSeconds).coerceAtLeast(1)
            lastNotifMode == MonitorMode.ALERTED && repeatSeconds > 0 ->
                (repeatSeconds - secondsSinceLastAlert).coerceAtLeast(1)
            lastNotifMode == MonitorMode.RESTING ->
                (resetThresholdSeconds - restingSeconds).coerceAtLeast(1)
            else -> 5
        }
        return (remainSec.coerceAtMost(5) * 1000L).coerceAtLeast(1000L)
    }

    @Synchronized
    private fun evaluateNow(refreshDevice: Boolean, forceNotifUpdate: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val deltaSeconds = if (tickerJob?.isActive == true && lastTickElapsedRealtime > 0L) {
            val d = ((now - lastTickElapsedRealtime) / 1000L).toInt().coerceIn(0, 60)
            if (d > 0) lastTickElapsedRealtime += d * 1000L
            d
        } else {
            lastTickElapsedRealtime = now
            0
        }

        // Refresh active device only on system device callbacks, explicit refresh, or 30s safety interval
        val shouldQueryDevice = refreshDevice ||
            cachedActiveDevice == null ||
            (now - lastDeviceQueryRealtimeMs >= 30_000L)
        if (shouldQueryDevice) {
            cachedActiveDevice = classifier.getCurrentActiveOutput()
            lastDeviceQueryRealtimeMs = now
        }
        val activeDevice = cachedActiveDevice!!

        val isPlaying = isActiveMediaOrVoicePlaying()
        val targetSeconds = prefs.reminderMinutes * 60
        val resetThresholdSeconds = prefs.resetMinutes * 60
        val repeatSeconds = prefs.repeatMinutes * 60

        val shouldCount = activeDevice.isInEarCounted && (!prefs.onlyCountWhenPlaying || isPlaying)

        val mode: MonitorMode
        if (shouldCount) {
            restingSeconds = 0
            if (deltaSeconds > 0) {
                elapsedSeconds += deltaSeconds
                prefs.addListeningSeconds(deltaSeconds)
                if (hasAlertedThisSession) {
                    secondsSinceLastAlert += deltaSeconds
                }
            }

            if (elapsedSeconds >= targetSeconds) {
                mode = MonitorMode.ALERTED
                if (!hasAlertedThisSession) {
                    hasAlertedThisSession = true
                    secondsSinceLastAlert = 0
                    prefs.incrementTodayReminders()
                    triggerBreakAlert(isTest = false)
                } else if (repeatSeconds > 0 && secondsSinceLastAlert >= repeatSeconds) {
                    secondsSinceLastAlert = 0
                    prefs.incrementTodayReminders()
                    triggerBreakAlert(isTest = false)
                }
            } else {
                mode = MonitorMode.COUNTING
            }
            ensureTickerRunning()
        } else {
            if (elapsedSeconds > 0) {
                if (deltaSeconds > 0) {
                    restingSeconds += deltaSeconds
                }
                if (restingSeconds >= resetThresholdSeconds) {
                    resetSession()
                    notificationManager.cancel(NOTIF_ALERT_ID)
                    mode = MonitorMode.IDLE
                    stopTicker()
                } else {
                    mode = MonitorMode.RESTING
                    ensureTickerRunning()
                }
            } else {
                restingSeconds = 0
                hasAlertedThisSession = false
                secondsSinceLastAlert = 0
                mode = MonitorMode.IDLE
                // Zero-polling idle: rely 100% on AudioDeviceCallback & AudioPlaybackCallback
                stopTicker()
            }
        }

        val todayTotalSec = prefs.getTodayListeningSeconds()
        val currentMinuteBucket = todayTotalSec / 60
        if (cachedWeeklyStats.isEmpty() || currentMinuteBucket != lastStatsRefreshMinute || refreshDevice) {
            cachedWeeklyStats = prefs.getLast7DaysStats()
            lastStatsRefreshMinute = currentMinuteBucket
        }

        val uiState = EarGuardUiState(
            mode = mode,
            elapsedSeconds = elapsedSeconds,
            targetSeconds = targetSeconds,
            restingSeconds = restingSeconds,
            resetThresholdSeconds = resetThresholdSeconds,
            activeDevice = activeDevice,
            isAudioPlaying = isPlaying,
            todayTotalSeconds = todayTotalSec,
            todayReminderCount = prefs.getTodayReminderCount(),
            weeklyStats = cachedWeeklyStats,
            serviceRunning = true
        )
        EarGuardStateBus.update(uiState)
        updateStatusNotificationIfNeeded(uiState, forceNotifUpdate)
    }

    private fun resetSession() {
        elapsedSeconds = 0
        restingSeconds = 0
        hasAlertedThisSession = false
        secondsSinceLastAlert = 0
    }

    private fun isActiveMediaOrVoicePlaying(): Boolean {
        val configs = try {
            audioManager.activePlaybackConfigurations
        } catch (_: Exception) {
            emptyList()
        }
        val relevantConfigActive = configs.any { cfg ->
            val usage = cfg.audioAttributes.usage
            usage == AudioAttributes.USAGE_MEDIA ||
                usage == AudioAttributes.USAGE_GAME ||
                usage == AudioAttributes.USAGE_ASSISTANT ||
                usage == AudioAttributes.USAGE_VOICE_COMMUNICATION
        }
        return relevantConfigActive || audioManager.isMusicActive
    }

    private fun updateStatusNotificationIfNeeded(state: EarGuardUiState, force: Boolean) {
        val dev = state.activeDevice
        val title: String
        val content: String

        when (state.mode) {
            MonitorMode.COUNTING -> {
                val timeDisplay = if (EarGuardStateBus.isUiVisible) {
                    formatMinSec(state.elapsedSeconds)
                } else {
                    "${state.elapsedSeconds / 60} 分钟"
                }
                title = "🎧 ${dev?.name ?: "入耳式耳机"} · 已听 $timeDisplay / ${prefs.reminderMinutes} 分钟"
                content = if (prefs.onlyCountWhenPlaying) {
                    "音频播放中，满 ${prefs.reminderMinutes} 分钟将震动提醒休息"
                } else {
                    "已连接入耳式耳机，满 ${prefs.reminderMinutes} 分钟将震动提醒休息"
                }
            }
            MonitorMode.ALERTED -> {
                title = "⚠️ 已佩戴 ${state.elapsedSeconds / 60} 分钟，建议摘下休息"
                content = "摘下或暂停 ${prefs.resetMinutes} 分钟后自动清零计时"
            }
            MonitorMode.RESTING -> {
                val remain = (state.resetThresholdSeconds - state.restingSeconds).coerceAtLeast(0)
                title = "⏸ 休息中 · 已累计 ${formatMinSec(state.elapsedSeconds)}"
                content = "继续休息 ${formatMinSec(remain)} 后将自动清零本次计时"
            }
            else -> {
                val outputLabel = dev?.name ?: "手机外放"
                title = if (dev?.isInEarCounted == true) {
                    "🎧 $outputLabel（未播放音频 · 低功耗待机）"
                } else {
                    "✓ 护耳监测中 · 当前为 $outputLabel"
                }
                content = if (dev?.isInEarCounted == true) {
                    "开始播放播客或音乐时将自动计时"
                } else {
                    "检测到入耳式耳机播放音频时自动开始计时"
                }
            }
        }

        val summary = "$title|$content"
        val now = SystemClock.elapsedRealtime()
        val modeChanged = state.mode != lastNotifMode
        val minIntervalMs = if (EarGuardStateBus.isUiVisible) 1000L else 15_000L

        if (force || modeChanged || (summary != lastNotifSummary && now - lastNotifUpdateMs >= minIntervalMs)) {
            lastNotifMode = state.mode
            lastNotifSummary = summary
            lastNotifUpdateMs = now
            notificationManager.notify(NOTIF_STATUS_ID, buildStatusNotification(title, content))
        }
    }

    private fun buildStatusNotification(title: String, content: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this,
            100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val resetIntent = Intent(this, EarGuardService::class.java).apply { action = ACTION_RESET }
        val resetPending = PendingIntent.getService(
            this,
            101,
            resetIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, EarGuardService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            102,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_STATUS_ID)
            .setSmallIcon(R.drawable.ic_notif_headset)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openPending)
            .addAction(0, "重置计时", resetPending)
            .addAction(0, "停止监测", stopPending)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun triggerBreakAlert(isTest: Boolean) {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this,
            200,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val resetIntent = Intent(this, EarGuardService::class.java).apply { action = ACTION_RESET }
        val resetPending = PendingIntent.getService(
            this,
            201,
            resetIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val minutes = if (isTest) prefs.reminderMinutes else (elapsedSeconds / 60).coerceAtLeast(prefs.reminderMinutes)
        val title = if (isTest) {
            "护耳提醒测试：已佩戴 $minutes 分钟"
        } else {
            "该摘下耳机休息一会儿啦"
        }
        val text = if (isTest) {
            "这是模拟满 $minutes 分钟时的静音弹窗与震动效果（不会打断播客）。"
        } else {
            "您已连续使用入耳式耳机约 $minutes 分钟，请摘下耳机让耳朵放松 ${prefs.resetMinutes} 分钟。"
        }

        val notif = NotificationCompat.Builder(this, CHANNEL_ALERT_ID)
            .setSmallIcon(R.drawable.ic_notif_headset)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setSound(null)
            .setVibrate(VIBRATION_PATTERN)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .addAction(0, "我已摘下 · 重置计时", resetPending)
            .build()

        notificationManager.notify(NOTIF_ALERT_ID, notif)
        triggerDistinctVibration()
    }

    private fun triggerDistinctVibration() {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (vibrator.hasVibrator()) {
                val effect = VibrationEffect.createWaveform(VIBRATION_PATTERN, -1)
                vibrator.vibrate(effect)
            }
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannels() {
        val statusChannel = NotificationChannel(
            CHANNEL_STATUS_ID,
            getString(R.string.channel_status_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_status_desc)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }

        val alertChannel = NotificationChannel(
            CHANNEL_ALERT_ID,
            getString(R.string.channel_alert_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.channel_alert_desc)
            setSound(null, null)
            enableVibration(true)
            vibrationPattern = VIBRATION_PATTERN
            enableLights(true)
        }

        notificationManager.createNotificationChannel(statusChannel)
        notificationManager.createNotificationChannel(alertChannel)
    }

    companion object {
        const val CHANNEL_STATUS_ID = "earguard_status_channel"
        const val CHANNEL_ALERT_ID = "earguard_alert_silent_vibrate_v1"
        const val NOTIF_STATUS_ID = 1001
        const val NOTIF_ALERT_ID = 2002

        const val ACTION_RESET = "com.earguard.app.ACTION_RESET"
        const val ACTION_TEST_ALERT = "com.earguard.app.ACTION_TEST_ALERT"
        const val ACTION_REFRESH = "com.earguard.app.ACTION_REFRESH"
        const val ACTION_UI_VISIBILITY = "com.earguard.app.ACTION_UI_VISIBILITY"
        const val ACTION_STOP = "com.earguard.app.ACTION_STOP"

        private val VIBRATION_PATTERN = longArrayOf(0, 450, 200, 450, 200, 700)

        fun formatMinSec(totalSeconds: Int): String {
            val safe = totalSeconds.coerceAtLeast(0)
            val m = safe / 60
            val s = safe % 60
            return String.format("%02d:%02d", m, s)
        }

        fun start(context: Context) {
            val intent = Intent(context, EarGuardService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun sendAction(context: Context, action: String) {
            val intent = Intent(context, EarGuardService::class.java).apply { this.action = action }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
