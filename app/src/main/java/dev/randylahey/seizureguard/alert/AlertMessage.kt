package dev.randylahey.seizureguard.alert

import android.location.Location
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class AlertType(val label: String) {
    FALL("FALL DETECTED"),
    SEIZURE("SEIZURE DETECTED"),
    MANUAL("PANIC BUTTON PRESSED"),
}

object AlertMessage {

    private fun clock(at: Long): String =
        SimpleDateFormat("h:mm a", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("America/Chicago")
        }.format(Date(at))

    /**
     * The message Melissa actually receives. Kept short and unambiguous — it may
     * be read on a lock screen, in a hurry, by someone who is worried.
     */
    fun build(
        type: AlertType,
        location: Location?,
        at: Long = System.currentTimeMillis(),
        countdownSeconds: Int = 30,
    ): String = buildString {
        append("🚨 <b>${type.label}</b>\n\n")
        append("Chris's phone triggered an alert at ${clock(at)}.\n\n")

        if (location != null) {
            val lat = location.latitude
            val lon = location.longitude
            append("📍 <b>Location</b>\n")
            append("https://maps.apple.com/?ll=$lat,$lon&q=Chris\n")
            append(String.format(Locale.US, "%.6f, %.6f", lat, lon))
            if (location.hasAccuracy()) append(String.format(Locale.US, " (±%.0fm)", location.accuracy))
            val ageSec = (System.currentTimeMillis() - location.time) / 1000
            if (ageSec > 120) append("\n⚠️ Location is ${ageSec / 60} min old.")
            append("\n\n")
        } else {
            append("📍 Location unavailable.\n\n")
        }

        append(
            if (type == AlertType.MANUAL) "He pressed the panic button. Please check on him."
            else "He did not cancel within $countdownSeconds seconds. Please check on him."
        )
    }

    fun checkIn(at: Long = System.currentTimeMillis()): String =
        "💚 <b>SeizureGuard Check-In</b>\n\nChris is OK — monitoring is active.\n🕐 ${clock(at)}"

    fun test(at: Long = System.currentTimeMillis()): String =
        "🧪 <b>SeizureGuard Test</b>\n\nThis is a test from Chris's phone. No action needed.\n🕐 ${clock(at)}"
}
