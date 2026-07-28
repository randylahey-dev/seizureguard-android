package dev.randylahey.seizureguard.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings as AndroidSettings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.randylahey.seizureguard.R
import dev.randylahey.seizureguard.alert.AlertActivity
import dev.randylahey.seizureguard.alert.AlertMessage
import dev.randylahey.seizureguard.alert.AlertType
import dev.randylahey.seizureguard.data.Settings
import dev.randylahey.seizureguard.detect.DetectionEvent
import dev.randylahey.seizureguard.detect.SeizureDetector
import dev.randylahey.seizureguard.net.TelegramClient
import dev.randylahey.seizureguard.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers

/**
 * The whole safety path lives here rather than in an Activity, so it survives the
 * UI being swiped away. The countdown is owned by the service too — AlertActivity
 * is only a window onto it. If the activity is killed mid-countdown, the alert
 * still fires.
 */
class MonitorService : Service(), SensorEventListener {

    companion object {
        const val ACTION_START = "sg.START"
        const val ACTION_STOP = "sg.STOP"
        const val ACTION_PANIC = "sg.PANIC"
        const val ACTION_CANCEL = "sg.CANCEL"
        const val ACTION_TEST = "sg.TEST"
        const val ACTION_FLUSH = "sg.FLUSH"

        const val EXTRA_COUNTDOWN = "countdown"
        const val EXTRA_TYPE = "type"

        private const val CH_MONITOR = "monitor"
        private const val CH_ALERT = "alert"
        private const val CH_STATUS = "status"
        private const val NOTIF_MONITOR = 1
        private const val NOTIF_ALERT = 2
        private const val NOTIF_STATUS = 3

        private const val TAG = "SG/Service"
        private const val G = 9.80665f

        fun start(ctx: Context) = ctx.startForegroundService(intent(ctx, ACTION_START))
        fun stop(ctx: Context) = ctx.startService(intent(ctx, ACTION_STOP))
        fun panic(ctx: Context) = ctx.startForegroundService(intent(ctx, ACTION_PANIC))
        fun cancel(ctx: Context) = ctx.startService(intent(ctx, ACTION_CANCEL))
        fun test(ctx: Context) = ctx.startService(intent(ctx, ACTION_TEST))
        fun flush(ctx: Context) = ctx.startService(intent(ctx, ACTION_FLUSH))

        private fun intent(ctx: Context, action: String) =
            Intent(ctx, MonitorService::class.java).setAction(action)
    }

    private lateinit var settings: Settings
    private lateinit var sensorManager: SensorManager
    private lateinit var location: LocationTracker
    private lateinit var notifications: NotificationManager

    private var detector = SeizureDetector()
    private var accel: Sensor? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var countdownJob: Job? = null

    private var alarm: MediaPlayer? = null
    private var vibrator: Vibrator? = null

    private var monitoring = false
    private var sampleCount = 0
    private var lastRateTick = 0L

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        notifications = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        location = LocationTracker(this)
        accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startMonitoring()
            ACTION_STOP -> { stopMonitoring(); stopSelf() }
            ACTION_PANIC -> { ensureForeground(); beginCountdown(AlertType.MANUAL) }
            ACTION_CANCEL -> cancelCountdown()
            ACTION_TEST -> sendTest()
            ACTION_FLUSH -> flushPending()
            else -> if (settings.monitorEnabled) startMonitoring() else stopSelf()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------- monitoring ----------------

