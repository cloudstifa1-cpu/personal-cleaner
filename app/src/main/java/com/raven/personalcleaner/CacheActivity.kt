package com.raven.personalcleaner

import android.app.AlertDialog
import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.os.storage.StorageManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Clean app cache" screen: lists apps by cache size, you tick them, it clears only their cache. */
class CacheActivity : ComponentActivity() {

    private val YELLOW = Color.parseColor("#FFD54F")
    private val BLUE = Color.parseColor("#1565C0")
    private val GREEN = Color.parseColor("#2E7D32")
    private val PANEL = Color.parseColor("#1A1A1A")

    private var apps: List<CacheLogic.AppCache> = emptyList()
    private var beforeSizes: Map<String, Long> = emptyMap()
    private lateinit var status: TextView
    private lateinit var busy: ProgressBar
    private lateinit var goBtn: Button
    private val adapter = AppAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(12), dp(8), dp(4)) }
        top.addView(small("◀ Back", PANEL) { finish() })
        top.addView(text("Clean app cache", 24f, YELLOW, true).apply { setPadding(dp(12), 0, 0, 0) })
        root.addView(top)
        root.addView(text("Only clears CACHE (temporary junk). Your logins, saves and data stay. You pick the apps.", 16f).apply { setPadding(dp(16), dp(4), dp(16), dp(8)) })
        status = text("", 17f, Color.WHITE, true).apply { setPadding(dp(16), 0, dp(16), dp(6)) }
        root.addView(status)
        busy = ProgressBar(this).apply { isIndeterminate = true; visibility = View.GONE }
        root.addView(busy)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), 0, dp(12), dp(6)) }
        row.addView(small("Tick all", BLUE) { apps.forEach { it.checked = true }; refresh() }, LinearLayout.LayoutParams(0, dp(54), 1f).apply { setMargins(0, 0, dp(6), 0) })
        row.addView(small("Untick all", PANEL) { apps.forEach { it.checked = false }; refresh() }, LinearLayout.LayoutParams(0, dp(54), 1f))
        root.addView(row)
        val list = RecyclerView(this).apply { layoutManager = LinearLayoutManager(context); adapter = this@CacheActivity.adapter }
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        goBtn = Button(this).apply {
            textSize = 19f; isAllCaps = false; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; background = round(GREEN)
            setOnClickListener { startCleaning() }
        }
        root.addView(goBtn, LinearLayout.LayoutParams(-1, dp(68)).apply { setMargins(dp(12), dp(6), dp(12), dp(12)) })
        setContentView(root)
        load(showFinished = intent.getBooleanExtra(EXTRA_FINISHED, false))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_FINISHED, false)) load(showFinished = true)
    }

    private var askedUsage = false
    override fun onResume() {
        super.onResume()
        // Came back from the "Usage access" setting → re-measure.
        if (askedUsage && hasUsageAccess()) { askedUsage = false; load(false) }
    }

    // ---------- measuring ----------

    private fun hasUsageAccess(): Boolean {
        val ops = getSystemService(AppOpsManager::class.java)
        return ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) == AppOpsManager.MODE_ALLOWED
    }

    private fun load(showFinished: Boolean) {
        busy.visibility = View.VISIBLE
        status.text = "Measuring app caches…"
        val canMeasure = hasUsageAccess()
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) { measure(canMeasure) }
            apps = CacheLogic.sortApps(list)
            busy.visibility = View.GONE
            val total = apps.sumOf { maxOf(it.cacheBytes, 0) }
            status.text = if (canMeasure) "${apps.size} apps · ${CacheLogic.formatBytes(total)} of cache" else "${apps.size} apps (sizes hidden — see below)"
            refresh()
            if (showFinished) showFinished()
            if (!canMeasure && !showFinished) askUsage()
        }
    }

    private fun measure(canMeasure: Boolean): List<CacheLogic.AppCache> {
        val pm = packageManager
        val ssm = getSystemService(StorageStatsManager::class.java)
        val user = Process.myUserHandle()
        val out = ArrayList<CacheLogic.AppCache>()
        for (ai in pm.getInstalledApplications(0)) {
            val launchable = pm.getLaunchIntentForPackage(ai.packageName) != null
            val system = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0
            var cache = -1L
            if (canMeasure) cache = try { ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, ai.packageName, user).cacheBytes } catch (e: Exception) { -1L }
            if (!launchable && (system || cache < 1_000_000)) continue
            val a = CacheLogic.AppCache(ai.packageName, pm.getApplicationLabel(ai).toString(), cache)
            if (CacheLogic.worthListing(a, packageName)) out.add(a)
        }
        return out
    }

    private fun askUsage() {
        AlertDialog.Builder(this)
            .setTitle("See cache sizes?")
            .setMessage("To show how much cache each app has, switch on \"Usage access\" for Personal Cleaner, then come back. (You can still clean without it — you just won't see sizes.)")
            .setPositiveButton("Open setting") { _, _ -> askedUsage = true; startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
            .setNegativeButton("Skip", null).show()
    }

    // ---------- cleaning ----------

    private fun startCleaning() {
        val picked = apps.filter { it.checked }
        if (picked.isEmpty()) { say("Tick the apps you want cleaned first."); return }
        val svc = CacheCleanerService.instance
        if (svc == null) { askAccessibility(); return }
        AlertDialog.Builder(this)
            .setTitle("Clear cache for ${picked.size} app(s)?")
            .setMessage("Your phone will flip through each app's settings and press \"Clear cache\" by itself. Don't touch the screen until it comes back here.\n\nTo stop early, press Home.\n\nIt only presses \"Clear cache\" — never \"Clear storage\".")
            .setPositiveButton("Start") { _, _ -> beforeSizes = picked.associate { it.pkg to it.cacheBytes }; svc.start(picked.map { it.pkg }) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun askAccessibility() {
        AlertDialog.Builder(this)
            .setTitle("One-time setup")
            .setMessage("To press \"Clear cache\" for you, turn on Personal Cleaner in Accessibility:\n\n1. Tap Open setting\n2. Tap Personal Cleaner (may be under \"Downloaded apps\" or \"Installed services\")\n3. Switch it on and tap Allow\n4. Come back here and tap the green button again\n\nIt only works when you start a cleaning run here.")
            .setPositiveButton("Open setting") { _, _ -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun showFinished() {
        val r = CacheCleanerService.lastResult ?: return
        CacheCleanerService.lastResult = null
        val after = apps.associate { it.pkg to it.cacheBytes }
        val freed = r.cleaned.sumOf { p -> CacheLogic.freedBytes(beforeSizes[p] ?: -1, after[p] ?: 0) }
        val msg = buildString {
            append("Cleaned: ${r.cleaned.size}\nSkipped: ${r.skipped.size}")
            if (freed > 0) append("\nFreed about ${CacheLogic.formatBytes(freed)}")
            if (r.stoppedByUser) append("\n\nStopped early because you left Settings.")
            if (r.skipped.isNotEmpty() && !r.stoppedByUser) append("\n\nSkipped apps had a settings page the cleaner couldn't read. You can long-press them in the list to open their page and tap Clear cache yourself.")
        }
        AlertDialog.Builder(this).setTitle("Done").setMessage(msg).setPositiveButton("OK", null).show()
    }

    // ---------- list ----------

    private fun refresh() {
        adapter.notifyDataSetChanged()
        val sel = apps.filter { it.checked }
        val size = sel.sumOf { maxOf(it.cacheBytes, 0) }
        goBtn.text = "🧹 Clear cache for ${sel.size} app(s)" + if (size > 0) " (${CacheLogic.formatBytes(size)})" else ""
    }

    inner class AppAdapter : RecyclerView.Adapter<AppVH>() {
        override fun getItemCount() = apps.size
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = AppVH(LinearLayout(p.context))
        override fun onBindViewHolder(h: AppVH, pos: Int) = h.bind(apps[pos])
    }

    inner class AppVH(val box: LinearLayout) : RecyclerView.ViewHolder(box) {
        val icon = ImageView(box.context)
        val name = text("", 18f, Color.WHITE, true)
        val size = text("", 16f, YELLOW)
        val check = text("", 22f, Color.BLACK, true).apply { gravity = Gravity.CENTER }
        init {
            box.orientation = LinearLayout.HORIZONTAL; box.gravity = Gravity.CENTER_VERTICAL
            box.setPadding(dp(12), dp(8), dp(12), dp(8))
            box.layoutParams = RecyclerView.LayoutParams(-1, dp(72))
            box.addView(icon, LinearLayout.LayoutParams(dp(44), dp(44)))
            val col = LinearLayout(box.context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
            col.addView(name); col.addView(size)
            box.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(check, LinearLayout.LayoutParams(dp(44), dp(44)))
        }
        fun bind(a: CacheLogic.AppCache) {
            name.text = a.label
            size.text = if (a.cacheBytes < 0) "Cache: size unknown" else "Cache: ${CacheLogic.formatBytes(a.cacheBytes)}"
            icon.setImageDrawable(try { packageManager.getApplicationIcon(a.pkg) } catch (e: Exception) { null })
            paint(a)
            box.setOnClickListener { a.checked = !a.checked; paint(a); refresh() }
            box.setOnLongClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.pkg}"))); true
            }
        }
        private fun paint(a: CacheLogic.AppCache) {
            check.text = if (a.checked) "✓" else ""
            check.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (a.checked) YELLOW else PANEL); setStroke(dp(3), Color.WHITE) }
            box.setBackgroundColor(if (a.checked) Color.parseColor("#2A2410") else Color.BLACK)
        }
    }

    // ---------- helpers ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun round(c: Int) = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(c) }
    private fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun small(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label; textSize = 16f; isAllCaps = false; setTextColor(Color.WHITE); background = round(color)
        setPadding(dp(12), 0, dp(12), 0); setOnClickListener { onClick() }
    }

    companion object { const val EXTRA_FINISHED = "finished" }
}
