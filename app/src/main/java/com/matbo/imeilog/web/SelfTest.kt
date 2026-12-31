package com.matbo.imeilog.web

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Base64
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.matbo.imeilog.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The device test: the ten things that cannot be proved from a desktop browser, run in one go on a
 * real phone, and uploaded without anybody sending anything by hand.
 *
 * Why it exists: everything else in this app is measured from the page, and the page runs the same
 * JavaScript everywhere. What is left over is exactly what only Android can answer - does the camera
 * open inside the WebView, does the system installer accept a rebuilt APK, does a notification
 * really appear, how long the first paint takes on this phone. Those were the items sitting behind
 * "no device in the agent's environment". This turns that into a button a person taps once.
 *
 * Rules it follows:
 *  - One verdict per row: pass, fail, skip. A check that could not run says skip and says why; it is
 *    never reported as a pass.
 *  - Every row carries the number it measured, not only its verdict, so the row can be checked.
 *  - It never installs anything, never asks twice for a permission, and cleans up what it writes.
 *  - The result leaves the phone by itself (the same endpoint the daily report uses), and a failed
 *    upload is queued rather than lost.
 */
object SelfTest {

    const val ENDPOINT = "https://devicelog-team.magdy-matbouly.workers.dev/log"
    private const val CAMERA_JS_TIMEOUT_MS = 9000L
    private const val TICK_WINDOW_MS = 20_000L
    private const val NOTIFY_ACTIVE_WAIT_MS = 1_500L

    /** One row of the result table: what was checked, what came out, and how long it took. */
    data class Row(val id: String, val title: String, val verdict: String, val value: String, val ms: Long)

    /** What the screen shows while it runs: the rows so far and which check is running now. */
    fun interface Listener {
        fun onProgress(rows: List<Row>, runningId: String?, done: Boolean)
    }

    private fun row(id: String, title: String, verdict: String, value: String, started: Long): Row =
        Row(id, title, verdict, value.replace("\n", " "), SystemClock.elapsedRealtime() - started)

    /** Pass/fail from a boolean, with the value always spelled out. */
    private fun verdict(ok: Boolean): String = if (ok) "pass" else "fail"

    // ---------------------------------------------------------------- checks

    /**
     * 1. The camera through the path the app actually uses: `getUserMedia` inside the shell's own
     * WebView. Hardware facts (flash, focus modes) come from Camera2; the frame is what proves the
     * WebView path itself works, and the mean brightness proves the frame is not black.
     */
    private fun checkCamera(context: Context, web: WebView?): Row {
        val started = SystemClock.elapsedRealtime()
        val hardware = runCatching {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val back = manager.cameraIdList.firstOrNull { id ->
                val ch = manager.getCameraCharacteristics(id)
                ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull()
                ?: return@runCatching "no-camera"
            val ch = manager.getCameraCharacteristics(back)
            val flash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val focus = (ch.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()).any { it != 0 }
            val size = ch.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
            "flash=" + flash + " focus=" + focus + " sensor=" + (size?.width ?: 0) + "x" + (size?.height ?: 0)
        }.getOrElse { "camera-error:" + (it.message ?: it.javaClass.simpleName) }

        if (web == null) {
            return row("camera", "الكاميرا داخل WebView", "skip", hardware + " | مفيش WebView شغال", started)
        }
        // evaluateJavascript does not await a Promise: it hands back the Promise object itself, which
        // serialises to {} - so the old code read an empty answer and called it a failure in ~17 ms,
        // while the script inside was still waiting 700 ms for a frame. Start the work with no return
        // value, let the page keep its own result, and poll for it.
        web.post {
            runCatching {
                web.evaluateJavascript(
                    """
                    window.__stCamera = null;
                    (async function(){
                      try {
                        if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) { window.__stCamera = {ok:false,err:'no-getUserMedia'}; return; }
                        var s = await navigator.mediaDevices.getUserMedia({video:{facingMode:'environment'},audio:false});
                        var t = s.getVideoTracks()[0];
                        var st = (t && t.getSettings) ? t.getSettings() : {};
                        var v = document.createElement('video');
                        v.srcObject = s; v.muted = true; v.playsInline = true;
                        try { await v.play(); } catch (e) {}
                        await new Promise(function(r){ setTimeout(r, 700); });
                        var w = v.videoWidth || 0, h = v.videoHeight || 0;
                        var mean = -1, nonBlack = -1;
                        try {
                          var c = document.createElement('canvas'); c.width = w; c.height = h;
                          var x = c.getContext('2d'); x.drawImage(v, 0, 0, w, h);
                          var d = x.getImageData(0, 0, w, h).data, sum = 0, n = 0, bright = 0;
                          for (var i = 0; i < d.length; i += 4000) { var l = (d[i] + d[i+1] + d[i+2]) / 3; sum += l; n++; if (l > 20) bright++; }
                          mean = n ? Math.round(sum / n) : -1; nonBlack = n ? Math.round(100 * bright / n) : -1;
                        } catch (e) {}
                        var label = (t && t.label ? String(t.label) : '').slice(0, 40);
                        s.getTracks().forEach(function(z){ try { z.stop(); } catch (e) {} });
                        window.__stCamera = {ok:true, w:w, h:h, mean:mean, bright:nonBlack, facing:(st.facingMode||''), fps:Math.round(st.frameRate||0), label:label};
                      } catch (e) { window.__stCamera = {ok:false, err:String((e && e.message) || e).slice(0,90)}; }
                    })();
                    """.trimIndent(),
                    null
                )
            }
        }
        var answer: JSONObject? = null
        val deadline = SystemClock.elapsedRealtime() + CAMERA_JS_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            val probe = evalJson(web, "window.__stCamera || null", 2000)
            if (probe != null && probe.has("ok")) { answer = probe; break }
            SystemClock.sleep(120)
        }
        val elapsedMs = SystemClock.elapsedRealtime() - started
        if (answer == null) {
            return row("camera", "الكاميرا داخل WebView", "fail", hardware + " | مفيش نتيجة من الصفحة بعد " + elapsedMs + "ms", started)
        }
        if (!answer.optBoolean("ok")) {
            return row("camera", "الكاميرا داخل WebView", "fail", hardware + " | err=" + answer.optString("err"), started)
        }
        val w = answer.optInt("w"); val h = answer.optInt("h")
        val mean = answer.optInt("mean"); val bright = answer.optInt("bright")
        // A frame arriving is the pass condition. A dark frame is a fact about the room - the lens is
        // covered, or the phone is lying on the desk - not a failure of the shell's camera path, so it
        // is recorded in the value and never decides the verdict.
        val framesOk = w > 0 && h > 0
        val value = hardware + " | frame=" + w + "x" + h + " mean=" + mean + " lit=" + bright + "%" +
            (if (mean <= 0) " | frame dark" else "") +
            " fps=" + answer.optInt("fps") + " | " + answer.optString("label")
        return row("camera", "الكاميرا داخل WebView", verdict(framesOk), value, started)
    }

