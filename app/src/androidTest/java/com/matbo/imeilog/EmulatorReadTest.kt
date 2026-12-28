package com.matbo.imeilog

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * "من الصور" read test, version 2.
 *
 * Run 1 taught us: the system picker opens on Recents as a grid of thumbnails with no text, so
 * tapping by file name never matches and a blind coordinate tap misses the grid. This version
 * searches inside the picker by file name, falls back to the known thumbnail positions, and
 * only counts a pick as done when the app's crop screen is actually on screen.
 *
 * The workflow pushes every jpg from ci-assets into /sdcard/Pictures before the tests run.
 */
@RunWith(AndroidJUnit4::class)
class EmulatorReadTest {

    private lateinit var device: UiDevice
    private lateinit var out: File
    private val log = StringBuilder()

    private val pkg: String get() = InstrumentationRegistry.getInstrumentation().targetContext.packageName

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
        log.appendLine("run-ts=" + System.currentTimeMillis())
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
        sleep(400)
        shot(name)
        dump(name)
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

    /** The crop screen is up when one of its buttons is visible. */
    private fun onCropScreen(): Boolean {
        return device.findObject(By.textContains("قراءة")) != null ||
            device.findObject(By.textContains("تلقائي")) != null ||
            device.findObject(By.textContains("كاملة")) != null
    }

    private fun pickerOpen(): Boolean =
        device.findObject(By.textContains("RECENT IMAGES")) != null ||
            device.findObject(By.textContains("Recent")) != null ||
            device.findObject(By.textContains("Large files")) != null

    /** Search inside the picker by file name; returns true when the crop screen shows up. */
    private fun pickByName(fileName: String): Boolean {
        val stem = fileName.substringBefore('.')
        val search = device.findObject(By.descContains("Search")) ?: device.findObject(By.desc("Search"))
        if (search != null) {
            log.appendLine("picker: search icon found")
            search.click(); sleep(1200)
            val field: UiObject2? = device.findObject(By.clazz("android.widget.EditText"))
            if (field != null) {
                field.text = stem
                sleep(1500)
                device.pressEnter(); sleep(2500)
                log.appendLine("picker: searched '$stem'")
                val hit = device.findObject(By.textContains(fileName)) ?: device.findObject(By.textContains(stem))
                if (hit != null) {
                    log.appendLine("picker: tapping result '${hit.text}'")
                    hit.click(); sleep(3500)
                    if (onCropScreen()) return true
                } else {
                    log.appendLine("picker: no text result for '$stem'")
                }
            } else {
                log.appendLine("picker: no search field")
            }
        } else {
            log.appendLine("picker: no search icon")
        }
        // Fallback: the Recents grid thumbnails.
        val w = device.displayWidth; val h = device.displayHeight
        for (fx in listOf(0.25f, 0.5f, 0.75f)) {
            log.appendLine("picker: fallback tap at $fx,0.727")
            device.click((w * fx).toInt(), (h * 0.727f).toInt())
            sleep(3500)
            if (onCropScreen()) return true
            if (pickerOpen()) continue
            // left the picker for somewhere unexpected: go back
            device.pressBack(); sleep(1500)
        }
        return false
    }

    private fun visibleText(): String {
        val sb = StringBuilder()
        device.findObjects(By.pkg(pkg)).forEach { o -> o.text?.let { if (it.isNotBlank()) sb.append(it).append(" | ") } }
        return sb.toString()
    }

    private fun readOne(fileName: String, label: String) {
        val tag = fileName.substringBefore('.')
        step("$tag-01-launch") { launch() }
        step("$tag-02-open-photos") { tapLabel("من الصور"); sleep(3000) }
        step("$tag-03-picker") { log.appendLine("picker open: " + pickerOpen()) }
        step("$tag-04-pick") {
            val ok = pickByName(fileName)
            log.appendLine("picked: $ok")
            if (!ok) log.appendLine("PICK FAILED for $fileName")
        }
        step("$tag-05-crop") { log.appendLine("on crop screen: " + onCropScreen()) }
        step("$tag-06-read-whole") {
            if (!tapLabel("قراءة الصورة كاملة", "الصورة كاملة", "اقرأ الصورة", "Read the whole photo")) {
                log.appendLine("read-whole button not found")
            }
            sleep(3000)
        }
        step("$tag-07-reading") {
            for (i in 1..18) { sleep(5000) }
            log.appendLine("LABEL: $label")
            log.appendLine("TEXT: " + visibleText().take(2000))
        }
        step("$tag-08-result") { log.appendLine("TEXT2: " + visibleText().take(2000)) }
    }

    @Test
    fun readPhotos() {
        photos.forEach { (fileName, label) -> readOne(fileName, label) }
        File(out, "read.log").writeText(log.toString())
    }
}
