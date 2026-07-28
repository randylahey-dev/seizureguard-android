package dev.randylahey.seizureguard.data

import android.content.Context
import android.content.SharedPreferences
import dev.randylahey.seizureguard.BuildConfig
import dev.randylahey.seizureguard.detect.DetectorConfig

/**
 * Plain SharedPreferences — no DataStore, no extra dependency. This app should
 * have as few moving parts as possible.
 */
class Settings(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("seizureguard", Context.MODE_PRIVATE)

    var botToken: String
        get() = prefs.getString(K_TOKEN, null) ?: BuildConfig.DEFAULT_BOT_TOKEN
        set(v) = prefs.edit().putString(K_TOKEN, v.trim()).apply()

    var chatId: String
        get() = prefs.getString(K_CHAT, null) ?: BuildConfig.DEFAULT_CHAT_ID
        set(v) = prefs.edit().putString(K_CHAT, v.trim()).apply()

    /** Whether monitoring should be running — also used to decide boot restart. */
    var monitorEnabled: Boolean
        get() = prefs.getBoolean(K_ENABLED, false)
        set(v) = prefs.edit().putBoolean(K_ENABLED, v).apply()

    var countdownSeconds: Int
        get() = prefs.getInt(K_COUNTDOWN, 30)
        set(v) = prefs.edit().putInt(K_COUNTDOWN, v.coerceIn(5, 120)).apply()

    var detectSeizure: Boolean
        get() = prefs.getBoolean(K_SEIZURE, true)
        set(v) = prefs.edit().putBoolean(K_SEIZURE, v).apply()

    var detectFall: Boolean
        get() = prefs.getBoolean(K_FALL, true)
        set(v) = prefs.edit().putBoolean(K_FALL, v).apply()

    /**
     * Hold a partial wake lock so the CPU keeps delivering sensor samples with the
     * screen off. Costs real battery; without it Android batches or drops samples
     * during deep sleep and detection becomes unreliable.
     */
    var keepCpuAwake: Boolean
        get() = prefs.getBoolean(K_WAKELOCK, true)
        set(v) = prefs.edit().putBoolean(K_WAKELOCK, v).apply()

    var includeLocation: Boolean
        get() = prefs.getBoolean(K_LOCATION, true)
        set(v) = prefs.edit().putBoolean(K_LOCATION, v).apply()

    // --- Tunable detection thresholds, exposed so they can be calibrated on-device ---

    var seizureVariance: Float
        get() = prefs.getFloat(K_VARIANCE, 1.5f)
        set(v) = prefs.edit().putFloat(K_VARIANCE, v).apply()

    var fallImpactG: Float
        get() = prefs.getFloat(K_IMPACT, 3.0f)
        set(v) = prefs.edit().putFloat(K_IMPACT, v).apply()

    /** Queue of alerts that failed to send, as raw Telegram text. */
    var pendingAlerts: List<String>
        get() = prefs.getStringSet(K_PENDING, emptySet())?.toList() ?: emptyList()
        set(v) = prefs.edit().putStringSet(K_PENDING, v.toSet()).apply()

    fun detectorConfig() = DetectorConfig(
        fallImpactG = fallImpactG,
        seizureVariance = seizureVariance,
    )

    val isConfigured: Boolean
        get() = botToken.isNotBlank() && chatId.isNotBlank()

    private companion object {
        const val K_TOKEN = "telegram.botToken"
        const val K_CHAT = "telegram.chatId"
        const val K_ENABLED = "monitor.enabled"
        const val K_COUNTDOWN = "alert.countdownSeconds"
        const val K_SEIZURE = "detect.seizure"
        const val K_FALL = "detect.fall"
        const val K_WAKELOCK = "monitor.keepCpuAwake"
        const val K_LOCATION = "alert.includeLocation"
        const val K_VARIANCE = "detect.seizureVariance"
        const val K_IMPACT = "detect.fallImpactG"
        const val K_PENDING = "alert.pending"
    }
}
