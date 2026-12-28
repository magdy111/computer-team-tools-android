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
 * Emulator walkthrough for the DeviceLog shell.
 *
 * Run 1 taught us the app opens on the native setup screen first ("خلّي التطبيق يشتغل صح")
 * and only then shows the WebView, so this version grants the permissions, dismisses setup,
 * and only then walks the tabs. It still records a screenshot plus the accessibility tree at
 * every step instead of asserting, so the real assertions can be written from what the
 * emulator actually exposes.
 *
 * Output: /sdcard/Download/devicelog-ci/ (screenshots, *.xml dumps, walkthrough.log).
 */
@RunWith(AndroidJUnit4::class)
class EmulatorFlowTest {

    private lateinit var device: UiDevice
    private lateinit var out: File
    private val log = StringBuilder()

    private val pkg: String get() = InstrumentationRegistry.getInstrumentation().targetContext.packageName

    @Before
    fun setUp() {
        device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        out = File("/sdcard/Download/devicelog-ci").apply { mkdirs() }
        shell("pm grant $pkg android.permission.CAMERA")
        shell("pm grant $pkg android.permission.READ_EXTERNAL_STORAGE")
        shell("pm grant $pkg android.permission.WRITE_EXTERNAL_STORAGE")
        shell("pm grant $pkg android.permission.POST_NOTIFICATIONS")
        shell("wm size 1080x2340")
        shell("wm density 420")
        log.appendLine("pkg=$pkg")
        log.appendLine("wm=" + shell("wm size") + " / " + shell("wm density"))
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
        try {
            if (!name.startsWith("01")) ensureForeground()
            block(); log.appendLine("ok")
        } catch (t: Throwable) {
            log.appendLine("FAIL ${t.javaClass.simpleName}: ${t.message}")
        }
        sleep(700)
        shot(name)
        dump(name)
    }

    /** pressBack can finish the activity, so bring the app back before the next step. */
    private fun ensureForeground() {
        val cur = device.currentPackageName
        if (cur != pkg) {
            log.appendLine("relaunch (was $cur)")
            launch()
            sleep(2500)
        }
    }

    /** Tap by visible text, trying Arabic then English, and log what happened. */
    private fun tapText(vararg candidates: String): Boolean {
        for (c in candidates) {
            val o = device.findObject(By.textContains(c)) ?: continue
            log.appendLine("tap '$c' -> '${o.text}'")
            o.click()
            device.waitForIdle()
            sleep(900)
            return true
        }
        log.appendLine("tap MISSED ${candidates.joinToString(" | ")}")
        return false
    }

    /** Tap at a fraction of the screen: the WebView's DOM text is not exposed to UiAutomator. */
    private fun tapFrac(fx: Float, fy: Float): Boolean {
        val x = (device.displayWidth * fx).toInt()
        val y = (device.displayHeight * fy).toInt()
        log.appendLine("tapFrac $fx,$fy -> $x,$y")
        device.click(x, y)
        device.waitForIdle()
        sleep(1200)
        return true
    }

    private fun tapOrFrac(texts: Array<String>, fx: Float, fy: Float) {
        if (!tapText(*texts)) tapFrac(fx, fy)
    }

    private fun launch() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val i = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)!!
        i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ctx.startActivity(i)
        device.wait(Until.hasObject(By.pkg(pkg).depth(0)), 30_000)
        sleep(4000)
    }

    @Test
    fun walkthrough() {
        step("01-launch") { launch() }

        // The native setup screen comes first on a fresh install.
        step("02-setup") {
            log.appendLine("setup nodes: " + device.findObjects(By.textContains("التطبيق")).size)
            tapText("تمام، ابدأ", "Got it", "Start")
            sleep(3500)
        }

        step("03-home") { device.waitForIdle(); sleep(2500) }

        step("04-tab-list") { tapOrFrac(arrayOf("القائمة", "List"), 0.375f, 0.955f); sleep(1500) }
        step("05-tab-team") { tapOrFrac(arrayOf("الفريق", "Team"), 0.625f, 0.955f); sleep(1500) }
        step("06-tab-send") { tapOrFrac(arrayOf("إرسال", "Send"), 0.875f, 0.955f); sleep(1500) }
        step("07-tab-scan") { tapOrFrac(arrayOf("سكان", "Scan"), 0.125f, 0.955f); sleep(1500) }

        step("08-export") { tapOrFrac(arrayOf("تصدير وإرسال", "Export"), 0.5f, 0.34f); sleep(2000) }
        step("09-back-from-export") { device.pressBack(); sleep(1200) }

        step("10-bell") { tapText("الإشعارات", "Notifications"); sleep(1500) }
        step("11-close-bell") { device.pressBack(); sleep(1200) }

        step("12-settings") { tapText("الإعدادات", "Settings"); sleep(1500) }
        step("13-language") { tapText("EN", "AR"); sleep(1500) }
        step("14-close-settings") { device.pressBack(); sleep(1200) }

        step("15-camera-button") { tapText("التقاط بالكاميرا", "Take a photo", "Camera"); sleep(3000) }
        step("16-after-camera") { device.pressBack(); sleep(1500) }

        step("17-photos-button") { tapText("من الصور", "From photos"); sleep(2500) }
        step("18-photos-picker") { device.pressBack(); sleep(1500) }

        step("19-final-home") { device.waitForIdle(); sleep(1000) }
        File(out, "walkthrough.log").writeText(log.toString())
    }
}