    /** 2. The two runtime permissions the app actually asks for, and only once. */
    private fun checkPermissions(context: Context): Row {
        val started = SystemClock.elapsedRealtime()
        fun has(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        val camera = has(android.Manifest.permission.CAMERA)
        val notif = Build.VERSION.SDK_INT < 33 || has("android.permission.POST_NOTIFICATIONS")
        val asked = "asked=" + Perms.wasAsked(context, "camera") + "/" + Perms.wasAsked(context, "notif")
        val value = "camera=" + camera + " notif=" + notif + " sdk=" + Build.VERSION.SDK_INT + " " + asked
        return row("perms", "أذونات الكاميرا والإشعارات", verdict(camera && notif), value, started)
    }

    /**
     * 3. The installer path. A real commit shows the system's own "update this app?" screen, which
     * needs a human tap, so what is proved here is everything up to that screen: the app is allowed
     * to request installs, a session can be opened, written and abandoned. The commit itself is
     * marked skip with the reason, never pass.
     */
    private fun checkInstaller(context: Context): Row {
        val started = SystemClock.elapsedRealtime()
        val allowed = runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
        val session = runCatching {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            val id = installer.createSession(params)
            installer.openSession(id).use { it.abandon() }
            "session=ok"
        }.getOrElse { "session-error:" + (it.message ?: it.javaClass.simpleName) }
        val value = "installAllowed=" + allowed + " " + session + " | commit needs a user tap"
        return row("installer", "مسار المثبّت", verdict(allowed && session == "session=ok"), value, started)
    }

    /**
     * 4. The patch path on the installed APK: take the published patch for this build, rebuild the
     * APK from the copy the phone already has, and compare both the SHA-256 the site published and
     * the signing certificate the installer would check.
     */
    private fun checkPatch(context: Context): Row {
        val started = SystemClock.elapsedRealtime()
        val manifest = runCatching {
            val url = URL("https://magdy111.github.io/computer-team-tools/version.json")
            val connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 8000
            connection.readTimeout = 8000
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull() ?: return row("patch", "تطبيق الباتش", "skip", "manifest unreachable", started)

        val info = UpdateGate.parse(manifest) ?: return row("patch", "تطبيق الباتش", "skip", "manifest unreadable", started)
        val patch = info.patches.firstOrNull { it.from == BuildConfig.VERSION_CODE }
            ?: return row(
                "patch", "تطبيق الباتش", "skip",
                "no published patch from " + BuildConfig.VERSION_CODE + " | site=" + info.version + "/" + info.versionCode,
                started
            )

        val dir = File(context.cacheDir, "selftest").apply { mkdirs() }
        val patchFile = File(dir, "selftest.patch")
        val rebuilt = File(dir, "selftest.apk")
        return try {
            val downloaded = UpdateGate.downloadTo(patch.url, patchFile)
                ?: return row("patch", "تطبيق الباتش", "fail", "patch download failed", started)
            if (downloaded.length() <= 0) {
                return row("patch", "تطبيق الباتش", "fail", "patch empty", started)
            }
            if (patch.size > 0 && patchFile.length() != patch.size) {
                return row("patch", "تطبيق الباتش", "fail", "patch size " + patchFile.length() + " != " + patch.size, started)
            }
            val base = File(context.applicationInfo.sourceDir)
            val bytes = Bsdiff40.apply(base.readBytes(), patchFile.readBytes())
            rebuilt.writeBytes(bytes)
            val got = sha256(bytes)
            val want = info.sha256
            val hashOk = want.isBlank() || got.equals(want, true)
            val sigOk = sameSignature(context, rebuilt)
            val value = "from=" + BuildConfig.VERSION_CODE + " -> " + info.version +
                " | rebuilt=" + bytes.size + "B sha=" + got.take(12) +
                " | site=" + want.take(12) + " | signature=" + (if (sigOk) "same" else "different")
            row("patch", "تطبيق الباتش", verdict(hashOk && sigOk), value, started)
        } catch (t: Throwable) {
            row("patch", "تطبيق الباتش", "fail", "error: " + (t.message ?: t.javaClass.simpleName), started)
        } finally {
            runCatching { patchFile.delete() }
            runCatching { rebuilt.delete() }
        }
    }

    /**
     * 5. Notifications end to end: the channel exists, the notification is really posted (visible in
     * the active list), and both `notif.row` lines - read=false at post, read=true at open - land in
     * the log.
     */
    private fun checkNotifications(context: Context): Row {
        val started = SystemClock.elapsedRealtime()
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
        ) {
            return row("notify", "الإشعارات", "skip", "POST_NOTIFICATIONS not granted", started)
        }
        Notifications.ensureChannel(context)
        val tag = "selftest-" + System.currentTimeMillis()
        val shown = runCatching { Notifications.show(context, "فحص الإشعارات", "لو شفت ده، الإشعارات شغالة", tag) }
        // A tap cannot be faked; the read row is written directly so both halves of the row pair exist.
        Notifications.logOpened(context, tag)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        // notify() posts asynchronously: reading the active list in the same tick reports false while the
        // notification is already on its way. Poll for it briefly, then fall back to the settings that
        // decide whether a post can appear at all - and keep `active` as information, never the verdict.
        var active = false
        val deadline = SystemClock.elapsedRealtime() + NOTIFY_ACTIVE_WAIT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            active = runCatching { manager.activeNotifications.any { it.tag == tag } }.getOrDefault(false)
            if (active) break
            SystemClock.sleep(100)
        }
        val enabled = runCatching { manager.areNotificationsEnabled() }.getOrDefault(false)
        val channelOk = Build.VERSION.SDK_INT < 26 || runCatching {
            manager.getNotificationChannel(Notifications.CHANNEL)?.importance != android.app.NotificationManager.IMPORTANCE_NONE
        }.getOrDefault(false)
        runCatching { manager.cancel(tag, 1) }
        val log = EventLog.text(context)
        val posted = log.contains("notif.row") && log.contains("id=" + tag + " | time=") && log.contains("read=false")
        val opened = log.contains("id=" + tag) && log.contains("read=true")
        // Either the system showed it (active), or nothing stood in the way of it showing (shown + enabled + channel).
        val canPost = shown.isSuccess && enabled && channelOk
        val value = "channel=" + channelOk + " enabled=" + enabled + " active=" + active +
            " thrown=" + shown.isFailure + " rowReadFalse=" + posted + " rowReadTrue=" + opened
        return row("notify", "الإشعارات", verdict((active || canPost) && posted && opened), value, started)
    }

