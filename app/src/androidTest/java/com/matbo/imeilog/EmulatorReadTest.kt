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
 * "من الصور" (pick a photo from the gallery) read test.
 *
 * The workflow pushes every jpg from ci-assets/ into /sdcard/Pictures before the tests run.
 * For each photo the test walks: open the app -> من الصور -> pick the file -> "قراءة الصورة كاملة"
 * -> poll the fields -> screenshot + dump. Everything lands in
 * /sdcard/Download/devicelog-ci-read/ and is committed back to the repo as ci-artifacts-read/.
 */
@RunWith(AndroidJUnit4::class)
class EmulatorReadTest {

    private lateinit var device: UiDevice
    private lateinit var out: File
    private val log = StringBuilder()

    private val pkg: String get() = InstrumentationRegistry.getInstrumentation().targetContext.packageName

    // file name in /sdcard/Pictures -> label used in the log
    private val photos = listOf(
        "s948.jpg" to "Samsung SM-S948B/DS (IMG_9961)",
        "a37.jpg" to "Samsung SM-A376B/DS (IMG_9781)"
    )

    @Before
    fun setUp() {
        device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        out = File("/sdcard/Download/devicelog-ci-read").apply { mkdirs() }
        shell("pm grant $pkg android.permission.CAMERA")
        shell("pm grant $pkg android.permission.READ_EXTERNAL_STORAGE")
        shell("pm grant $pkg android.permission.WRITE_EXTERNAL_STORAGE")
        shell("wm size 1080x2340")
        shell("wm density 420")
        log.appendLine("pkg=$pkg size=" + shell("wm size"))
        log.appendLine("pictures=" + shell("ls -l /sdcard/Pictures"))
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
        try { block(); log.appendLine("ok") } catch (t: Throwable) {
            log.appendLine("FAIL ${t.javaClass.simpleName}: ${t.message}")
        }
        sleep(500)
        shot(name)
        dump(name)
    }

    private fun tapLabel(vararg candidates: String): Boolean {
        for (c in candidates) {
            val exact = device.findObject(By.text(c))
            if (exact != null) { log.appendLine("tap exact '$c'"); exact.click(); device.waitForIdle(); sleep(900); return true }
        }
        for (c in candidates) {
            val loose = device.findObject(By.textContains(c))
            if (loose != null) { log.appendLine("tap contains '$c' -> '${loose.text}'"); loose.click(); device.waitForIdle(); sleep(900); return true }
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
        sleep(3500)
    }

    private fun visibleText(): String {
        val sb = StringBuilder()
        device.findObjects(By.pkg(pkg)).forEach { o -> o.text?.let { if (it.isNotBlank()) sb.append(it).append(" | ") } }
        return sb.toString()
    }

    private fun readOne(fileName: String, label: String) {
        val tag = fileName.substringBefore('.')
        step("$tag-01-launch") { launch() }
        step("$tag-02-setup") { tapLabel("تمام، ابدأ"); sleep(2500) }
        step("$tag-03-open-photos") { tapLabel("من الصور"); sleep(3000) }
        step("$tag-04-pick") {
            if (!tapLabel(fileName, fileName.substringBefore('.'))) {
                device.click(device.displayWidth / 4, (device.displayHeight * 0.35f).toInt())
                log.appendLine("fallback tap on first grid cell")
            }
            sleep(3500)
        }
        step("$tag-05-crop") { sleep(1500) }
        step("$tag-06-read-whole") {
            if (!tapLabel("قراءة الصورة كاملة", "اقرأ الصورة كاملة", "الصورة كاملة")) {
                log.appendLine("read-whole button not found")
            }
            sleep(3000)
        }
        step("$tag-07-reading") {
            for (i in 1..18) {
                sleep(5000)
                val t = visibleText()
                if (t.contains("IMEI 1") && !t.contains("لم يُقرأ بعد")) break
            }
            log.appendLine("LABEL: $label")
            log.appendLine("TEXT: " + visibleText().take(1500))
        }
        step("$tag-08-result") {
            log.appendLine("TEXT2: " + visibleText().take(1500))
        }
    }

    @Test
    fun readPhotos() {
        photos.forEach { (fileName, label) -> readOne(fileName, label) }
        File(out, "read.log").writeText(log.toString())
    }
}