    private fun startMonitoring() {
        ensureForeground()
        if (monitoring) return

        val sensor = accel
        if (sensor == null) {
            Log.e(TAG, "no accelerometer")
            notify(NOTIF_STATUS, status("No accelerometer", "This device cannot run SeizureGuard."))
            return
        }

        detector = SeizureDetector(settings.detectorConfig())
        detector.reset()

        // 50 Hz, batching disabled — batched samples arrive in bursts, which
        // would defeat timing-sensitive detection.
        sensorManager.registerListener(this, sensor, 20_000, 0)

        if (settings.includeLocation) location.start()

        if (settings.keepCpuAwake) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SeizureGuard::monitor").apply {
                setReferenceCounted(false)
                acquire()
            }
        }

        monitoring = true
        settings.monitorEnabled = true
        MonitorState.setStatus(MonitorState.Status.MONITORING)
        updateMonitorNotification()
        flushPending()
    }

    private fun stopMonitoring() {
        if (monitoring) {
            sensorManager.unregisterListener(this)
            location.stop()
            wakeLock?.let { if (it.isHeld) it.release() }
            wakeLock = null
            monitoring = false
        }
        cancelCountdown()
        settings.monitorEnabled = false
        MonitorState.setStatus(MonitorState.Status.STOPPED)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        if (countdownJob != null) return  // already alerting

        // Android reports m/s^2 including gravity; the detector wants g.
        val gx = event.values[0] / G
        val gy = event.values[1] / G
        val gz = event.values[2] / G
        val now = SystemClock.elapsedRealtime()

        val detected = detector.onSample(gx, gy, gz, now)

        sampleCount++
        if (now - lastRateTick >= 1000) {
            val rate = sampleCount * 1000f / (now - lastRateTick).coerceAtLeast(1)
            MonitorState.setLive(detector.lastMagnitude, detector.lastVariance, detector.lastFrequencyHz, rate)
            sampleCount = 0
            lastRateTick = now
        }

        when (detected) {
            DetectionEvent.SEIZURE -> if (settings.detectSeizure) beginCountdown(AlertType.SEIZURE)
            DetectionEvent.FALL -> if (settings.detectFall) beginCountdown(AlertType.FALL)
            null -> Unit
        }
    }

    // ---------------- countdown + alert ----------------

    private fun beginCountdown(type: AlertType) {
        if (countdownJob != null) return

        val seconds = settings.countdownSeconds
        MonitorState.setStatus(MonitorState.Status.COUNTDOWN)

        startAlarm()
        showCountdownUi(type, seconds)

        countdownJob = scope.launch {
            for (remaining in seconds downTo 1) {
                AlertActivity.remaining.value = remaining
                delay(1000)
            }
            AlertActivity.remaining.value = 0
            fireAlert(type)
        }
    }

    private fun cancelCountdown() {
        countdownJob?.cancel()
        countdownJob = null
        stopAlarm()
        AlertActivity.dismiss.value = true
        notifications.cancel(NOTIF_ALERT)
        if (monitoring) {
            detector.reset()
            MonitorState.setStatus(MonitorState.Status.MONITORING)
            MonitorState.setLastEvent("Cancelled at ${timeNow()}")
        }
        updateMonitorNotification()
    }

    private fun fireAlert(type: AlertType) {
        stopAlarm()
        AlertActivity.dismiss.value = true
        notifications.cancel(NOTIF_ALERT)
        MonitorState.setStatus(MonitorState.Status.SENDING)

        val text = AlertMessage.build(
            type = type,
            location = if (settings.includeLocation) location.current() else null,
            countdownSeconds = settings.countdownSeconds,
        )

        scope.launch {
            val ok = TelegramClient.send(settings.botToken, settings.chatId, text)
            countdownJob = null
            if (ok) {
                MonitorState.setStatus(MonitorState.Status.SENT)
                MonitorState.setLastEvent("${type.label} — alert sent ${timeNow()}")
                notify(NOTIF_STATUS, status("Alert sent", "${type.label} — Melissa was notified."))
            } else {
                queue(text)
                MonitorState.setStatus(MonitorState.Status.FAILED)
                MonitorState.setLastEvent("${type.label} — SEND FAILED ${timeNow()}")
                // A failed alert is a silent failure of a safety system. Make it loud.
                notify(
                    NOTIF_STATUS,
                    status(
                        "⚠️ ALERT DID NOT SEND",
                        "${type.label} at ${timeNow()} could not reach Telegram. It is queued and will retry. Call for help directly.",
                        ongoing = true,
                    )
                )
            }
            delay(10_000)
            if (monitoring) {
                detector.reset()
                MonitorState.setStatus(MonitorState.Status.MONITORING)
                updateMonitorNotification()
            }
        }
    }

    private fun sendTest() {
        scope.launch {
            val ok = TelegramClient.sendOnce(settings.botToken, settings.chatId, AlertMessage.test())
            MonitorState.setLastEvent(if (ok) "Test sent ${timeNow()}" else "Test FAILED ${timeNow()}")
            notify(
                NOTIF_STATUS,
                status(
                    if (ok) "Test sent" else "Test failed",
                    if (ok) "Melissa received a test message." else "Could not reach Telegram. Check the token, chat ID, and network."
                )
            )
        }
    }

    private fun queue(text: String) {
        settings.pendingAlerts = settings.pendingAlerts + text
        MonitorState.setPendingCount(settings.pendingAlerts.size)
    }

    /** Retry anything that failed earlier. Called on start and on demand. */
    private fun flushPending() {
        val pending = settings.pendingAlerts
        if (pending.isEmpty()) { MonitorState.setPendingCount(0); return }
        scope.launch {
            val remaining = pending.filterNot { TelegramClient.sendOnce(settings.botToken, settings.chatId, it) }
            settings.pendingAlerts = remaining
            MonitorState.setPendingCount(remaining.size)
            if (remaining.isEmpty()) notifications.cancel(NOTIF_STATUS)
        }
    }

    // ---------------- alarm ----------------

    private fun startAlarm() {
        runCatching {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.setStreamVolume(
                AudioManager.STREAM_ALARM,
                am.getStreamMaxVolume(AudioManager.STREAM_ALARM),
                0
            )
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            alarm = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(this@MonitorService, uri)
                isLooping = true
                prepare()
                start()
            }
        }.onFailure { Log.w(TAG, "alarm sound failed", it) }

        runCatching {
            val pattern = longArrayOf(0, 600, 400)
            vibrator?.vibrate(VibrationEffect.createWaveform(pattern, 0))
        }
    }

    private fun stopAlarm() {
        runCatching { alarm?.stop(); alarm?.release() }
        alarm = null
        runCatching { vibrator?.cancel() }
    }

    // ---------------- notifications ----------------

    private fun createChannels() {
        notifications.createNotificationChannel(
            NotificationChannel(CH_MONITOR, "Monitoring", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Ongoing notice that SeizureGuard is watching."
                setShowBadge(false)
            }
        )
        notifications.createNotificationChannel(
            NotificationChannel(CH_ALERT, "Alert countdown", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "The cancel-or-alert countdown. Must be able to interrupt."
                enableVibration(true)
                setBypassDnd(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
        )
        notifications.createNotificationChannel(
            NotificationChannel(CH_STATUS, "Alert results", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Whether an alert actually reached Melissa."
            }
        )
    }

    private fun ensureForeground() {
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        // Only claim the location type if the permission is actually granted,
        // otherwise startForeground throws.
        if (settings.includeLocation && location.hasPermission()) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        ServiceCompat.startForeground(this, NOTIF_MONITOR, monitorNotification(), types)
    }

    private fun monitorNotification(): android.app.Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val panic = PendingIntent.getForegroundService(
            this, 1, Intent(this, MonitorService::class.java).setAction(ACTION_PANIC),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CH_MONITOR)
            .setSmallIcon(R.drawable.ic_monitor)
            .setContentTitle(if (monitoring) "SeizureGuard active" else "SeizureGuard paused")
            .setContentText(if (monitoring) "Watching for seizures and falls." else "Not monitoring.")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Panic", panic)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateMonitorNotification() {
        if (monitoring || countdownJob != null) notify(NOTIF_MONITOR, monitorNotification())
    }

    /**
     * Raise the countdown screen. Tries a direct activity start first, and always
     * posts a full-screen-intent notification as the fallback — background activity
     * starts are restricted, and this is not a path that may quietly fail.
     */
    private fun showCountdownUi(type: AlertType, seconds: Int) {
        val intent = Intent(this, AlertActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(EXTRA_TYPE, type.name)
            .putExtra(EXTRA_COUNTDOWN, seconds)

        AlertActivity.dismiss.value = false
        AlertActivity.remaining.value = seconds

        val fullScreen = PendingIntent.getActivity(
            this, 2, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val cancel = PendingIntent.getService(
            this, 3, Intent(this, MonitorService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE
        )

        notify(
            NOTIF_ALERT,
            NotificationCompat.Builder(this, CH_ALERT)
                .setSmallIcon(R.drawable.ic_monitor)
                .setContentTitle("⚠️ ${type.label}")
                .setContentText("Alerting Melissa in $seconds seconds. Tap to cancel.")
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setOngoing(true)
                .setFullScreenIntent(fullScreen, true)
                .addAction(0, "I'M OK — CANCEL", cancel)
                .build()
        )

        runCatching { startActivity(intent) }
            .onFailure { Log.w(TAG, "direct activity start blocked; relying on full-screen intent", it) }
    }

    private fun status(title: String, body: String, ongoing: Boolean = false) =
        NotificationCompat.Builder(this, CH_STATUS)
            .setSmallIcon(R.drawable.ic_monitor)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(!ongoing)
            .setOngoing(ongoing)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 4, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    private fun notify(id: Int, n: android.app.Notification) =
        runCatching { notifications.notify(id, n) }
            .onFailure { Log.w(TAG, "notify failed (permission?)", it) }

    private fun timeNow() = java.text.SimpleDateFormat("h:mm a", java.util.Locale.US)
        .format(java.util.Date())

    override fun onDestroy() {
        stopAlarm()
        scope.cancel()
        runCatching { sensorManager.unregisterListener(this) }
        location.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
}

/** Convenience for the UI: is the app exempt from battery optimisation? */
fun Context.isBatteryOptimizationIgnored(): Boolean {
    val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(packageName)
}

fun Context.batteryOptimizationIntent(): Intent =
    Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