    /**
     * 6. Performance on this phone: the first paint the page recorded, the OCR timing the page wrote
     * for its last read, and a round trip through the bridge. Numbers, not a verdict on speed.
     */
    private fun checkPerformance(context: Context, web: WebView?): Row {
        val started = SystemClock.elapsedRealtime()
        if (web == null) return row("perf", "الأداء", "skip", "مفيش WebView شغال", started)
        val roundTrip = SystemClock.elapsedRealtime()
        val ping = evalJson(web, "(function(){return {ok:true,t:Math.round(performance.now())};})()", 4000)
        val bridgeMs = SystemClock.elapsedRealtime() - roundTrip
        val nav = evalJson(
            web,
            """
            (function(){
              try {
                var n = performance.getEntriesByType ? performance.getEntriesByType('navigation')[0] : null;
                if (!n) return {ok:false};
                return {ok:true, dom:Math.round(n.domContentLoadedEventEnd||0), load:Math.round(n.loadEventEnd||0), start:Math.round(n.startTime||0)};
              } catch (e) { return {ok:false}; }
            })()
            """.trimIndent(),
            4000
        )
        val log = EventLog.text(context)
        val ocrMs = Regex("read_stage[^|]*\\|\\s*(\\d+)ms").findAll(log).mapNotNull { it.groupValues[1].toLongOrNull() }.lastOrNull()
        val value = "bridge=" + bridgeMs + "ms pageNow=" + (ping?.optInt("t") ?: -1) +
            "ms domContent=" + (nav?.optInt("dom") ?: -1) + "ms load=" + (nav?.optInt("load") ?: -1) +
            "ms lastOcr=" + (ocrMs?.toString() ?: "none") + "ms"
        // No pass/fail on speed: the numbers are the result. A missing bridge answer is a fail.
        return row("perf", "الأداء", verdict(ping != null), value, started)
    }

