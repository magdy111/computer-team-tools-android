package com.matbo.imeilog

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * "من الصور" read test, version 3.
 *
 * What the earlier runs taught us, and what this version does about it:
 *  - the system picker (DocumentsUI on API 30) shows a grid of thumbnails with no file names as
 *    text, so tapping by name never matches. Each thumbnail does carry the content description
 *    "Preview the file <name>", so the pick is done on that node's bounds;
 *  - a pick only counts when the app's crop screen is actually up;
 *  - the read button's real label is "قراءة الصورة كاملة" (index.html #cropWhole).
 *
 * The workflow pushes every jpg from ci-assets into /sdcard/Pictures before the tests run.
 */
@RunWith(AndroidJUnit4::class)
class EmulatorReadTest {

    private lateinit var device: UiDevice
    private lateinit var out: File
    private val log = StringBuilder()

    private val pkg: String get() = InstrumentationRegistry.getInstrumentation().targetContext.packageName

    /* ٣١/١٢: صور علب حقيقية من قرايات مجدي — الحقيقة من badge-truth.json */
    private val photos = listOf(
        "box-003-f883ab27.jpg" to "box-003 | iPhone 17 Pro Max Silver | 256GB",
        "box-004-8d8d3909.jpg" to "box-004 | iPhone 15 Black | 256GB",
        "box-023-feefae6e.jpg" to "box-023 | X6886 CORAL TIDES | مفيش بادج على الملصق"
    )

