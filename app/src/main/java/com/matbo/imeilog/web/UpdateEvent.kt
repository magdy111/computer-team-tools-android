package com.matbo.imeilog.web

import android.content.Context
import com.matbo.imeilog.BuildConfig
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * The one report that says which build a phone is actually running.
 *
 * The server had seven registered devices and zero update events: every report carried a version, but nothing
 * ever said "this device moved from X to Y". So "the update reaches the phone the moment it opens" was a claim
 * nobody could check. This sends one event at startup whenever the app version or the web pack version differs
 * from the last one this phone reported, with both sides in the row.
 *
 * Rules:
 *  - Once per change. The stored pair is written before the send is attempted, so a phone that is offline does
 *    not re-report the same change on every open; the failure is visible in the log instead.
 *  - Every payload carries `ver`, `platform` and `assetsVersion`, so the row stands on its own.
 *  - A first run is reported too, with `from=none`: otherwise the first device to ever report looks like it has
 *    no history rather than like it just started.
 */
object UpdateEvent {

    const val ENDPOINT = "https://devicelog-team.magdy-matbouly.workers.dev/log"
    private const val PREFS = "update_events"
    private const val KEY_VER = "last_ver"
    private const val KEY_ASSETS = "last_assets"

    /** What a phone is running right now: the APK's name and the web pack it loaded. */
    fun current(context: Context): Pair<String, String> =
        BuildConfig.VERSION_NAME to runCatching { WebPack.currentVersion(context) }.getOrDefault("")

    /**
     * Compares this run with the last one this phone reported and sends one event when something moved.
     * Returns what happened, in one word, so the caller can put it in the event log.
     */
    fun reportIfChanged(context: Context, post: (String) -> Boolean = { body -> post(ENDPOINT, body) }): String {
        val (ver, assets) = current(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastVer = prefs.getString(KEY_VER, null)
        val lastAssets = prefs.getString(KEY_ASSETS, null)
        if (lastVer == ver && lastAssets == assets) {
            // Nothing moved, but an earlier send may never have gone out: finish it now.
            flushPending(context, post)
            return "unchanged"
        }

        // Written first: a phone with no network must not repeat the same change on every open.
        prefs.edit().putString(KEY_VER, ver).putString(KEY_ASSETS, assets).apply()

        val payload = JSONObject()
            .put("kind", "update")
            .put("ver", ver)
            .put("platform", "android " + android.os.Build.VERSION.RELEASE)
            .put("assetsVersion", assets)
            .put("fromVer", lastVer ?: "none")
            .put("fromAssets", lastAssets ?: "none")
            .put("device", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
            .put("sdk", android.os.Build.VERSION.SDK_INT)
            .put("at", java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", java.util.Locale.US).format(java.util.Date()))
            .toString()

        // The row is written BEFORE the network, because the first open on a phone can be five seconds long:
        // a row that waits for a slow POST never appears at all, and then the change is invisible for good.
        EventLog.add(
            context, "update.row", "shell",
            "from=" + (lastVer ?: "none") + "/" + (lastAssets ?: "none") + " | to=" + ver + "/" + assets
        )
        // Kept on disk until the server takes it, so a send cut short by the app closing is not lost.
        runCatching { pendingFile(context).writeText(payload) }

        val sent = runCatching { post(payload) }.getOrDefault(false)
        if (sent) runCatching { pendingFile(context).delete() }
        EventLog.add(context, "update.sent", "shell", "sent=" + sent + " | to=" + ver + "/" + assets)
        return if (sent) "sent" else "queued"
    }

    /** Sends an update row that a previous open could not finish. Called on every start. */
    fun flushPending(context: Context, post: (String) -> Boolean = { body -> post(ENDPOINT, body) }): String {
        val file = pendingFile(context)
        if (!file.isFile) return "none"
        val body = runCatching { file.readText() }.getOrNull() ?: return "none"
        if (body.isBlank()) { runCatching { file.delete() }; return "none" }
        val sent = runCatching { post(body) }.getOrDefault(false)
        if (sent) {
            runCatching { file.delete() }
            EventLog.add(context, "update.sent", "shell", "sent=true | retried")
            return "sent"
        }
        return "queued"
    }

    private fun pendingFile(context: Context) = java.io.File(context.filesDir, "update_pending.json")

    private fun post(url: String, body: String): Boolean = runCatching {
        val bytes = body.toByteArray()
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = 10_000
        connection.readTimeout = 20_000
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        connection.setFixedLengthStreamingMode(bytes.size)
        connection.outputStream.use { it.write(bytes) }
        val code = connection.responseCode
        runCatching { connection.inputStream.close() }
        connection.disconnect()
        code in 200..299
    }.getOrDefault(false)
}