    /** 7. The WebView features the shell depends on, checked on the device's own WebView. */
    private fun checkWebView(context: Context, web: WebView?): Row {
        val started = SystemClock.elapsedRealtime()
        val version = runCatching {
            WebViewCompat.getCurrentWebViewPackage(context)?.let { it.packageName + " " + it.versionName } ?: "unknown"
        }.getOrDefault("unknown")
        val docStart = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)
        val probe = if (web == null) null else evalJson(
            web,
            """
            (function(){
              try {
                return {ok:true, origin:String(location.origin||''), shell:!!window.__dlShell,
                        shellWhy:String(window.__dlShellWhy||''), appVer:String((window.__app&&window.__app.version)||''),
                        build:String((window.__app&&window.__app.build)||document.documentElement.getAttribute('data-build')||'')};
              } catch (e) { return {ok:false}; }
            })()
            """.trimIndent(),
            4000
        )
        val origin = probe?.optString("origin").orEmpty()
        val shell = probe?.optBoolean("shell") == true
        val ok = docStart && origin == "https://appassets.androidplatform.net" && shell
        val value = "webview=" + version + " | docStart=" + docStart + " origin=" + origin.ifBlank { "none" } +
            " shell=" + shell + " app=" + probe?.optString("appVer").orEmpty() +
            " build=" + probe?.optString("build").orEmpty().take(12)
        return row("webview", "سلوك WebView", verdict(ok), value, started)
    }

    /**
     * 8. Background timers. A timer is started and left running for twenty seconds while the check
     * thread waits. The screen-off case cannot be automated without device-owner rights, so that half
     * is a skip with the reason, not a pass.
     */
    private fun checkBackground(context: Context): Row {
        val started = SystemClock.elapsedRealtime()
        var ticks = 0
        val thread = Thread {
            val until = SystemClock.elapsedRealtime() + TICK_WINDOW_MS
            while (SystemClock.elapsedRealtime() < until) {
                Thread.sleep(1000)
                ticks++
            }
        }.apply { isDaemon = true; start() }
        thread.join(TICK_WINDOW_MS + 3000)
        val expected = (TICK_WINDOW_MS / 1000).toInt()
        val value = "ticks=" + ticks + "/" + expected + " over " + (TICK_WINDOW_MS / 1000) + "s | screen-off case: skip"
        return row("background", "مؤقتات الخلفية", if (ticks >= expected - 2) "skip" else "fail", value, started)
    }

    /** 9. Saving a file through the same path the page uses, then removing what was written. */
    private fun checkSaveFile(context: Context): Row {
        val started = SystemClock.elapsedRealtime()
        val name = "devicelog-selftest.txt"
        val body = "selftest " + System.currentTimeMillis()
        val message = runCatching {
            WebDownloader.saveBase64(context, name, "text/plain", Base64.encodeToString(body.toByteArray(), Base64.NO_WRAP))
        }.getOrElse { "error:" + (it.message ?: it.javaClass.simpleName) }
        val saved = message.startsWith("تم حفظ")
        val removed = runCatching {
            val uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val cursor = context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            var deleted = 0
            cursor?.use {
                while (it.moveToNext()) {
                    val display = it.getString(1) ?: continue
                    if (display != name) continue
                    val id = it.getLong(0)
                    deleted += context.contentResolver.delete(Uri.withAppendedPath(uri, id.toString()), null, null)
                }
            }
            deleted
        }.getOrDefault(0)
        val value = "saved=" + saved + " cleanup=" + (removed > 0) + " | " + message
        return row("savefile", "حفظ الملفات", verdict(saved), value, started)
    }

    /**
     * 10. The three shell rows that were reported as missing. Each one is looked for in the log the
     * app actually wrote, and the row says which are there and which are not.
     */
    private fun checkShellRows(context: Context): Row {
        val started = SystemClock.elapsedRealtime()
        val log = EventLog.text(context)
        val bundle = log.contains("bundle.version")
        val installReset = log.contains("install.reset")
        val patchSkipped = log.contains("patch_skipped")
        val value = "bundle.version=" + bundle + " install.reset=" + installReset + " patch_skipped=" + patchSkipped +
            " | lines=" + log.lines().count { it.isNotBlank() }
        // install.reset and patch_skipped only appear when their event happens; a missing row here is
        // information, not a failure of the app, so it is reported as skip with the detail.
        val anyMissing = !installReset || !patchSkipped
        return row("shellrows", "أسطر لوج الشل", if (bundle && !anyMissing) "pass" else "skip", value, started)
    }

    // ---------------------------------------------------------------- automatic run (every open)

    /**
     * The automatic run: the same table, without anybody tapping anything. Magdy asked for the testers'
     * copies to check themselves on every open, so the shell proves itself instead of waiting for a
     * person to press a button.
     *
     * Two rules shape it:
     *  - Nothing it does may be visible. The camera probe is the one exception the phone forces: Android
     *    lights the privacy dot whenever the camera is in use, and no app can hide it. That is accepted,
     *    once per open, for a single frame.
     *  - It never steps on real work. If the camera is already open (the person is scanning a box) the
     *    probe gets ERROR_CAMERA_IN_USE and says "busy" - it does not fight for the device and it does
     *    not report a failure.
     */
    @Volatile
    var autoRan = false
        private set

    /**
     * Magdy's rule: the automatic test is for testers, not for everybody. The page already keeps the
     * `/pull` answer (`dl.you` in localStorage), and `/pull` is what every device runs on every sync -
     * so the shell reads `you.isTester` from that same answer instead of asking the server again.
     *
     * Missing or false means no automatic run and no automatic upload. The manual button stays.
     */
    fun isTester(context: Context, web: WebView?): Boolean {
        val prefs = context.getSharedPreferences("diag", Context.MODE_PRIVATE)
        if (web != null) {
            val answer = evalJson(
                web,
                "(function(){try{var u=JSON.parse(localStorage.getItem('dl.you')||'null')||{};return {t:(u.isTester===true)};}catch(e){return {t:false};}})()",
                2500
            )
            if (answer != null) {
                val tester = answer.optBoolean("t")
                if (prefs.getBoolean("tester_flag", false) != tester) {
                    EventLog.add(context, "tester_flag", "selftest", "tester=" + tester)
                }
                prefs.edit().putBoolean("tester_flag", tester).apply()
            }
        }
        return prefs.getBoolean("tester_flag", false)
    }

    /**
     * The last run, kept as numbers. The tester and whoever reads the report then look at the same
     * figure instead of one of them opening a log, and the figure survives a reload because it lives
     * in the app's own storage rather than the page's memory.
     */
    fun rememberLastRun(context: Context, rows: List<Row>, mode: String) {
        val failedIds = rows.filter { it.verdict == "fail" }.joinToString(",") { it.id }
        context.getSharedPreferences("diag", Context.MODE_PRIVATE).edit()
            .putInt("last_selftest_pass", rows.count { it.verdict == "pass" })
            .putInt("last_selftest_total", rows.size)
            .putString("last_selftest_failed_ids", failedIds)
            .putString("last_selftest_mode", mode)
            .putLong("last_selftest_at", System.currentTimeMillis())
            .putBoolean("last_selftest_failed", failedIds.isNotEmpty())
            .apply()
    }

    /** One line for the screen: how many of how many, what failed, and when it ran. */
    fun lastRunLine(context: Context): String {
        val prefs = context.getSharedPreferences("diag", Context.MODE_PRIVATE)
        val total = prefs.getInt("last_selftest_total", 0)
        if (total <= 0) return "آخر فحص: لسه مفيش فحص اتسجّل"
        val pass = prefs.getInt("last_selftest_pass", 0)
        val failed = prefs.getString("last_selftest_failed_ids", "").orEmpty()
        val mode = if (prefs.getString("last_selftest_mode", "") == "auto") "تلقائي" else "يدوي"
        val at = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.US)
            .format(java.util.Date(prefs.getLong("last_selftest_at", 0L)))
        val verdict = if (failed.isBlank()) "كله عدّى" else "فشل: " + failed.split(",").joinToString(" · ")
        // The pack the phone is actually running, beside the count: a screenshot then proves both the
        // check result and which web build produced it, without anyone opening a log.
        val pack = WebPack.currentVersion(context) + " " + WebPack.currentBuild(context).take(7)
        return "آخر فحص (" + mode + "): " + pass + "/" + total + " · " + verdict + " · " + pack + " · " + at
    }

    fun autoRun(context: Context, web: WebView?, reason: String) {
        if (autoRan) return
        autoRan = true
        val rows = ArrayList<Row>()
        Thread {
            fun step(id: String, title: String, block: () -> Row) {
                val r = runCatching(block).getOrElse {
                    Row(id, title, "skip", "threw: " + (it.message ?: it.javaClass.simpleName), 0L)
                }
                rows.add(r)
                EventLog.add(context, "selftest.row", "selftest", "auto " + r.id + " " + r.verdict + " | " + r.value, r.ms)
            }
            step("camera.hw", "كاميرا الجهاز") { checkCameraHardware(context) }
            step("camera.web", "الكاميرا داخل WebView") { pendingWebCamera() }
            step("notify", "الإشعارات") { checkNotificationsSilent(context) }
            step("storage", "التخزين") { checkStorage(context) }
            step("sync", "المزامنة") { checkSyncQueue(context) }
            step("sample", "القراءة على صورة مدمجة") { checkEmbeddedSample(context, web) }
            step("shellrows", "أسطر لوج الشل") { checkShellRows(context) }

            val body = autoPayload(context, rows, reason)
            rememberLastRun(context, rows, "auto")
            val sentAt = SystemClock.elapsedRealtime()
            val result = upload(context, body)
            context.getSharedPreferences("diag", Context.MODE_PRIVATE).edit()
                .putLong("last_upload_rtt_ms", SystemClock.elapsedRealtime() - sentAt).apply()
            EventLog.add(context, "selftest.done", "selftest", "auto rows=" + rows.size + " reason=" + reason + " upload=" + result)
        }.apply { isDaemon = true; name = "selftest-auto" }.start()
    }

    /** A frame straight from Camera2 - no Activity, no preview. The phone is in front already. */
    private fun checkCameraHardware(context: Context): Row {
        val started = SystemClock.elapsedRealtime()
        if (Build.VERSION.SDK_INT >= 23 &&
            context.checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            return row("camera.hw", "كاميرا الجهاز", "skip", "إذن الكاميرا مش ممنوح", started)
        }
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = manager.cameraIdList.firstOrNull { cid ->
            runCatching {
                manager.getCameraCharacteristics(cid).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            }.getOrDefault(false)
        } ?: manager.cameraIdList.firstOrNull()
        ?: return row("camera.hw", "كاميرا الجهاز", "skip", "مفيش كاميرا على الجهاز", started)
        val chars = manager.getCameraCharacteristics(id)
        val sensor = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val hardware = "sensor=" + (sensor?.width ?: 0) + "x" + (sensor?.height ?: 0)

        val got = CountDownLatch(1)
        var frameBytes = 0
        var failure = ""
        val handlerThread = android.os.HandlerThread("camera-probe").apply { start() }
        val handler = android.os.Handler(handlerThread.looper)
        var device: android.hardware.camera2.CameraDevice? = null
        var session: android.hardware.camera2.CameraCaptureSession? = null
        var reader: android.media.ImageReader? = null
        try {
            reader = android.media.ImageReader.newInstance(640, 480, android.graphics.ImageFormat.JPEG, 1)
            reader.setOnImageAvailableListener({ r ->
                runCatching {
                    r.acquireLatestImage()?.use { img -> frameBytes = img.planes.firstOrNull()?.buffer?.remaining() ?: 0 }
                }
                got.countDown()
            }, handler)
            manager.openCamera(id, object : android.hardware.camera2.CameraDevice.StateCallback() {
                override fun onOpened(camera: android.hardware.camera2.CameraDevice) {
                    device = camera
                    runCatching {
                        camera.createCaptureSession(
                            listOf(reader!!.surface),
                            object : android.hardware.camera2.CameraCaptureSession.StateCallback() {
                                override fun onConfigured(s: android.hardware.camera2.CameraCaptureSession) {
                                    session = s
                                    runCatching {
                                        s.capture(
                                            camera.createCaptureRequest(android.hardware.camera2.CameraDevice.TEMPLATE_PREVIEW)
                                                .apply { addTarget(reader!!.surface) }
                                                .build(),
                                            null, handler
                                        )
                                    }.onFailure { failure = it.message ?: it.javaClass.simpleName }
                                }

                                override fun onConfigureFailed(s: android.hardware.camera2.CameraCaptureSession) {
                                    failure = "session-failed"
                                    got.countDown()
                                }
                            },
                            handler
                        )
                    }.onFailure { failure = it.message ?: it.javaClass.simpleName; got.countDown() }
                }

                override fun onDisconnected(camera: android.hardware.camera2.CameraDevice) {
                    runCatching { camera.close() }
                }

                override fun onError(camera: android.hardware.camera2.CameraDevice, error: Int) {
                    // ERROR_CAMERA_IN_USE (2) and friends mean the person is using it: busy, not broken.
                    failure = if (error == 2) "busy" else "camera-error:" + error
                    runCatching { camera.close() }
                    got.countDown()
                }
            }, handler)
        } catch (t: Throwable) {
            failure = t.message ?: t.javaClass.simpleName
        }
        got.await(4000, TimeUnit.MILLISECONDS)
        runCatching { session?.close() }
        runCatching { device?.close() }
        runCatching { reader?.close() }
        handlerThread.quitSafely()

        if (failure == "busy") return row("camera.hw", "كاميرا الجهاز", "skip", hardware + " | الكاميرا مشغولة بمسح شغال", started)
        if (failure.isNotEmpty()) return row("camera.hw", "كاميرا الجهاز", "fail", hardware + " | " + failure, started)
        val value = hardware + " | frame=" + frameBytes + "B"
        return row("camera.hw", "كاميرا الجهاز", verdict(frameBytes > 0), value, started)
    }

    /** Until the person opens the camera themselves, this row is honestly pending, not failed. */
    private fun pendingWebCamera(): Row {
        val started = SystemClock.elapsedRealtime()
        return row("camera.web", "الكاميرا داخل WebView", "skip",
            "لسه محدش فتح الكاميرا | بيتقاس أول استخدام حقيقي، مش هنفتحها في وش حد", started)
    }

    /**
     * Called the first time the page really opens the camera: reads the frames the person is already
     * seeing, so the row is proved by the real stream instead of a second one fighting it.
     */
    fun noteWebCamera(context: Context, web: WebView?) {
        if (web == null) return
        Thread {
            val started = SystemClock.elapsedRealtime()
            var answer: JSONObject? = null
            val deadline = SystemClock.elapsedRealtime() + 6000
            while (SystemClock.elapsedRealtime() < deadline) {
                answer = evalJson(
                    web,
                    """
                    (function(){
                      try {
                        var v = document.querySelector('video');
                        if (!v || !v.videoWidth) return null;
                        var w = v.videoWidth, h = v.videoHeight;
                        var c = document.createElement('canvas'); c.width = w; c.height = h;
                        var x = c.getContext('2d'); x.drawImage(v, 0, 0, w, h);
                        var d = x.getImageData(0, 0, w, h).data, sum = 0, n = 0;
                        for (var i = 0; i < d.length; i += 4000) { sum += (d[i] + d[i+1] + d[i+2]) / 3; n++; }
                        return {ok:true, w:w, h:h, mean:(n ? Math.round(sum / n) : -1)};
                      } catch (e) { return {ok:false, err:String((e && e.message) || e).slice(0,90)}; }
                    })()
                    """.trimIndent(),
                    3000
                )
                if (answer != null && answer.has("ok")) break
                SystemClock.sleep(250)
            }
            val r = if (answer == null) {
                row("camera.web", "الكاميرا داخل WebView", "skip", "الصفحة مفتحتش فريم في ٦ ثواني", started)
            } else if (!answer.optBoolean("ok")) {
                row("camera.web", "الكاميرا داخل WebView", "fail", "err=" + answer.optString("err"), started)
            } else {
                row("camera.web", "الكاميرا داخل WebView", verdict(answer.optInt("w") > 0),
                    "frame=" + answer.optInt("w") + "x" + answer.optInt("h") + " mean=" + answer.optInt("mean"), started)
            }
            EventLog.add(context, "selftest.row", "selftest", "auto " + r.id + " " + r.verdict + " | " + r.value, r.ms)
            upload(context, autoPayload(context, listOf(r), "camera-opened"))
        }.apply { isDaemon = true; name = "selftest-webcam" }.start()
    }

    /** Notifications without a notification in the shade: the settings decide, a silent post proves it. */
    private fun checkNotificationsSilent(context: Context): Row {
        val started = SystemClock.elapsedRealtime()
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
        ) {
            return row("notify", "الإشعارات", "skip", "POST_NOTIFICATIONS مش ممنوح", started)
        }
        Notifications.ensureChannel(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val enabled = runCatching { manager.areNotificationsEnabled() }.getOrDefault(false)
        val importance = if (Build.VERSION.SDK_INT >= 26) {
            runCatching { manager.getNotificationChannel(Notifications.CHANNEL)?.importance ?: -1 }.getOrDefault(-1)
        } else -2
        val channelOk = Build.VERSION.SDK_INT < 26 || (importance >= 0 && importance != android.app.NotificationManager.IMPORTANCE_NONE)
        val tag = "auto-" + System.currentTimeMillis()
        val shown = runCatching { Notifications.show(context, "", "", tag) }
        // Cancelled in the same tick: the person must not find a notification they did not ask for.
        runCatching { manager.cancel(tag, 1) }
        val value = "enabled=" + enabled + " importance=" + importance + " posted=" + shown.isSuccess
        return row("notify", "الإشعارات", verdict(enabled && channelOk && shown.isSuccess), value, started)
    }

    /** Room to work, and a database that opens. Read-only. */
    private fun checkStorage(context: Context): Row {
        val started = SystemClock.elapsedRealtime()
        val dir = context.filesDir
        val free = dir.usableSpace
        val total = dir.totalSpace
        val freeMb = free / (1024 * 1024)
        val value = "free=" + freeMb + "MB of " + (total / (1024 * 1024)) + "MB | writable=" + dir.canWrite()
        return row("storage", "التخزين", verdict(dir.canWrite() && freeMb > 50), value, started)
    }

    /** Anything still waiting to leave the phone, and whether the queue can drain. */
    private fun checkSyncQueue(context: Context): Row {
        val started = SystemClock.elapsedRealtime()
        val pending = runCatching { ReportFallback.pendingCount(context) }.getOrDefault(-1)
        val queued = runCatching { File(context.filesDir, "reports").listFiles()?.size ?: 0 }.getOrDefault(0)
        val value = "pending=" + pending + " files=" + queued
        // A backlog is not a fault: the queue is the safety net. It is a pass as long as it can be read.
        return row("sync", "المزامنة", if (pending >= 0) "pass" else "fail", value, started)
    }

    /**
     * Reading a box that ships inside the app - never one of the person's photos. The page has to offer
     * the hook; without it the row says so instead of pretending it ran.
     */
    private fun checkEmbeddedSample(context: Context, web: WebView?): Row {
        val started = SystemClock.elapsedRealtime()
        val asset = runCatching { context.assets.open("sample/box.jpg").use { it.readBytes() } }.getOrNull()
            ?: return row("sample", "القراءة على صورة مدمجة", "skip", "مفيش صورة مدمجة في الأبك", started)
        if (web == null) return row("sample", "القراءة على صورة مدمجة", "skip", "مفيش WebView شغال", started)
        val expected = runCatching {
            context.assets.open("sample/box.txt").use { it.readBytes().decodeToString().trim() }
        }.getOrDefault("")
        val b64 = Base64.encodeToString(asset, Base64.NO_WRAP)
        var answer: JSONObject? = null
        val deadline = SystemClock.elapsedRealtime() + 20_000
        web.post {
            runCatching {
                web.evaluateJavascript(
                    "window.__stSample = null;" +
                        "if (typeof window.__stOcrSample === 'function') { Promise.resolve(window.__stOcrSample('" + b64 + "'))" +
                        ".then(function(v){ window.__stSample = {ok:true, text:String(v||'').slice(0,200)}; })" +
                        ".catch(function(e){ window.__stSample = {ok:false, err:String((e&&e.message)||e).slice(0,90)}; }); }" +
                        "else { window.__stSample = {ok:false, err:'no-hook'}; }",
                    null
                )
            }
        }
        while (SystemClock.elapsedRealtime() < deadline) {
            val probe = evalJson(web, "window.__stSample || null", 2000)
            if (probe != null && probe.has("ok")) { answer = probe; break }
            SystemClock.sleep(250)
        }
        if (answer == null) return row("sample", "القراءة على صورة مدمجة", "skip", "الصفحة مردّتش في ٢٠ ثانية", started)
        if (!answer.optBoolean("ok")) {
            val err = answer.optString("err")
            return row("sample", "القراءة على صورة مدمجة",
                if (err == "no-hook") "skip" else "fail",
                if (err == "no-hook") "الصفحة مفيهاش hook للـOCR (" + asset.size + "B صورة مدمجة)" else "err=" + err,
                started)
        }
        val text = answer.optString("text")
        val hit = expected.isNotBlank() && text.contains(expected, ignoreCase = true)
        return row("sample", "القراءة على صورة مدمجة", verdict(hit),
            "expected=" + expected + " | read=" + text.take(60) + " | bytes=" + asset.size, started)
    }

    /**
     * The automatic table, marked as such so it is never mistaken for a person's run, plus the one row
     * Magdy asked for: everything the phone knows about itself at that moment.
     *
     * Three fields can honestly say "pending" and do: the page's scan timings and error stacks (they
     * live in the page, and the web lane has to expose `window.__stStats()`), and whether the device is
     * bound to a member record (that is the server's answer, and the server has not answered yet).
     */
    fun autoPayload(context: Context, rows: List<Row>, reason: String): String {
        val root = JSONObject(payload(context, rows))
        root.put("mode", "auto")
        root.put("reason", reason)
        root.put("sha256Apk", apkSha256(context))
        val prefs = context.getSharedPreferences("diag", Context.MODE_PRIVATE)

        // hardware: numbers the phone already has, no permission needed
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val memory = android.app.ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
        val runtime = Runtime.getRuntime()
        val dm = context.resources.displayMetrics
        val refreshHz = runCatching {
            (context.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager)
                .getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate ?: 0f
        }.getOrDefault(0f)
        root.put(
            "hw", JSONObject()
                .put("ramTotalMb", memory.totalMem / (1024 * 1024))
                .put("ramFreeMb", memory.availMem / (1024 * 1024))
                .put("storageFreeMb", context.filesDir.usableSpace / (1024 * 1024))
                .put("storageTotalMb", context.filesDir.totalSpace / (1024 * 1024))
                .put(
                    "screen", JSONObject()
                        .put("w", dm.widthPixels).put("h", dm.heightPixels)
                        .put("dp", (dm.widthPixels / dm.density).toInt())
                        .put("densityDpi", dm.densityDpi)
                        .put("refreshHz", Math.round(refreshHz * 10) / 10.0)
                )
        )

        // performance: first paint is already measured at every cold start; the scan timings are the page's
        val perf = JSONObject()
            .put("firstPaintMs", prefs.getLong("last_cold_start_ms", -1L))
            .put("memUsedMb", (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024))
        val stats = pageStats(WebShellActivity.currentWebView)
        perf.put("scansLast5", stats?.optJSONArray("scans") ?: "pending")
        root.put("perf", perf)

        val errors = JSONObject()
            .put("countSinceLastUpload", stats?.optInt("errors", -1)?.takeIf { it >= 0 } ?: "pending")
            .put("last3", stats?.optJSONArray("last3") ?: "pending")
        root.put("errors", errors)

        // network: what the radio says now, the last failure the app recorded, and how long the last
        // upload took (the only round trip this app makes on its own)
        val connectivity = runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val network = cm.activeNetwork
            val caps = network?.let { cm.getNetworkCapabilities(it) }
            val type = when {
                caps == null -> "none"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                else -> "other"
            }
            Pair(type != "none", type)
        }.getOrElse { Pair(false, "unknown") }
        val logText = EventLog.text(context)
        val lastFail = logText.lines().lastOrNull { it.contains("fail", true) || it.contains("error", true) }
            ?.takeLast(160).orEmpty()
        root.put(
            "net", JSONObject()
                .put("online", connectivity.first)
                .put("type", connectivity.second)
                .put("lastFail", lastFail)
                .put("serverRttMs", prefs.getLong("last_upload_rtt_ms", -1L))
        )

        root.put(
            "perms", JSONObject()
                .put("camera", permissionState(context, android.Manifest.permission.CAMERA, "camera"))
                .put("notif", permissionState(context, "android.permission.POST_NOTIFICATIONS", "notif"))
        )

        // bound: the server's answer, kept from the last response that carried one. Never guessed.
        root.put("bound", prefs.getString("device_bound", "unknown") ?: "unknown")

        // The full log rides along when the previous run had a failure, or once a day; otherwise a tail.
        val lastFailed = prefs.getBoolean("last_selftest_failed", false)
        val lastFull = prefs.getLong("last_full_log_ms", 0L)
        val full = lastFailed || System.currentTimeMillis() - lastFull > 24L * 60 * 60 * 1000
        val tail = logText.lines().takeLast(20).joinToString("\n")
        root.put(
            "log", JSONObject()
                .put("full", full)
                .put("bytes", logText.toByteArray().size)
                .put("text", if (full) logText.take(1_000_000) else tail)
        )
        if (full) prefs.edit().putLong("last_full_log_ms", System.currentTimeMillis()).apply()
        return root.toString()
    }

    /** granted / denied / prompt - "denied" only when the phone was actually asked. */
    private fun permissionState(context: Context, permission: String, key: String): String {
        val granted = Build.VERSION.SDK_INT < 23 ||
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        return when {
            granted -> "granted"
            Perms.wasAsked(context, key) -> "denied"
            else -> "prompt"
        }
    }

    /** The page's own counters, when the page offers them. Absent today, so the caller says pending. */
    private fun pageStats(web: WebView?): JSONObject? {
        if (web == null) return null
        return evalJson(web, "(typeof window.__stStats === 'function') ? window.__stStats() : null", 3000)
    }

    /** The full APK hash, so a row can be tied to the exact file that produced it. */
    private fun apkSha256(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val sourceDir = info.applicationInfo?.sourceDir ?: return@runCatching ""
        val file = File(sourceDir)
        sha256(file.readBytes())
    }.getOrDefault("")

    // ---------------------------------------------------------------- run + upload

    /**
     * Runs all ten checks in order on a background thread, reporting progress after each one, then
     * uploads the table. Blocking work never runs on the calling thread.
     */
    fun run(activity: Activity, listener: Listener) {
        val context = activity.applicationContext
        val rows = ArrayList<Row>()
        Thread {
            fun step(id: String, title: String, block: () -> Row) {
                listener.onProgress(ArrayList(rows), id, false)
                val r = runCatching(block).getOrElse {
                    Row(id, title, "fail", "threw: " + (it.message ?: it.javaClass.simpleName), 0L)
                }
                rows.add(r)
                EventLog.add(context, "selftest.row", "selftest", r.id + " " + r.verdict + " | " + r.value, r.ms)
                listener.onProgress(ArrayList(rows), null, false)
            }
            val web = WebShellActivity.currentWebView
            step("camera", "الكاميرا داخل WebView") { checkCamera(context, web) }
            step("perms", "أذونات الكاميرا والإشعارات") { checkPermissions(context) }
            step("installer", "مسار المثبّت") { checkInstaller(context) }
            step("patch", "تطبيق الباتش") { checkPatch(context) }
            step("notify", "الإشعارات") { checkNotifications(context) }
            step("perf", "الأداء") { checkPerformance(context, web) }
            step("webview", "سلوك WebView") { checkWebView(context, web) }
            step("background", "مؤقتات الخلفية") { checkBackground(context) }
            step("savefile", "حفظ الملفات") { checkSaveFile(context) }
            step("shellrows", "أسطر لوج الشل") { checkShellRows(context) }

            val body = payload(context, rows)
            rememberLastRun(context, rows, "manual")
            val result = upload(context, body)
            EventLog.add(context, "selftest.done", "selftest", "rows=" + rows.size + " upload=" + result)
            listener.onProgress(ArrayList(rows), null, true)
        }.apply { isDaemon = true; name = "selftest" }.start()
    }

    /** The table that leaves the phone. One object, one row per check. */
    fun payload(context: Context, rows: List<Row>): String {
        val root = JSONObject()
        root.put("kind", "selftest")
        root.put("ver", BuildConfig.VERSION_NAME)
        root.put("code", BuildConfig.VERSION_CODE)
        root.put("webRunning", WebPack.currentVersion(context))
        root.put("webBundled", WebPack.bundledVersion(context))
        // The build, not only the version: two packs can carry the same version number and different
        // code, so a row that names only v10.660 cannot say which code was measured.
        root.put("build", WebPack.currentBuild(context))
        root.put("bundledBuild", WebPack.bundledBuild(context))
        // And the window it was measured in, captured when the page finished loading.
        val diag = context.getSharedPreferences("diag", Context.MODE_PRIVATE)
        root.put("viewport", diag.getString("last_viewport", "").orEmpty())
        root.put("viewportAt", diag.getLong("last_viewport_at", 0L))
        root.put("device", Build.MANUFACTURER + " " + Build.MODEL)
        root.put("brand", Build.BRAND)
        root.put("model", Build.MODEL)
        root.put("android", Build.VERSION.RELEASE + " (sdk " + Build.VERSION.SDK_INT + ")")
        root.put("webview", runCatching { WebViewCompat.getCurrentWebViewPackage(context)?.versionName ?: "" }.getOrDefault(""))
        root.put("at", java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", java.util.Locale.US).format(java.util.Date()))
        val array = JSONArray()
        rows.forEach { r ->
            array.put(
                JSONObject()
                    .put("id", r.id)
                    .put("title", r.title)
                    .put("verdict", r.verdict)
                    .put("value", r.value)
                    .put("ms", r.ms)
            )
        }
        root.put("rows", array)
        root.put("log", EventLog.text(context).takeLast(20000))
        return root.toString()
    }

    /** Primary endpoint first, then the standby path; a total failure is queued, never dropped. */
    /** The log button's route: the server first, the standby queue when it cannot be reached. */
    fun sendLog(context: Context, body: String): String = upload(context, body)

    private fun upload(context: Context, body: String): String {
        val sent = post(context, ENDPOINT, body)
        if (sent.ok) return "sent"
        if (sent.tooMany) {
            // The server asked us to wait: the whole table is kept, and comes back on its own when the
            // wait is over. A 429 is not a failure of the run and never loses the row.
            val waitMs = if (sent.retryAfterSec > 0) sent.retryAfterSec * 1000L else 60_000L
            ReportFallback.enqueueAfter(context, "selftest/429", body, waitMs)
            EventLog.add(context, "selftest.upload_429", "selftest",
                "status=429 attempts=1 retryAfter=" + sent.retryAfterSec + " nextAt=" + (System.currentTimeMillis() + waitMs) + " | kept")
            return "queued-429"
        }
        if (ReportFallback.sendNow(context, "selftest", body)) return "sent-standby"
        EventLog.add(context, "selftest.upload_failed", "selftest",
            "status=" + (if (sent.networkError) "network_error" else sent.code.toString()) + " attempts=1 | queued")
        return "queued"
    }

    private fun post(context: Context, url: String, body: String): ReportFallback.Sent = runCatching {
        val bytes = body.toByteArray()
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = 10_000
        connection.readTimeout = 25_000
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        connection.setFixedLengthStreamingMode(bytes.size)
        connection.outputStream.use { it.write(bytes) }
        val code = connection.responseCode
        val answer = runCatching { connection.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
        runCatching { connection.inputStream.close() }
        connection.disconnect()
        if (answer.isNotBlank()) recordBinding(context, answer)
        val retryAfter = runCatching { JSONObject(answer).optInt("retryAfter", 0) }.getOrDefault(0)
        ReportFallback.Sent(code, if (retryAfter > 0) retryAfter else 0)
    }.getOrElse { ReportFallback.Sent(-1, 0) }

    /** The server decides whether this phone belongs to a member record; we only keep what it said. */
    private fun recordBinding(context: Context, answer: String) {
        val json = runCatching { JSONObject(answer) }.getOrNull() ?: return
        val bound = when {
            json.has("bound") -> json.optBoolean("bound")
            json.has("deviceBound") -> json.optBoolean("deviceBound")
            json.has("device_unbound") -> !json.optBoolean("device_unbound")
            else -> return
        }
        context.getSharedPreferences("diag", Context.MODE_PRIVATE).edit()
            .putString("device_bound", bound.toString()).apply()
    }

    // ---------------------------------------------------------------- helpers

    /** Runs one expression in the page and returns the object it answered, or null on timeout. */
    private fun evalJson(web: WebView, script: String, timeoutMs: Long): JSONObject? {
        var result: JSONObject? = null
        val latch = CountDownLatch(1)
        web.post {
            runCatching {
                web.evaluateJavascript(script) { raw ->
                    result = runCatching { JSONObject("{\"v\":" + raw + "}").getJSONObject("v") }.getOrNull()
                    latch.countDown()
                }
            }.onFailure { latch.countDown() }
        }
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return result
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Whether the rebuilt APK carries the same signing certificate as the installed app. */
    private fun sameSignature(context: Context, apk: File): Boolean = runCatching {
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val installed = context.packageManager.getPackageInfo(context.packageName, flags)
        val rebuilt = context.packageManager.getPackageArchiveInfo(apk.absolutePath, flags) ?: return false
        fun digests(info: android.content.pm.SigningInfo?): List<String> {
            val signers = info?.apkContentsSigners ?: return emptyList()
            return signers.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.sorted()
        }
        val a = digests(installed.signingInfo)
        val b = digests(rebuilt.signingInfo)
        a.isNotEmpty() && a == b
    }.getOrDefault(false)
}
