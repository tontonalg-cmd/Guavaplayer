package com.m3u.tv

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.TypedValue
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import kotlin.system.exitProcess

/**
 * Guavaplayer: shows the last crash on screen (runs in its own ":crash" process, no Compose,
 * no Hilt) so it can be photographed on devices without adb, e.g. Fire TV sticks.
 */
class CrashReportActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val report = intent.getStringExtra(EXTRA_REPORT)
            ?: crashFile(this).takeIf { it.exists() }?.readText()
            ?: "No crash report."
        val padding = dp(24)
        val text = TextView(this).apply {
            setText(report)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextIsSelectable(true)
        }
        val title = TextView(this).apply {
            setText("Guavaplayer a planté. Prends cet écran en photo et envoie-la.")
            setTextColor(Color.rgb(0xF7, 0xA1, 0xB9))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setPadding(0, 0, 0, dp(12))
        }
        val copy = Button(this).apply {
            setText("Copier le rapport")
            setOnClickListener {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Guavaplayer crash", report))
            }
        }
        val close = Button(this).apply {
            setText("Fermer")
            setOnClickListener { finishAndRemoveTask() }
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            setBackgroundColor(Color.rgb(0x1E, 0x3D, 0x2A))
            addView(title)
            addView(LinearLayout(this@CrashReportActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(copy)
                addView(close)
            })
            addView(text)
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.rgb(0x1E, 0x3D, 0x2A))
            addView(column)
        })
        copy.requestFocus()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val EXTRA_REPORT = "report"

        private fun crashFile(context: Context) = File(context.filesDir, "last_crash.txt")

        fun install(context: Context) {
            val appContext = context.applicationContext ?: context
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    val trace = StringWriter().also { throwable.printStackTrace(PrintWriter(it)) }
                    val version = try {
                        appContext.packageManager
                            .getPackageInfo(appContext.packageName, 0).versionName
                    } catch (e: Exception) {
                        "?"
                    }
                    val report = buildString {
                        appendLine("Guavaplayer TV $version")
                        appendLine("${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
                        appendLine("Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
                        appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString()}")
                        appendLine("Thread: ${thread.name}")
                        appendLine()
                        append(trace.toString().take(12_000))
                    }
                    runCatching { crashFile(appContext).writeText(report) }
                    val intent = Intent(appContext, CrashReportActivity::class.java)
                        .putExtra(EXTRA_REPORT, report)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    appContext.startActivity(intent)
                    Process.killProcess(Process.myPid())
                    exitProcess(10)
                } catch (e: Throwable) {
                    previous?.uncaughtException(thread, throwable)
                }
            }
        }

        fun isCrashProcess(context: Context): Boolean {
            val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                android.app.Application.getProcessName()
            } else {
                null
            }
            return name?.endsWith(":crash") == true
        }
    }
}
