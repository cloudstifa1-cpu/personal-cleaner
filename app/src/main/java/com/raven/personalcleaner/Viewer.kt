package com.raven.personalcleaner

import android.app.Dialog
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Full-size look at one picture or document, without leaving the app. */
class Viewer(private val act: ComponentActivity, private val item: Item, private val openOutside: () -> Unit) {
    private val dialog = Dialog(act, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
    private val holder = FrameLayout(act)
    private var page = 0
    private var pages = 1
    private lateinit var where: TextView
    private lateinit var turn: LinearLayout
    private var job: Job? = null

    companion object {
        fun canShow(i: Item) = i.kind == Kind.PHOTO || Kind.ext(i.name) == "pdf" || DocText.canRead(i.name)
    }

    fun show(): Dialog {
        fun dp(v: Int) = Ui.dp(act, v)
        val root = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG) }
        val top = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        top.addView(Ui.tile(act, "Back", Ui.YELLOW, 16f) { dialog.dismiss() }, LinearLayout.LayoutParams(dp(84), dp(50)))
        top.addView(Ui.text(act, item.name, 16f, bold = true).apply { maxLines = 2; setPadding(dp(12), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(top)
        root.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
        turn = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; setPadding(dp(8), dp(6), dp(8), 0) }
        turn.addView(Ui.tile(act, "Page back", Ui.BLUE, 16f) { go(-1) }, LinearLayout.LayoutParams(0, dp(54), 1f))
        where = Ui.text(act, "", 16f, bold = true).apply { gravity = Gravity.CENTER }
        turn.addView(where, LinearLayout.LayoutParams(0, -2, 1f))
        turn.addView(Ui.tile(act, "Next page", Ui.BLUE, 16f) { go(1) }, LinearLayout.LayoutParams(0, dp(54), 1f))
        root.addView(turn)
        root.addView(Ui.tile(act, "Open in another app", Ui.PURPLE, 16f) { openOutside() },
            LinearLayout.LayoutParams(-1, dp(54)).apply { setMargins(dp(8), dp(8), dp(8), dp(10)) })
        dialog.setContentView(root)
        dialog.setOnDismissListener { job?.cancel() }
        dialog.show()
        load()
        return dialog
    }

    private fun go(by: Int) {
        val to = (page + by).coerceIn(0, pages - 1)
        if (to != page) { page = to; load() }
    }

    private fun note(s: String) { holder.removeAllViews(); holder.addView(Ui.text(act, s, 18f).apply { gravity = Gravity.CENTER; setPadding(40, 40, 40, 40) }, FrameLayout.LayoutParams(-1, -1)) }

    private fun load() {
        job?.cancel()
        note("Opening…")
        val w = act.resources.displayMetrics.widthPixels.coerceIn(320, 1600)
        job = act.lifecycleScope.launch {
            val cr = act.contentResolver
            if (Kind.ext(item.name) == "pdf") {
                val r = withContext(Dispatchers.IO) { Pages.pdf(cr, item.uri) { it.pageCount to Pages.draw(it, page, w) } }
                if (r == null) { note("This PDF is locked or can't be shown here. Try \"Open in another app\"."); return@launch }
                pages = r.first
                turn.visibility = if (pages > 1) View.VISIBLE else View.GONE
                where.text = "${page + 1} of $pages"
                picture(r.second, scroll = true)
            } else if (item.kind == Kind.PHOTO) {
                val b = withContext(Dispatchers.IO) {
                    try {
                        ImageDecoder.decodeBitmap(ImageDecoder.createSource(cr, item.uri)) { d, info, _ ->
                            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                            val big = maxOf(info.size.width, info.size.height)
                            if (big > 2048) d.setTargetSize(maxOf(1, (info.size.width.toLong() * 2048 / big).toInt()), maxOf(1, (info.size.height.toLong() * 2048 / big).toInt()))
                        }
                    } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
                }
                if (b == null) note("This picture can't be shown here.") else picture(b, scroll = false)
            } else {
                val t = withContext(Dispatchers.IO) { if (item.size > 24_000_000) null else Pages.text(cr, item) }?.trim()
                if (t.isNullOrEmpty()) { note("No words to show here. Try \"Open in another app\"."); return@launch }
                holder.removeAllViews()
                val tv = TextView(act).apply {
                    text = if (t.length > 100_000) t.take(100_000) + "\n\n(This is only the first part. Open it in another app to read the rest.)" else t
                    textSize = 18f; setTextColor(Ui.INK); typeface = Typeface.SERIF; setLineSpacing(0f, 1.2f)
                    val m = Ui.dp(act, 18); setPadding(m, m, m, m)
                }
                holder.addView(ScrollView(act).apply { setBackgroundColor(Ui.CREAM); addView(tv) }, FrameLayout.LayoutParams(-1, -1))
            }
        }
    }

    private fun picture(b: android.graphics.Bitmap, scroll: Boolean) {
        holder.removeAllViews()
        val v = ImageView(act).apply { setImageBitmap(b); setBackgroundColor(Color.BLACK); contentDescription = item.name }
        if (scroll) {
            v.adjustViewBounds = true
            holder.addView(ScrollView(act).apply { addView(v, FrameLayout.LayoutParams(-1, -2)) }, FrameLayout.LayoutParams(-1, -1))
        } else holder.addView(v, FrameLayout.LayoutParams(-1, -1))
    }
}
