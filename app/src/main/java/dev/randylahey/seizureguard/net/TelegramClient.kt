package dev.randylahey.seizureguard.net

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Telegram Bot API sender. Deliberately dependency-free (HttpURLConnection, not
 * OkHttp/Retrofit) — fewer libraries is fewer things that can break a safety path.
 *
 * Every send retries. A single failed POST is not allowed to be the reason an
 * alert never arrives, so we retry with backoff and the caller persists anything
 * that still fails for a later attempt.
 */
object TelegramClient {

    private const val TAG = "SG/Telegram"

    /** Backoff schedule in ms. Total ~35s of trying before we give up and queue. */
    private val retryDelays = longArrayOf(0, 1_000, 3_000, 8_000, 20_000)

    suspend fun send(token: String, chatId: String, text: String): Boolean =
        withContext(Dispatchers.IO) {
            if (token.isBlank() || chatId.isBlank()) {
                Log.e(TAG, "not configured — refusing to send")
                return@withContext false
            }
            for ((attempt, wait) in retryDelays.withIndex()) {
                if (wait > 0) delay(wait)
                if (post(token, chatId, text)) return@withContext true
                Log.w(TAG, "send attempt ${attempt + 1} failed")
            }
            false
        }

    /** One-shot, no retry. Used by the "send test alert" button. */
    suspend fun sendOnce(token: String, chatId: String, text: String): Boolean =
        withContext(Dispatchers.IO) { post(token, chatId, text) }

    private fun post(token: String, chatId: String, text: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://api.telegram.org/bot$token/sendMessage")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                connectTimeout = 15_000
                readTimeout = 15_000
                doOutput = true
            }
            val body = JSONObject()
                .put("chat_id", chatId)
                .put("text", text)
                .put("parse_mode", "HTML")
                .put("disable_web_page_preview", true)
                .toString()

            conn.outputStream.use { it.write(body.toByteArray()) }

            val code = conn.responseCode
            if (code != 200) {
                val err = conn.errorStream?.bufferedReader()?.use(BufferedReader::readText)
                Log.e(TAG, "HTTP $code: $err")
            }
            code == 200
        } catch (e: Exception) {
            Log.e(TAG, "post failed", e)
            false
        } finally {
            conn?.disconnect()
        }
    }
}
