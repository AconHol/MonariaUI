package ink.music

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.WindowCompat
import ink.music.core.model.AppLanguage
import ink.music.ui.CrashLog
import ink.music.ui.Lang
import ink.music.ui.shareCrashLog
import ink.music.ui.tx
import kotlin.concurrent.thread

/**
 * The crash report, right after the app crashed while it was opening ([CrashLog.opening]): the page with the log cannot be
 * reached then. In a process of its own, with plain views and the system's fonts, since the app's own drawing may be what failed.
 */
class StartFailureActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.en = Lang.resolve(AppLanguage.SYSTEM)
        val theme = getSharedPreferences("ui", MODE_PRIVATE).getString("theme", "A")
        val paper = getColor(when (theme) { "C" -> R.color.lcd_c; "D" -> R.color.seg_d; else -> R.color.paper_a })
        val ink = getColor(when (theme) { "C" -> R.color.ink_c; "D" -> R.color.ink_d; else -> R.color.ink_a })
        val face = if (theme == "C" || theme == "D") Typeface.MONOSPACE else Typeface.SERIF
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        fun text(s: String, sp: Float, bold: Boolean = false) = TextView(this).apply {
            text = s; setTextColor(ink); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTypeface(face, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(paper) }
        fun rule() = page.addView(View(this).apply { setBackgroundColor(ink); alpha = .35f }, MATCH_PARENT, maxOf(1, dp(1) / 2))
        fun row(s: String, act: () -> Unit) {
            page.addView(text(s, 15f).apply { setPadding(0, dp(15), 0, dp(15)); setOnClickListener { act() } }, MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            rule()
        }
        page.addView(text(tx("启动失败"), 28f, bold = true).apply { setPadding(0, dp(28), 0, dp(20)) })
        rule()
        val report = text("", 11f).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(0, dp(14), 0, dp(28)) }
        row(tx("导出")) {
            thread {
                val share = shareCrashLog(this)
                runOnUiThread { if (share == null) say(tx("导出失败")) else startActivity(share) }
            }
        }
        row(tx("复制")) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Monaria", report.text))
            if (android.os.Build.VERSION.SDK_INT < 33) say(tx("已复制"))
        }
        row(tx("重新打开")) {
            packageManager.getLaunchIntentForPackage(packageName)?.let { startActivity(it) }
            finish()
        }
        page.addView(ScrollView(this).apply { addView(report); isVerticalScrollBarEnabled = false }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        @Suppress("DEPRECATION")
        page.setOnApplyWindowInsetsListener { v, i ->
            v.setPadding(dp(22) + i.systemWindowInsetLeft, i.systemWindowInsetTop, dp(22) + i.systemWindowInsetRight, i.systemWindowInsetBottom)
            i
        }
        setContentView(page)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, page).run { isAppearanceLightStatusBars = true; isAppearanceLightNavigationBars = true }
        @Suppress("DEPRECATION") run { window.statusBarColor = paper; window.navigationBarColor = paper }
        thread {
            CrashLog.load(this)
            val last = CrashLog.records.value.firstOrNull() ?: return@thread
            runOnUiThread { report.text = "${last.cause}\n${last.text}" }
        }
    }

    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    companion object {
        /** From the crashing process, before the system ends it. */
        fun show(ctx: Context) = ctx.startActivity(Intent(ctx, StartFailureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }
}
