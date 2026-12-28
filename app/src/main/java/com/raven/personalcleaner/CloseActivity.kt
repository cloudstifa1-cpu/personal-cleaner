package com.raven.personalcleaner

import android.app.ActivityManager
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Close all apps": shuts every ticked app with Android's own Force stop. Apps you untick are remembered and left alone. */
class CloseActivity : ComponentActivity() {
    private var apps: List<CloseLogic.App> = emptyList()
    private val off = HashSet<String>()          // unticked for this run
    private lateinit var status: TextView
    private lateinit var goBtn: Button
    private val adapter = Adapter()
    private val prefs by lazy { getSharedPreferences("close", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        off.addAll(prefs.getStringSet("leave", emptySet())!!)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG) }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(12), dp(8), dp(4)) }
        top.addView(Ui.tile(this, "Back", Ui.YELLOW, 16f) { finish() }, LinearLayout.LayoutParams(dp(84), dp(50)))
        top.addView(Ui.text(this, "Close all apps", 24f, bold = true).apply { setPadding(dp(12), 0, 0, 0) })
        root.addView(top)
        root.addView(Ui.text(this, "Shuts the ticked apps completely. Nothing inside them is deleted. Untick any you want left open and it will remember.", 16f).apply { setPadding(dp(16), dp(4), dp(16), dp(6)) })
        status = Ui.text(this, "Looking…", 17f, bold = true).apply { setPadding(dp(16), 0, dp(16), dp(6)) }
        root.addView(status)
        val row = LinearLayout(this).apply { isBaselineAligned = false; setPadding(dp(12), 0, dp(12), dp(6)) }
        fun pick(label: String, color: Int, last: Boolean, on: (CloseLogic.App) -> Boolean) = row.addView(
            Ui.tile(this, label, color, 15f) { apps.forEach { if (on(it)) off.remove(it.pkg) else off.add(it.pkg) }; refresh() },
            LinearLayout.LayoutParams(0, dp(54), 1f).apply { setMargins(0, 0, if (last) 0 else dp(6), 0) })
        pick("Tick all", Ui.BLUE, false) { true }
        pick("Google only", Ui.GREEN, false) { it.google }
        pick("Untick all", Ui.LINE, true) { false }
        root.addView(row)
        root.addView(RecyclerView(this).apply { layoutManager = LinearLayoutManager(context); adapter = this@CloseActivity.adapter }, LinearLayout.LayoutParams(-1, 0, 1f))
        goBtn = Ui.solid(this, "", Ui.ORANGE, 18f) { start() }
        root.addView(goBtn, LinearLayout.LayoutParams(-1, dp(68)).apply { setMargins(dp(12), dp(6), dp(12), dp(12)) })
        setContentView(root)
        load(intent.getBooleanExtra(CacheActivity.EXTRA_FINISHED, false))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(CacheActivity.EXTRA_FINISHED, false)) load(true)
    }

    private fun load(finished: Boolean) {
        lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) { openApps() }
            apps = found
            refresh()
            if (finished) report()
        }
    }

    /** Android marks an app "stopped" once it is force stopped, so everything without that mark may be running. */
    private fun openApps(): List<CloseLogic.App> {
        val inUse = inUse()
        return CloseLogic.sort(packageManager.getInstalledApplications(0).filter {
            it.enabled && CloseLogic.belongs(it.packageName, packageManager.getLaunchIntentForPackage(it.packageName) != null, it.flags and ApplicationInfo.FLAG_STOPPED != 0, inUse)
        }.map { CloseLogic.App(it.packageName, packageManager.getApplicationLabel(it).toString(), CloseLogic.isGoogle(it.packageName)) })
    }

    /** Closing these would take away the home screen, the keyboard, phone calls or a helper you rely on. */
    private fun inUse(): Set<String> {
        val out = hashSetOf(packageName)
        packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName?.let { out.add(it) }
        fun setting(k: String) = Settings.Secure.getString(contentResolver, k).orEmpty()
        ComponentName.unflattenFromString(setting(Settings.Secure.DEFAULT_INPUT_METHOD))?.let { out.add(it.packageName) }
        setting(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).split(':').forEach { s -> ComponentName.unflattenFromString(s)?.let { out.add(it.packageName) } }
        getSystemService(TelecomManager::class.java)?.defaultDialerPackage?.let { out.add(it) }
        return out
    }

    private fun picked() = apps.filter { it.pkg !in off }

    private fun start() {
        val p = picked().map { it.pkg }
        if (p.isEmpty()) { say("Tick the apps you want closed first."); return }
        val svc = CacheCleanerService.instance
        if (svc == null) { setUp(p); return }
        AlertDialog.Builder(this)
            .setTitle("Close ${p.size} app(s)?")
            .setMessage("Save anything you're working on first.\n\nYour phone will open each app's settings and press \"Force stop\" by itself. Don't touch the screen until it comes back here. To stop early, press Home.\n\nA closed app won't ring alarms or show messages until you open it again.")
            .setPositiveButton("Close them") { _, _ -> svc.start(p, close = true) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun setUp(p: List<String>) {
        val b = AlertDialog.Builder(this)
            .setTitle("One-time setup")
            .setMessage("To press \"Force stop\" for you, turn on Personal Cleaner in Accessibility:\n\n1. Tap Open setting\n2. Tap Personal Cleaner (may be under \"Downloaded apps\" or \"Installed services\")\n3. Switch it on and tap Allow\n4. Come back here and tap the orange button again\n\nIt's the same switch Clear app cache uses.")
            .setPositiveButton("Open setting") { _, _ -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .setNegativeButton("Cancel", null)
        // From Android 14 an app may only do this to itself.
        if (Build.VERSION.SDK_INT < 34) b.setNeutralButton("Quick close") { _, _ ->
            val am = getSystemService(ActivityManager::class.java)
            p.forEach { am.killBackgroundProcesses(it) }
            say("Asked Android to close ${p.size} apps. This is the weaker way, so some may start again.")
        }
        b.show()
    }

    private fun report() {
        val r = CacheCleanerService.lastClose ?: return
        CacheCleanerService.lastClose = null
        val tried = r.cleaned + r.skipped
        val open = apps.filter { it.pkg in tried }   // looked at again, so this is what really happened
        val msg = buildString {
            append("Closed: ${tried.size - open.size}\nStill open: ${open.size}")
            if (open.isNotEmpty()) append("\n\n" + open.take(8).joinToString("\n") { it.label } + if (open.size > 8) "\nand ${open.size - 8} more" else "")
            if (r.stoppedByUser) append("\n\nStopped early because you left Settings.")
            else if (open.any { it.google }) append("\n\nAndroid starts some Google apps again by itself.")
        }
        AlertDialog.Builder(this).setTitle("Done").setMessage(msg).setPositiveButton("OK", null).show()
    }

    private fun refresh() {
        prefs.edit().putStringSet("leave", HashSet(off)).apply()
        adapter.notifyDataSetChanged()
        status.text = "${apps.size} apps may be running (${apps.count { it.google }} from Google)"
        goBtn.text = "Close ${picked().size} app(s)"
    }

    inner class Adapter : RecyclerView.Adapter<VH>() {
        override fun getItemCount() = apps.size
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(LinearLayout(p.context))
        override fun onBindViewHolder(h: VH, pos: Int) = h.bind(apps[pos])
    }

    inner class VH(private val box: LinearLayout) : RecyclerView.ViewHolder(box) {
        private val icon = ImageView(box.context)
        private val name = Ui.text(box.context, "", 18f, bold = true)
        private val who = Ui.text(box.context, "Google", 16f, Ui.GREEN)
        private val check = Ui.text(box.context, "", 22f, Ui.INK, true).apply { gravity = Gravity.CENTER }
        init {
            box.gravity = Gravity.CENTER_VERTICAL
            box.setPadding(dp(12), dp(8), dp(12), dp(8))
            box.layoutParams = RecyclerView.LayoutParams(-1, dp(72))
            box.addView(icon, LinearLayout.LayoutParams(dp(44), dp(44)))
            val col = LinearLayout(box.context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0); addView(name); addView(who) }
            box.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(check, LinearLayout.LayoutParams(dp(44), dp(44)))
        }
        fun bind(a: CloseLogic.App) {
            val on = a.pkg !in off
            name.text = a.label
            who.visibility = if (a.google) android.view.View.VISIBLE else android.view.View.GONE
            icon.setImageDrawable(try { packageManager.getApplicationIcon(a.pkg) } catch (e: Exception) { null })
            check.text = if (on) "✓" else ""
            check.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (on) Ui.YELLOW else Ui.PANEL); setStroke(dp(3), Ui.WHITE) }
            box.contentDescription = "${a.label}, ${if (on) "will be closed" else "left open"}"
            box.setOnClickListener { if (on) off.add(a.pkg) else off.remove(a.pkg); refresh() }
        }
    }

    private fun dp(v: Int) = Ui.dp(this, v)
    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
