package com.matbo.imeilog.web

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * One button, ten checks, one table that leaves the phone by itself.
 *
 * The screen exists because the device-only half of the app (camera inside the WebView, the
 * installer, notifications, real timing) cannot be measured anywhere else. Whoever holds a phone
 * taps once and reads "checking 4 of 10 - 6 left" while the checks run in the background; there is
 * no wizard, no questions, and nothing to copy or send by hand.
 *
 * A permission the checks need is asked once, with the reason written above the button, and a
 * refusal does not stop the run: the checks that need it report skip and the rest still measure.
 */
class SelfTestActivity : ComponentActivity(), SelfTest.Listener {

    private lateinit var status: TextView
    private lateinit var start: Button
    private lateinit var rowsBox: LinearLayout
    private val rowViews = LinkedHashMap<String, TextView>()
    private var started = false

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val denied = granted.filterValues { !it }.keys
        if (denied.isNotEmpty()) {
            EventLog.add(this, "selftest_perm_denied", "selftest", denied.joinToString(","))
        }
        begin()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        EventLog.add(this, "screen_open", "selftest", "")

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
            setBackgroundColor(0xFF0E1113.toInt())
        }
        box.addView(TextView(this).apply {
            text = "فحص الجهاز"
            textSize = 21f
            setTextColor(Color.WHITE)
        })
        box.addView(TextView(this).apply {
            text = "عشرة اختبارات محتاجة جهاز أندرويد حقيقي. بتشتغل لوحدها، والنتيجة بتروح للسيرفر من غير ما تبعت حاجة."
            textSize = 13f
            setTextColor(0xFF9AA4AD.toInt())
            setPadding(0, 12, 0, 28)
        })
        status = TextView(this).apply {
            text = "جاهز"
            textSize = 14f
            setTextColor(0xFFD5DBE0.toInt())
            setPadding(0, 0, 0, 24)
        }
        box.addView(status)
        start = Button(this).apply {
            text = "ابدأ الفحص"
            setOnClickListener {
                if (started) return@setOnClickListener
                started = true
                start.isEnabled = false
                start.text = "بيفحص…"
                askThenRun()
            }
        }
        box.addView(
            start,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        rowsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 32, 0, 0)
        }
        box.addView(rowsBox)
        val scroll = ScrollView(this).apply { addView(box) }
        setContentView(scroll)
    }

    /** Ask only what is missing, once, and say why before asking. */
    private fun askThenRun() {
        val missing = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.CAMERA)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add("android.permission.POST_NOTIFICATIONS")
        }
        if (missing.isEmpty()) {
            begin()
            return
        }
        status.text = "محتاج إذنين بس عشان الاختبارات تشتغل: الكاميرا (يقرا منها الاختبار) والإشعارات (يتأكد إنها بتوصل). لو رفضت، الاختبارات دي هتتسجل skip والباقي هيكمل."
        permissions.launch(missing.toTypedArray())
    }

    private fun begin() {
        status.text = "بيفحص 0 من 10 — فاضل 10"
        SelfTest.run(this, this)
    }

    override fun onProgress(rows: List<SelfTest.Row>, runningId: String?, done: Boolean) {
        runOnUiThread {
            rows.forEach { r ->
                val view = rowViews.getOrPut(r.id) {
                    TextView(this).apply {
                        textSize = 13f
                        setTextColor(0xFFD5DBE0.toInt())
                        setPadding(0, 8, 0, 8)
                        rowsBox.addView(this)
                    }
                }
                val mark = when (r.verdict) {
                    "pass" -> "✓"
                    "fail" -> "✗"
                    else -> "–"
                }
                view.text = mark + " " + r.title + "\n   " + r.verdict + " · " + r.value + " · " + r.ms + "ms"
                view.setTextColor(
                    when (r.verdict) {
                        "pass" -> 0xFF7ED492.toInt()
                        "fail" -> 0xFFE08A8A.toInt()
                        else -> 0xFF9AA4AD.toInt()
                    }
                )
            }
            if (done) {
                val pass = rows.count { it.verdict == "pass" }
                val fail = rows.count { it.verdict == "fail" }
                val skip = rows.count { it.verdict == "skip" }
                val upload = EventLog.text(this).lines().lastOrNull { it.contains("selftest.done") }
                    ?.substringAfter("upload=")?.trim() ?: "?"
                val sent = when (upload) {
                    "sent" -> "اترصد للسيرفر"
                    "sent-standby" -> "اترصد للسيرفر (خط تاني)"
                    else -> "اتحفظ وهيتبعت لما النت يرجع"
                }
                status.text = "خلص: $pass ناجح · $fail فاشل · $skip متخطي — $sent"
                start.text = "أعد الفحص"
                start.isEnabled = true
                started = false
            } else if (runningId != null) {
                status.text = "بيفحص " + rows.size + " من 10 — فاضل " + (10 - rows.size)
            } else {
                status.text = "بيفحص " + rows.size + " من 10 — فاضل " + (10 - rows.size)
            }
        }
    }
}