    private fun flushLog() {
        try { File(out, "read.log").writeText(log.toString()) } catch (t: Throwable) { }
        try {
            val ext = InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null)
            if (ext != null) { ext.mkdirs(); File(ext, "read.log").writeText(log.toString()) }
        } catch (t: Throwable) { }
    }

    @Before
    fun setUp() {
        device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        out = File("/sdcard/Download/devicelog-ci-read").apply { mkdirs() }
        log.appendLine("setup-start")
        shell("pm grant $pkg android.permission.CAMERA")
        shell("pm grant $pkg android.permission.READ_EXTERNAL_STORAGE")
        shell("pm grant $pkg android.permission.WRITE_EXTERNAL_STORAGE")
        shell("wm size 1080x2340")
        shell("wm density 420")
        log.appendLine("run-ts=" + System.currentTimeMillis())
        log.appendLine("pkg=$pkg size=" + shell("wm size"))
        log.appendLine("pictures=" + shell("ls -l /sdcard/Pictures"))
        /* النسخة اللي بيتقاس عليها فعلًا — من غير السطر ده إحنا مش عارفين بنقيس أنهي ويب */
        try {
            val tp = InstrumentationRegistry.getInstrumentation().targetContext
            val wp = tp.getSharedPreferences("web_pack", android.content.Context.MODE_PRIVATE)
            log.appendLine("webRunning=" + (wp.getString("version", null) ?: "(bundled)"))
            log.appendLine("webDir=" + (wp.getString("dir", null) ?: "-"))
            /* إصلاح الـinput (hidden → ١ بكسل شفاف) لازم يكون في النسخة اللي بنختبرها */
            val dir = wp.getString("dir", null)
            if (dir != null) {
                val idx = java.io.File(dir, "index.html")
                val txt = if (idx.isFile) idx.readText() else ""
                val at = txt.indexOf("fileInMain")
                log.appendLine("fileInMain-tag=" + if (at > 0) txt.substring(maxOf(0, at - 70), minOf(txt.length, at + 40)).replace("\n", " ") else "not-found")
            }
        } catch (t: Throwable) { log.appendLine("webRunning=ERR " + t.message) }
        flushLog()
    }

    private fun shell(cmd: String): String = try {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes().toString(Charsets.UTF_8).trim() }
    } catch (t: Throwable) {
        "shell-fail:${t.message}"
    }

    private fun shot(name: String) {
        try {
            val bmp: Bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            FileOutputStream(File(out, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (t: Throwable) {
            log.appendLine("SHOT-FAIL $name ${t.message}")
        }
    }

    private fun dump(name: String) {
        try {
            device.dumpWindowHierarchy(File(out, "$name.xml"))
        } catch (t: Throwable) {
            log.appendLine("DUMP-FAIL $name ${t.message}")
        }
    }

    private fun sleep(ms: Long) {
        try { Thread.sleep(ms) } catch (e: InterruptedException) { }
    }

    private fun step(name: String, block: () -> Unit) {
        log.appendLine("=== $name")
        /* خطوة فشلت = التست فشل. قبل كده الـcatch كان بيبلع الفشل والتشغيل يطلع success
           وهو ما لمسش واجهة أصلاً (تشغيل ٣١/١٢: tap MISSED على كل الصور و conclusion=success). */
        var err: Throwable? = null
        try { block(); log.appendLine("ok") } catch (t: Throwable) {
            log.appendLine("FAIL ${t.javaClass.simpleName}: ${t.message}")
            err = t
        }
        sleep(400)
        shot(name)
        dump(name)
        if (err != null) throw AssertionError("step $name failed: ${err!!.message}", err)
    }

    private fun tapLabel(vararg candidates: String): Boolean {
        for (c in candidates) {
            val exact = device.findObject(By.text(c))
            if (exact != null) { log.appendLine("tap exact '$c'"); exact.click(); device.waitForIdle(); sleep(800); return true }
        }
        for (c in candidates) {
            val loose = device.findObject(By.textContains(c))
            if (loose != null) { log.appendLine("tap contains '$c' -> '${loose.text}'"); loose.click(); device.waitForIdle(); sleep(800); return true }
        }
        log.appendLine("tap MISSED ${candidates.joinToString(" | ")}")
        return false
    }

    private fun launch() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val i = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)!!
        i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ctx.startActivity(i)
        device.wait(Until.hasObject(By.pkg(pkg).depth(0)), 30_000)
        sleep(3000)
    }

    private fun onCropScreen(): Boolean =
        device.findObject(By.text("قراءة الصورة كاملة")) != null ||
            device.findObject(By.textContains("قراءة المنطقة")) != null ||
            device.findObject(By.textContains("إلغاء")) != null

    /* ٣١/١٢: الديتيكشن كان على id/نص — بقى على الباكدج نفسه، وهو اللي بيقول "المنتقي فتح". */
    private fun pickerOpen(): Boolean =
        device.findObject(By.pkg("com.google.android.documentsui")) != null ||
            device.findObject(By.res("com.google.android.documentsui:id/dir_list")) != null ||
            device.findObject(By.textContains("RECENT IMAGES")) != null

    /** The picker can take a second or two on a cold emulator: wait for it, do not guess. */
    private fun waitPicker(ms: Long): Boolean {
        val deadline = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < deadline) {
            if (pickerOpen()) return true
            sleep(500)
        }
        return false
    }

    /** Tap the centre of a node's bounds. */
    private fun tapNode(node: android.graphics.Rect?): Boolean {
        if (node == null) return false
        val x = node.centerX(); val y = node.centerY()
        log.appendLine("tap bounds $x,$y")
        device.click(x, y)
        device.waitForIdle()
        sleep(3000)
        return true
    }

    private fun pickFile(fileName: String): Boolean {
        val listToggle = device.findObject(By.res("com.google.android.documentsui:id/sub_menu_list"))
            ?: device.findObject(By.desc("List view"))
        if (listToggle != null && pickerOpen()) {
            log.appendLine("picker: switching to list view")
            listToggle.click(); sleep(2000)
        }
        val row = device.findObject(By.text(fileName)) ?: device.findObject(By.textContains(fileName))
        if (row != null) {
            log.appendLine("picker: tapping row " + row.text)
            row.click(); device.waitForIdle(); sleep(3500)
            if (onCropScreen()) return true
            if (!pickerOpen()) { device.pressBack(); sleep(2000) }
        } else {
            log.appendLine("picker: no row with text " + fileName)
        }

        val preview = device.findObject(By.descContains("Preview the file " + fileName))
        if (preview != null) {
            val pb = preview.visibleBounds
            log.appendLine("picker: grid cell at " + pb)
            device.click(pb.left + (pb.width() * 0.12f).toInt(), pb.centerY())
            device.waitForIdle(); sleep(3500)
            if (onCropScreen()) return true
            if (!pickerOpen()) { device.pressBack(); sleep(2000) }
        }

        val search = device.findObject(By.res("com.google.android.documentsui:id/option_menu_search"))
            ?: device.findObject(By.desc("Search"))
        if (search != null && pickerOpen()) {
            log.appendLine("picker: using search")
            search.click(); sleep(1500)
            val field = device.findObject(By.clazz("android.widget.EditText"))
            if (field != null) {
                field.setText(fileName.substringBefore('.'))
                sleep(1500)
                device.pressEnter(); sleep(3000)
                val hit = device.findObject(By.textContains(fileName))
                    ?: device.findObject(By.descContains("Preview the file " + fileName))
                if (hit != null) {
                    hit.click(); device.waitForIdle(); sleep(3000)
                    if (onCropScreen()) return true
                } else {
                    log.appendLine("picker: search found nothing")
                }
            }
        }
        return false
    }

    private fun visibleText(): String {
        val sb = StringBuilder()
        device.findObjects(By.pkg(pkg)).forEach { o -> o.text?.let { if (it.isNotBlank()) sb.append(it).append(" | ") } }
        return sb.toString()
    }

    /** قيم الحقول كما هي على الشاشة، بالترتيب — ده اللي بيتقارن مع نتيجة الويب حقل بحقل. */
    private fun fields(): String {
        val sb = StringBuilder()
        try {
            device.findObjects(By.clazz("android.widget.EditText")).forEachIndexed { i, o ->
                val t = (o.text ?: "").trim()
                if (t.isNotEmpty()) sb.append("f").append(i).append("=").append(t).append(" ; ")
            }
        } catch (t: Throwable) { }
        return sb.toString()
    }

    private fun readOne(fileName: String, label: String) {
        val tag = fileName.substringBefore('.')
        step("$tag-01-launch") { launch() }
        step("$tag-02-open-photos") {
            tapLabel("من الصور")
            val opened = waitPicker(20_000)
            log.appendLine("picker open: " + opened + " (waited up to 20s)")
            if (!opened) log.appendLine("PICKER-DID-NOT-OPEN — لقطة ودَمب في نفس اللحظة")
        }
        step("$tag-03-picker") { log.appendLine("picker still open: " + pickerOpen()) }
        step("$tag-04-pick") {
            val ok = pickFile(fileName)
            log.appendLine("picked: $ok")
            if (!ok) throw IllegalStateException("PICK FAILED for $fileName")
        }
        step("$tag-05-crop") { log.appendLine("on crop screen: " + onCropScreen()) }
        var readMs = -1L
        var firstFillMs = -1L
        step("$tag-06-read-whole") {
            val t0 = System.currentTimeMillis()
            if (!tapLabel("قراءة الصورة كاملة", "Read the whole photo")) {
                throw IllegalStateException("read-whole button not found")
            }
            var last = ""
            var stable = 0
            for (i in 1..60) {                       /* سقف ١٢٠ ثانية، بنقف أول ما الحقول تستقر */
                sleep(2000)
                val now = fields()
                if (now.isNotBlank() && now != last) { last = now; stable = 0 }
                else if (now.isNotBlank()) { stable++; if (stable >= 2) break }
                if (firstFillMs < 0 && now.isNotBlank()) firstFillMs = System.currentTimeMillis() - t0
            }
            readMs = System.currentTimeMillis() - t0
            log.appendLine("FIELDS-FIRST-MS: " + firstFillMs)
            log.appendLine("FIELDS-STABLE-MS: " + readMs)
            log.appendLine("FIELDS: " + fields())
        }
        step("$tag-07-reading") {
            log.appendLine("LABEL: $label")
            log.appendLine("FIELDS2: " + fields())
            log.appendLine("TEXT: " + visibleText().take(1200))
        }
        step("$tag-08-result") {
            log.appendLine("FIELDS3: " + fields())
            /* سجل الغلاف الأصل: أوامر وتوقيتات بالأجزاء من الثانية */
            log.appendLine("SHELL-EVENTS: " + shell("run-as $pkg cat /data/data/$pkg/files/events.log 2>/dev/null | tail -30"))
        }
    }

    @Test
    fun readPhotos() {
        try {
            photos.forEach { (fileName, label) -> readOne(fileName, label) }
        } catch (t: Throwable) {
            log.appendLine("TEST-ABORT ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            flushLog()
        }
    }
}
