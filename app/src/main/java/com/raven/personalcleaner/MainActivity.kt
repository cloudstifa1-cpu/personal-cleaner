package com.raven.personalcleaner

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {

    private val YELLOW = Color.parseColor("#FFD54F")
    private val BLUE = Color.parseColor("#1565C0")
    private val RED = Color.parseColor("#C62828")
    private val GREEN = Color.parseColor("#2E7D32")
    private val PANEL = Color.parseColor("#1A1A1A")

    private lateinit var menuPanel: View
    private lateinit var busyPanel: View
    private lateinit var busyText: TextView
    private lateinit var resultsPanel: View
    private lateinit var summary: TextView
    private lateinit var actionBtn: Button
    private lateinit var list: RecyclerView
    private lateinit var strictBtns: List<Button>

    private var strictness = 6
    private var groups: MutableList<Group> = ArrayList()
    private var trashMode = false
    private var pendingMedia: List<Item> = emptyList()
    private var pendingKind: Kind? = null
    private var pendingAction: (() -> Unit)? = null

    private val thumbs = object : LruCache<Long, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()) {
        override fun sizeOf(key: Long, value: Bitmap) = value.byteCount / 1024
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.all { it }) pendingAction?.invoke()
        else say("Permission needed to see your photos and videos.")
        pendingAction = null
    }

    private val trashLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            removeFromList(pendingMedia)
            say(if (trashMode) "Restored ${pendingMedia.size} item(s)." else "Moved ${pendingMedia.size} item(s) to trash.")
        } else say("Nothing was changed.")
        pendingMedia = emptyList()
    }

    // ---------------- UI ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        root.addView(text("Personal Cleaner", 28f, YELLOW, bold = true).apply { setPadding(dp(16), dp(16), dp(16), dp(4)) })
        root.addView(text("Finds duplicates. Deletes nothing unless YOU pick it and confirm.", 16f).apply { setPadding(dp(16), 0, dp(16), dp(12)) })

        // Menu
        val menu = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), dp(16)) }
        menu.addView(bigButton("📷  Exact duplicate photos", BLUE) { scan(Kind.PHOTO, false) })
        menu.addView(bigButton("🖼  Look-alike photos", BLUE) { scan(Kind.PHOTO, true) })
        menu.addView(text("How alike must look-alike photos be?", 17f).apply { setPadding(0, dp(8), 0, dp(4)) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val opts = listOf("Very close" to 3, "Close" to 6, "Loose" to 10)
        strictBtns = opts.map { (label, v) ->
            Button(this).apply {
                text = label; textSize = 16f; isAllCaps = false; setTextColor(Color.WHITE)
                setOnClickListener { strictness = v; paintStrict() }
                row.addView(this, LinearLayout.LayoutParams(0, dp(56), 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
            }
        }
        paintStrict()
        menu.addView(row)
        menu.addView(bigButton("🎬  Duplicate videos", BLUE) { scan(Kind.VIDEO, false) })
        menu.addView(bigButton("📄  Duplicate files (downloads, docs, music…)", BLUE) { scan(Kind.FILE, false) })
        menu.addView(bigButton("🧹  Clean app cache", BLUE) { startActivity(Intent(this, CacheActivity::class.java)) })
        menu.addView(bigButton("♻  Trash — restore things", GREEN) { openTrash() })
        menu.addView(text(
            "Tip: tap a picture to tick it. Press and hold to open it full size.\n" +
                "Photos and videos go to the phone's trash for 30 days. Other files go to the folder Download/${Scanner.TRASH_DIR_NAME}.",
            15f).apply { setPadding(0, dp(16), 0, 0) })
        menuPanel = ScrollView(this).apply { addView(menu) }
        root.addView(menuPanel, LinearLayout.LayoutParams(-1, 0, 1f))

        // Busy
        busyText = text("", 18f).apply { gravity = Gravity.CENTER; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        busyPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE
            addView(ProgressBar(context).apply { isIndeterminate = true })
            addView(busyText)
        }
        root.addView(busyPanel, LinearLayout.LayoutParams(-1, 0, 1f))

        // Results
        val res = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, dp(8), dp(4)) }
        top.addView(smallButton("◀ Back", PANEL) { showMenu() })
        summary = text("", 16f).apply { setPadding(dp(10), 0, 0, 0) }
        top.addView(summary, LinearLayout.LayoutParams(0, -2, 1f))
        res.addView(top)
        list = RecyclerView(this).apply {
            setPadding(dp(4), 0, dp(4), 0)
            val glm = GridLayoutManager(context, 3)
            glm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(p: Int) = if (this@MainActivity.adapter.rows[p] is Row.Header) 3 else 1
            }
            layoutManager = glm
            adapter = this@MainActivity.adapter
        }
        res.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        actionBtn = bigButton("", RED) { onAction() }
        res.addView(actionBtn, LinearLayout.LayoutParams(-1, dp(68)).apply { setMargins(dp(12), dp(6), dp(12), dp(12)) })
        resultsPanel = res
        root.addView(resultsPanel, LinearLayout.LayoutParams(-1, 0, 1f))

        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (menuPanel.visibility == View.VISIBLE) finish() else if (busyPanel.visibility != View.VISIBLE) showMenu()
            }
        })
    }

    private fun paintStrict() {
        val vals = listOf(3, 6, 10)
        strictBtns.forEachIndexed { i, b -> b.background = round(if (vals[i] == strictness) YELLOW else PANEL)
            b.setTextColor(if (vals[i] == strictness) Color.BLACK else Color.WHITE) }
    }

    private fun showMenu() { menuPanel.visibility = View.VISIBLE; busyPanel.visibility = View.GONE; resultsPanel.visibility = View.GONE }
    private fun showBusy(msg: String) { menuPanel.visibility = View.GONE; busyPanel.visibility = View.VISIBLE; resultsPanel.visibility = View.GONE; busyText.text = msg }
    private fun showResults() { menuPanel.visibility = View.GONE; busyPanel.visibility = View.GONE; resultsPanel.visibility = View.VISIBLE; refresh() }

    // ---------------- Permissions ----------------

    private fun withAccess(kind: Kind, action: () -> Unit) {
        if (kind == Kind.FILE) {
            if (Environment.isExternalStorageManager()) { action(); return }
            AlertDialog.Builder(this)
                .setTitle("Allow access to all files")
                .setMessage("To find duplicate documents, downloads and music, Android needs you to switch on \"Allow access to manage all files\" for Personal Cleaner. Then come back and tap the button again.")
                .setPositiveButton("Open setting") { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                    } catch (e: Exception) { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                }
                .setNegativeButton("Cancel", null).show()
            return
        }
        val perms = if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        if (perms.all { checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }) action()
        else { pendingAction = action; permLauncher.launch(perms) }
    }

    // ---------------- Scanning ----------------

    private fun scan(kind: Kind, lookAlike: Boolean) = withAccess(kind) {
        trashMode = false
        showBusy("Getting your list…")
        val strict = strictness
        lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) {
                val s = Scanner(contentResolver) { msg -> runOnUiThread { busyText.text = msg } }
                val items = s.load(kind)
                runOnUiThread { busyText.text = "Found ${items.size} items. Checking…" }
                if (lookAlike) s.lookAlikes(items, strict) else s.exactDuplicates(items)
            }
            groups = found.toMutableList()
            if (groups.isEmpty()) { showMenu(); say("No duplicates found. 👍") } else showResults()
        }
    }

    private fun openTrash() = withAccess(Kind.PHOTO) {
        trashMode = true
        showBusy("Opening trash…")
        lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) { loadTrash() }
            groups = if (items.isEmpty()) ArrayList() else mutableListOf(Group(items.toMutableList()))
            if (groups.isEmpty()) { showMenu(); say("Trash is empty.") } else showResults()
        }
    }

    private fun loadTrash(): List<Item> {
        val out = ArrayList<Item>()
        for ((uri, kind) in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Kind.PHOTO, MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Kind.VIDEO)) {
            val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY) }
            val proj = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
            try {
                contentResolver.query(uri, proj, args, null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        out.add(Item(id, ContentUris.withAppendedId(uri, id), c.getString(1) ?: "", c.getLong(2), c.getLong(3), null, "Phone trash", kind))
                    }
                }
            } catch (_: Exception) { }
        }
        if (Environment.isExternalStorageManager()) {
            trashDir().listFiles()?.forEach { f ->
                if (f.isFile) out.add(Item(-1, Uri.fromFile(f), f.name, f.length(), f.lastModified() / 1000, f.absolutePath, "File trash", Kind.FILE))
            }
        }
        return out
    }

    // ---------------- Delete / restore ----------------

    private fun selected() = groups.flatMap { g -> g.items.filter { it.checked } }

    private fun onAction() {
        val sel = selected()
        if (sel.isEmpty()) { say(if (trashMode) "Tick what you want back first." else "Tick the copies you want gone first."); return }
        if (trashMode) { restore(sel); return }
        val wholeGroups = groups.count { g -> g.items.all { it.checked } }
        val warn = if (wholeGroups > 0) "\n\n⚠ In $wholeGroups group(s) you ticked EVERY copy, so no copy will be kept." else ""
        val media = sel.count { it.kind != Kind.FILE }
        val files = sel.size - media
        val where = buildString {
            if (media > 0) append("\n• $media photo/video(s) go to the phone's trash (kept 30 days, restore from ♻ Trash).")
            if (files > 0) append("\n• $files file(s) go to Download/${Scanner.TRASH_DIR_NAME}.")
        }
        AlertDialog.Builder(this)
            .setTitle("Remove ${sel.size} item(s)? (${mb(sel.sumOf { it.size })})")
            .setMessage(where.trim() + warn)
            .setPositiveButton("Yes, remove") { _, _ -> remove(sel) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun remove(sel: List<Item>) {
        val files = sel.filter { it.kind == Kind.FILE }
        if (files.isNotEmpty()) {
            val moved = files.filter { moveToFileTrash(it) }
            removeFromList(moved)
            if (moved.size < files.size) say("${files.size - moved.size} file(s) couldn't be moved.")
        }
        val media = sel.filter { it.kind != Kind.FILE }
        if (media.isNotEmpty()) {
            pendingMedia = media
            val pi = MediaStore.createTrashRequest(contentResolver, media.map { it.uri }, true)
            trashLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        } else if (files.isNotEmpty()) say("Moved ${files.size} file(s) to the trash folder.")
    }

    private fun restore(sel: List<Item>) {
        val files = sel.filter { it.kind == Kind.FILE }
        val back = files.filter { restoreFile(it) }
        removeFromList(back)
        val media = sel.filter { it.kind != Kind.FILE }
        if (media.isNotEmpty()) {
            pendingMedia = media
            val pi = MediaStore.createTrashRequest(contentResolver, media.map { it.uri }, false)
            trashLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        } else say("Restored ${back.size} file(s).")
    }

    private fun trashDir() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), Scanner.TRASH_DIR_NAME).apply { mkdirs() }
    private fun ledger() = File(filesDir, "file_trash.txt")

    private fun moveToFileTrash(it: Item): Boolean {
        val src = File(it.path ?: return false)
        if (!src.exists()) return false
        var dest = File(trashDir(), src.name)
        var n = 1
        while (dest.exists()) dest = File(trashDir(), "${n++}_${src.name}")
        if (!src.renameTo(dest)) return false
        ledger().appendText("${dest.absolutePath}\t${src.absolutePath}\n")
        MediaScannerConnection.scanFile(this, arrayOf(src.absolutePath, dest.absolutePath), null, null)
        return true
    }

    private fun restoreFile(it: Item): Boolean {
        val src = File(it.path ?: return false)
        val lines = if (ledger().exists()) ledger().readLines() else emptyList()
        val orig = lines.lastOrNull { l -> l.startsWith(src.absolutePath + "\t") }?.substringAfter("\t")
        val dest = File(orig ?: File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), src.name).absolutePath)
        if (dest.exists()) return false
        dest.parentFile?.mkdirs()
        if (!src.renameTo(dest)) return false
        ledger().writeText(lines.filterNot { l -> l.startsWith(src.absolutePath + "\t") }.joinToString("") { "$it\n" })
        MediaScannerConnection.scanFile(this, arrayOf(dest.absolutePath, src.absolutePath), null, null)
        return true
    }

    private fun removeFromList(gone: List<Item>) {
        if (gone.isEmpty()) return
        val set = gone.toHashSet()
        groups.forEach { g -> g.items.removeAll { it in set } }
        groups.removeAll { g -> g.items.size < (if (trashMode) 1 else 2) }
        if (groups.isEmpty()) showMenu() else refresh()
    }

    // ---------------- List ----------------

    sealed class Row {
        class Header(val g: Group, val n: Int) : Row()
        class Tile(val g: Group, val item: Item, val best: Boolean) : Row()
    }

    private fun refresh() {
        val rows = ArrayList<Row>()
        groups.forEachIndexed { i, g ->
            rows.add(Row.Header(g, i + 1))
            g.items.forEachIndexed { j, it -> rows.add(Row.Tile(g, it, j == 0 && !trashMode)) }
        }
        adapter.rows = rows
        adapter.notifyDataSetChanged()
        updateBar()
    }

    private fun updateBar() {
        val sel = selected()
        if (trashMode) {
            summary.text = "Trash: ${groups.sumOf { it.items.size }} item(s)"
            actionBtn.text = "Restore ${sel.size} selected"
            actionBtn.background = round(GREEN)
        } else {
            summary.text = "${groups.size} group(s) of duplicates"
            actionBtn.text = "Remove ${sel.size} selected (${mb(sel.sumOf { it.size })})"
            actionBtn.background = round(RED)
        }
    }

    private val adapter = Adapter()

    inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var rows: List<Row> = emptyList()
        override fun getItemCount() = rows.size
        override fun getItemViewType(p: Int) = if (rows[p] is Row.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder =
            if (type == 0) HeaderVH(LinearLayout(parent.context)) else TileVH(LinearLayout(parent.context))

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            when (val r = rows[p]) {
                is Row.Header -> (h as HeaderVH).bind(r)
                is Row.Tile -> (h as TileVH).bind(r)
            }
        }
    }

    inner class HeaderVH(val box: LinearLayout) : RecyclerView.ViewHolder(box) {
        val title = text("", 17f, YELLOW, bold = true)
        val pick = smallButton("Tick extras (keep biggest)", BLUE) {}
        val clear = smallButton("Untick all", PANEL) {}
        init {
            box.orientation = LinearLayout.VERTICAL
            box.setPadding(dp(8), dp(14), dp(8), dp(4))
            box.layoutParams = RecyclerView.LayoutParams(-1, -2)
            box.addView(title)
            val r = LinearLayout(box.context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
            r.addView(pick, LinearLayout.LayoutParams(0, dp(52), 1.4f).apply { setMargins(0, 0, dp(6), 0) })
            r.addView(clear, LinearLayout.LayoutParams(0, dp(52), 1f))
            box.addView(r)
        }
        fun bind(r: Row.Header) {
            val g = r.g
            if (trashMode) {
                title.text = "Items in trash — tick to restore"
                pick.text = "Tick all"
                pick.setOnClickListener { g.items.forEach { it.checked = true }; refresh() }
            } else {
                title.text = "Group ${r.n} · ${g.items.size} copies · extras use ${mb(g.items.drop(1).sumOf { it.size })}"
                pick.text = "Tick extras (keep biggest)"
                pick.setOnClickListener { g.items.forEachIndexed { i, it -> it.checked = i > 0 }; refresh() }
            }
            clear.setOnClickListener { g.items.forEach { it.checked = false }; refresh() }
        }
    }

    inner class TileVH(val box: LinearLayout) : RecyclerView.ViewHolder(box) {
        val frame = FrameLayout(box.context)
        val img = object : ImageView(box.context) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, w)
        }.apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(PANEL) }
        val ext = text("", 16f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }
        val check = text("", 22f, Color.BLACK, bold = true).apply { gravity = Gravity.CENTER }
        val tag = text("BIGGEST", 12f, Color.BLACK, bold = true).apply { setPadding(dp(4), dp(1), dp(4), dp(1)); background = round(YELLOW) }
        val label = text("", 13f).apply { maxLines = 2 }
        init {
            box.orientation = LinearLayout.VERTICAL
            box.setPadding(dp(3), dp(3), dp(3), dp(6))
            box.layoutParams = RecyclerView.LayoutParams(-1, -2)
            frame.addView(img, FrameLayout.LayoutParams(-1, -2))
            frame.addView(ext, FrameLayout.LayoutParams(-1, -1))
            frame.addView(check, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.END).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            frame.addView(tag, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            box.addView(frame)
            box.addView(label)
        }
        fun bind(r: Row.Tile) {
            val it = r.item
            label.text = "${mb(it.size)} · ${it.folder.trimEnd('/').ifEmpty { "Main" }}\n${it.name}"
            tag.visibility = if (r.best) View.VISIBLE else View.GONE
            paintCheck(it)
            frame.setOnClickListener { _ -> it.checked = !it.checked; paintCheck(it); updateBar() }
            frame.setOnLongClickListener { _ -> openItem(it); true }
            img.setImageBitmap(null)
            ext.text = ""
            if (it.kind == Kind.FILE) { ext.text = it.name.substringAfterLast('.', "file").uppercase().take(5); return }
            val key = it.uri.hashCode().toLong() * 31 + it.id
            thumbs.get(key)?.let { b -> img.setImageBitmap(b); return }
            img.tag = key
            lifecycleScope.launch {
                val b = withContext(Dispatchers.IO) {
                    try { contentResolver.loadThumbnail(it.uri, Size(240, 240), null) } catch (e: Exception) { null }
                }
                if (b != null) thumbs.put(key, b)
                if (img.tag == key) { if (b != null) img.setImageBitmap(b) else ext.text = "?" }
            }
        }
        private fun paintCheck(it: Item) {
            check.text = if (it.checked) "✓" else ""
            check.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (it.checked) YELLOW else Color.argb(140, 0, 0, 0))
                setStroke(dp(3), Color.WHITE)
            }
            frame.foreground = if (it.checked) GradientDrawable().apply { setStroke(dp(4), YELLOW) } else null
        }
    }

    private fun openItem(it: Item) {
        try {
            val uri = if (it.kind == Kind.FILE && it.path != null && it.id < 0) return say("Restore it first to open it.") else it.uri
            val type = contentResolver.getType(uri) ?: "*/*"
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) { say("No app can open this.") }
    }

    // ---------------- Helpers ----------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun mb(b: Long) = if (b >= 1_000_000_000) "%.2f GB".format(b / 1e9) else "%.1f MB".format(b / 1e6)
    private fun round(c: Int) = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(c) }

    private fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun bigButton(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label; textSize = 19f; isAllCaps = false; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
        background = round(color); gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(-1, dp(68)).apply { setMargins(0, dp(6), 0, dp(6)) }
        setOnClickListener { onClick() }
    }

    private fun smallButton(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label; textSize = 15f; isAllCaps = false; setTextColor(Color.WHITE); background = round(color)
        setPadding(dp(12), 0, dp(12), 0)
        setOnClickListener { onClick() }
    }
}
