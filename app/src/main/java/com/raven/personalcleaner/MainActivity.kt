package com.raven.personalcleaner

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {

    /** FOUND = scan results, SORTED = copies already moved to folders, TRASH = the trash. */
    enum class Mode { FOUND, SORTED, TRASH }

    private lateinit var menuPanel: View
    private lateinit var busyPanel: View
    private lateinit var busyText: TextView
    private lateinit var resultsPanel: View
    private lateinit var summary: TextView
    private lateinit var leftBtn: Button
    private lateinit var rightBtn: Button
    private lateinit var list: RecyclerView
    private lateinit var levelBtns: List<Button>
    private lateinit var levelHint: TextView
    private lateinit var sortBtns: List<Button>

    private var level = Level.EXACT
    private var sortBy = SortBy.NEWEST
    private var groups: MutableList<Group> = ArrayList()
    private var mode = Mode.FOUND
    private var pendingMedia: List<Item> = emptyList()
    private var pendingWord = ""
    private var pendingAction: (() -> Unit)? = null
    private var work: Job? = null

    private val mover by lazy {
        FileMover(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), File(filesDir, "file_trash.txt")) { files ->
            MediaScannerConnection.scanFile(applicationContext, files.map { it.absolutePath }.toTypedArray(), null, null)
        }
    }

    private val thumbs = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }
    private val twoAtATime = Semaphore(2) // drawing many documents at once would fill a small phone's memory

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.all { it }) pendingAction?.invoke()
        else say("Permission needed to see your photos and videos.")
        pendingAction = null
    }

    private val mediaLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            removeFromList(pendingMedia)
            say("$pendingWord ${pendingMedia.size} item(s).")
        } else say("The pictures and videos were not changed.")
        pendingMedia = emptyList()
    }

    // ---------------- UI ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG) }

        // Menu
        val menu = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(24)) }
        menu.addView(text("Personal Cleaner", 30f, bold = true))
        menu.addView(text("Finds copies. Deletes nothing unless you pick it and say yes.", 16f))

        menu.addView(section("How alike?", Ui.YELLOW))
        val row = LinearLayout(this)
        levelBtns = Level.values().map { l ->
            Ui.solid(this, l.label, Ui.PANEL, 14f) { level = l; paintLevel() }.also {
                it.setPadding(0, 0, 0, 0)
                row.addView(it, LinearLayout.LayoutParams(0, dp(56), if (l == Level.VERY_CLOSE) 1.35f else 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
            }
        }
        menu.addView(row)
        levelHint = text("", 16f).apply { setPadding(dp(2), dp(8), 0, 0); minLines = 3 }
        menu.addView(levelHint)
        paintLevel()

        menu.addView(section("Find copies in", Ui.BLUE))
        val kinds = Kind.values().map { k -> Ui.tile(this, k.label, k.color, 18f) { scan(k) } }
        kinds.chunked(2).forEach { pair -> menu.addView(pairRow(pair)) }

        menu.addView(section("Clean up", Ui.GREEN))
        menu.addView(pairRow(listOf(
            Ui.tile(this, "Sorted copies", Ui.PURPLE, 18f) { openSorted() },
            Ui.tile(this, "Trash", Ui.ORANGE, 18f) { openTrash() })))
        menu.addView(pairRow(listOf(Ui.tile(this, "Clear app cache", Ui.GREEN, 18f) { startActivity(Intent(this, CacheActivity::class.java)) },
            Ui.tile(this, "Close all apps", Ui.BLUE, 18f) { startActivity(Intent(this, CloseActivity::class.java)) })))
        menuPanel = ScrollView(this).apply { addView(menu) }
        root.addView(menuPanel, LinearLayout.LayoutParams(-1, 0, 1f))

        // Busy
        busyText = text("", 18f).apply { gravity = Gravity.CENTER; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        busyPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE
            addView(ProgressBar(context).apply { isIndeterminate = true })
            addView(busyText)
            addView(Ui.tile(context, "Stop", Ui.ORANGE, 18f) { stopWork() }, LinearLayout.LayoutParams(dp(140), dp(56)))
        }
        root.addView(busyPanel, LinearLayout.LayoutParams(-1, 0, 1f))

        // Results
        val res = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(6)) }
        top.addView(Ui.tile(this, "Back", Ui.YELLOW, 16f) { showMenu() }, LinearLayout.LayoutParams(dp(84), dp(50)))
        summary = text("", 17f, bold = true).apply { setPadding(dp(12), 0, 0, 0) }
        top.addView(summary, LinearLayout.LayoutParams(0, -2, 1f))
        res.addView(top)
        val sorts = LinearLayout(this).apply { setPadding(dp(6), 0, dp(6), dp(4)) }
        sortBtns = SortBy.values().map { s ->
            Ui.solid(this, s.label, Ui.PANEL, 14f) { sortBy = s; paintSort(); groups = Sorting.apply(groups, s, mode == Mode.FOUND); refresh(); list.scrollToPosition(0) }.also {
                it.setPadding(0, 0, 0, 0)
                sorts.addView(it, LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
            }
        }
        res.addView(sorts)
        list = RecyclerView(this).apply {
            setPadding(dp(4), 0, dp(4), 0)
            layoutManager = GridLayoutManager(context, 6).also { glm ->
                glm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(p: Int) = when (val r = this@MainActivity.adapter.rows[p]) {
                        is Row.Header -> 6
                        is Row.Tile -> if (r.item.kind == Kind.PHOTO || r.item.kind == Kind.VIDEO) 2 else 3 // documents get bigger pages
                    }
                }
            }
            adapter = this@MainActivity.adapter
        }
        res.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        val bottom = LinearLayout(this).apply { isBaselineAligned = false; setPadding(dp(8), dp(6), dp(8), dp(10)) }
        leftBtn = Ui.solid(this, "", Ui.PURPLE, 16f) { onLeft() }
        rightBtn = Ui.solid(this, "", Ui.ORANGE, 16f) { onRight() }
        bottom.addView(leftBtn, LinearLayout.LayoutParams(0, dp(66), 1f).apply { setMargins(0, 0, dp(8), 0) })
        bottom.addView(rightBtn, LinearLayout.LayoutParams(0, dp(66), 1f))
        res.addView(bottom)
        resultsPanel = res
        root.addView(resultsPanel, LinearLayout.LayoutParams(-1, 0, 1f))
        paintSort()

        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (menuPanel.visibility == View.VISIBLE) finish() else if (busyPanel.visibility == View.VISIBLE) stopWork() else showMenu()
            }
        })
    }

    private fun section(s: String, color: Int) = text(s, 19f, color, bold = true).apply { setPadding(0, dp(20), 0, dp(8)) }

    private fun pairRow(btns: List<View>) = LinearLayout(this).apply {
        isBaselineAligned = false
        btns.forEachIndexed { i, b ->
            addView(b, LinearLayout.LayoutParams(0, dp(64), 1f).apply { setMargins(if (i > 0) dp(8) else 0, 0, 0, dp(8)) })
        }
    }

    private fun paintLevel() {
        levelBtns.forEachIndexed { i, b -> Ui.fill(b, if (Level.values()[i] == level) Ui.YELLOW else Ui.PANEL) }
        levelHint.text = level.hint
    }

    private fun paintSort() = sortBtns.forEachIndexed { i, b -> Ui.fill(b, if (SortBy.values()[i] == sortBy) Ui.YELLOW else Ui.PANEL) }

    private fun showMenu() { menuPanel.visibility = View.VISIBLE; busyPanel.visibility = View.GONE; resultsPanel.visibility = View.GONE }
    private fun showBusy(msg: String) { menuPanel.visibility = View.GONE; busyPanel.visibility = View.VISIBLE; resultsPanel.visibility = View.GONE; busyText.text = msg }

    internal fun showGroups(found: List<Group>, m: Mode) {
        mode = m
        groups = Sorting.apply(found, sortBy, m == Mode.FOUND)
        menuPanel.visibility = View.GONE; busyPanel.visibility = View.GONE; resultsPanel.visibility = View.VISIBLE
        refresh(); list.scrollToPosition(0)
    }

    private var canStop = true
    private fun stopWork() {
        if (!canStop) { say("Almost done moving files. One moment."); return }
        work?.cancel(); showMenu(); say("Stopped.")
    }

    // ---------------- Permissions ----------------

    private fun allFiles() = Environment.isExternalStorageManager()

    private fun askAllFiles(why: String) {
        AlertDialog.Builder(this)
            .setTitle("Allow access to all files")
            .setMessage("$why Android needs you to switch on \"Allow access to manage all files\" for Personal Cleaner. Then come back and tap the button again.")
            .setPositiveButton("Open setting") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                } catch (e: Exception) { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun withAccess(kind: Kind, action: () -> Unit) {
        if (allFiles()) { action(); return }
        if (kind != Kind.PHOTO && kind != Kind.VIDEO) { askAllFiles("To find copies of documents, music and downloads,"); return }
        val perms = if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        if (perms.all { checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }) action()
        else { pendingAction = action; permLauncher.launch(perms) }
    }

    // ---------------- Scanning ----------------

    private fun scan(kind: Kind) = withAccess(kind) {
        showBusy("Getting your list…")
        if (kind == Kind.OTHER && level != Level.EXACT) say("Other files are always matched exactly.")
        val l = level
        work = lifecycleScope.launch {
            val job = coroutineContext
            val found = try { withContext(Dispatchers.IO) {
                val s = Scanner(contentResolver) { msg -> job.ensureActive(); runOnUiThread { busyText.text = msg } }
                val items = s.load(kind)
                runOnUiThread { busyText.text = "Found ${items.size} ${kind.label.lowercase()}. Checking…" }
                s.find(kind, items, l)
            } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                showMenu(); say("The search hit a problem and stopped. Nothing was changed. (${e.javaClass.simpleName})"); return@launch
            }
            if (found.isEmpty()) { showMenu(); say("No copies found in ${kind.label.lowercase()}.") } else showGroups(found, Mode.FOUND)
        }
    }

    private fun openTrash() = withAccess(Kind.PHOTO) {
        showBusy("Opening trash…")
        work = lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) { loadTrash() }
            // One section for each type.
            val g = Kind.values().mapNotNull { k -> items.filter { it.kind == k }.takeIf { it.isNotEmpty() }?.let { Group(it.toMutableList(), title = k.label) } }
            if (g.isEmpty()) { showMenu(); say("Trash is empty.") } else showGroups(g, Mode.TRASH)
        }
    }

    private fun openSorted() {
        if (!allFiles()) { askAllFiles("To use the sorted folders,"); return }
        showBusy("Opening sorted copies…")
        work = lifecycleScope.launch {
            val g = withContext(Dispatchers.IO) {
                mover.sorted().map { (dir, files) ->
                    val kind = Kind.values().firstOrNull { it.folder == dir.parentFile?.name } ?: Kind.OTHER
                    Group(files.map { fileItem(it, kind, dir.name) }.toMutableList(), title = dir.name)
                }
            }
            if (g.isEmpty()) { showMenu(); say("No sorted copies yet. Find copies first, then tap Sort into folders.") } else showGroups(g, Mode.SORTED)
        }
    }

    private fun fileItem(f: File, kind: Kind, folder: String) = Item(-1, Uri.fromFile(f), f.name, f.length(), f.lastModified() / 1000, f.absolutePath, folder, kind)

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
        if (allFiles()) mover.trashed().forEach { f -> out.add(fileItem(f, Kind.ofName(f.name), "Cleaner trash")) }
        return out
    }

    // ---------------- The two bottom buttons ----------------

    private fun selected() = groups.flatMap { g -> g.items.filter { it.checked } }

    private fun onLeft() {
        val sel = selected()
        when (mode) {
            Mode.FOUND -> sortIntoFolders(sel)
            Mode.SORTED -> if (sel.isEmpty()) say("Tick what you want put back first.") else fileWork(sel, "Put back") { mover.restore(it) }
            Mode.TRASH -> if (sel.isEmpty()) say("Tick what you want back first.") else {
                fileWork(sel.filterNot { it.inPhoneTrash }, "Recovered") { mover.restore(it) }
                media(sel, "Recovered") { MediaStore.createTrashRequest(contentResolver, it, false) }
            }
        }
    }

    private fun onRight() {
        val sel = selected()
        if (sel.isEmpty()) { say(if (mode == Mode.FOUND) "Tick the copies you want gone first." else "Tick what you want deleted first."); return }
        if (mode == Mode.TRASH) {
            ask("Delete ${sel.size} item(s) forever?", "This frees ${mb(sel.sumOf { it.size })}. It can't be undone.", "Delete forever") {
                fileWork(sel.filterNot { it.inPhoneTrash }, "Deleted") { mover.deleteForever(it) }
                media(sel, "Deleted") { MediaStore.createDeleteRequest(contentResolver, it) }
            }
            return
        }
        val whole = if (mode == Mode.FOUND) groups.count { g -> g.items.all { it.checked } } else 0
        val warn = if (whole > 0) "\n\nWATCH OUT: in $whole group(s) you ticked EVERY copy, so no copy will be kept." else ""
        val phone = sel.count { it.inPhoneTrash }
        val where = buildString {
            append("You can get them back from Trash.")
            if (phone > 0) append(" The phone empties pictures and videos from its trash after 30 days.")
        }
        ask("Move ${sel.size} item(s) to trash? (${mb(sel.sumOf { it.size })})", where + warn, "Yes, delete") {
            fileWork(sel.filterNot { it.inPhoneTrash }, "Moved to trash:") { mover.trash(it) }
            media(sel, "Moved to trash:") { MediaStore.createTrashRequest(contentResolver, it, true) }
        }
    }

    /** Ticked copies, or every extra copy when nothing is ticked, go to numbered folders. The kept copy stays where it is. */
    internal fun toSort(): List<Pair<Kind, List<Item>>> {
        val any = selected().isNotEmpty()
        return groups.mapNotNull { g ->
            val pick = (if (any) g.items.filter { it.checked } else g.extras()).filter { it.path != null }
            if (pick.isEmpty()) null else pick[0].kind to pick
        }
    }

    private fun sortIntoFolders(sel: List<Item>) {
        if (!allFiles()) { askAllFiles("To move copies into folders,"); return }
        val plan = toSort()
        if (plan.isEmpty()) return
        val n = plan.sumOf { it.second.size }
        val every = groups.count { g -> g.items.all { it.checked } }
        ask("Sort $n copies into ${plan.size} folder(s)?",
            (if (sel.isEmpty()) "The copy marked KEEP in each group stays where it is. The others move" else "The copies you ticked move") +
                " to folders like \"${plan[0].first.folder} Duplicate 1\". Nothing is deleted. Look them over in Sorted copies." +
                (if (every > 0) "\n\nIn $every group(s) you ticked every copy, so all of them will move." else ""), "Sort them") {
            busyWork("Sorting copies into folders…") {
                val gone = HashSet<Item>()
                for ((kind, items) in plan) {
                    val moved = mover.sortInto(kind.folder, items.map { File(it.path!!) }).toSet()
                    gone.addAll(items.filter { File(it.path!!) in moved })
                }
                gone.toList() to "Sorted ${gone.size} copies. Find them in Sorted copies." + if (gone.size < n) " ${n - gone.size} couldn't be moved." else ""
            }
        }
    }

    private fun ask(title: String, msg: String, yes: String, go: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton(yes) { _, _ -> go() }.setNegativeButton("Cancel", null).show()
    }

    /** Moves files off the main thread so the screen doesn't freeze. */
    private fun busyWork(msg: String, run: () -> Pair<List<Item>, String>) {
        showBusy(msg); canStop = false
        work = lifecycleScope.launch {
            try {
                val (gone, note) = withContext(Dispatchers.IO) { run() }
                busyPanel.visibility = View.GONE; resultsPanel.visibility = View.VISIBLE
                removeFromList(gone); say(note)
            } catch (e: Exception) {
                busyPanel.visibility = View.GONE; resultsPanel.visibility = View.VISIBLE
                say("Something went wrong moving files. Scan again to see where things are.")
            } finally { canStop = true }
        }
    }

    private fun fileWork(items: List<Item>, word: String, one: (File) -> Boolean) {
        if (items.isEmpty()) return
        busyWork("Working…") {
            val done = items.filter { it.path != null && one(File(it.path)) }
            done to "$word ${done.size} item(s)." + if (done.size < items.size) " ${items.size - done.size} couldn't be changed." else ""
        }
    }

    private fun media(sel: List<Item>, word: String, request: (List<Uri>) -> PendingIntent) {
        val m = sel.filter { it.inPhoneTrash }.take(1000)
        if (m.isEmpty()) return
        pendingMedia = m; pendingWord = word
        mediaLauncher.launch(IntentSenderRequest.Builder(request(m.map { it.uri }).intentSender).build())
    }

    private fun removeFromList(gone: List<Item>) {
        if (gone.isEmpty()) return
        val set = gone.toHashSet()
        groups.forEach { g -> g.items.removeAll { it in set } }
        groups.removeAll { g -> g.items.size < (if (mode == Mode.FOUND) 2 else 1) }
        if (groups.isEmpty()) showMenu() else refresh()
    }

    // ---------------- List ----------------

    sealed class Row {
        class Header(val g: Group, val n: Int) : Row()
        class Tile(val item: Item, val keep: Boolean) : Row()
    }

    private fun refresh() {
        val rows = ArrayList<Row>()
        groups.forEachIndexed { i, g ->
            rows.add(Row.Header(g, i + 1))
            g.items.forEach { rows.add(Row.Tile(it, it === g.keep && mode == Mode.FOUND)) }
        }
        adapter.rows = rows
        adapter.notifyDataSetChanged()
        updateBar()
    }

    private fun updateBar() {
        val sel = selected()
        val n = groups.sumOf { it.items.size }
        val size = if (sel.isEmpty()) "" else "\n${mb(sel.sumOf { it.size })}"
        when (mode) {
            Mode.FOUND -> {
                summary.text = "${groups.size} group(s) of copies"
                leftBtn.text = if (sel.isEmpty()) "Sort all copies\ninto folders" else "Sort ${sel.size} ticked\ninto folders"
                rightBtn.text = "Delete ${sel.size} ticked$size"
                Ui.fill(leftBtn, Ui.PURPLE)
            }
            Mode.SORTED -> {
                summary.text = "Sorted copies: $n"
                leftBtn.text = "Put back ${sel.size}"; rightBtn.text = "Delete ${sel.size} ticked$size"
                Ui.fill(leftBtn, Ui.GREEN)
            }
            Mode.TRASH -> {
                summary.text = "Trash: $n item(s)"
                leftBtn.text = "Recover ${sel.size}"; rightBtn.text = "Delete ${sel.size} forever$size"
                Ui.fill(leftBtn, Ui.GREEN)
            }
        }
    }

    private val adapter = Adapter()

    inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var rows: List<Row> = emptyList()
        override fun getItemCount() = rows.size
        override fun getItemViewType(p: Int) = when (val r = rows[p]) {
            is Row.Header -> 0
            is Row.Tile -> if (r.item.kind == Kind.PHOTO || r.item.kind == Kind.VIDEO) 1 else 2
        }

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder =
            if (type == 0) HeaderVH(LinearLayout(parent.context)) else TileVH(LinearLayout(parent.context), page = type == 2)

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            when (val r = rows[p]) {
                is Row.Header -> (h as HeaderVH).bind(r)
                is Row.Tile -> (h as TileVH).bind(r)
            }
        }
    }

    inner class HeaderVH(val box: LinearLayout) : RecyclerView.ViewHolder(box) {
        val title = text("", 18f, Ui.YELLOW, bold = true)
        val sub = text("", 15f)
        val pick = Ui.tile(this@MainActivity, "", Ui.BLUE, 15f) {}
        val clear = Ui.tile(this@MainActivity, "Untick all", Ui.LINE, 15f) {}
        init {
            box.orientation = LinearLayout.VERTICAL
            box.setPadding(dp(8), dp(16), dp(8), dp(6))
            box.layoutParams = RecyclerView.LayoutParams(-1, -2)
            box.addView(title); box.addView(sub)
            val r = LinearLayout(box.context).apply { setPadding(0, dp(6), 0, 0) }
            r.addView(pick, LinearLayout.LayoutParams(0, dp(50), 1.3f).apply { setMargins(0, 0, dp(8), 0) })
            r.addView(clear, LinearLayout.LayoutParams(0, dp(50), 1f))
            box.addView(r)
        }
        fun bind(r: Row.Header) {
            val g = r.g
            if (mode == Mode.FOUND) {
                title.text = "${g.items[0].kind.label} ${r.n}: ${g.items.size} copies"
                sub.text = listOfNotNull(g.title, "extras use ${mb(g.extras().sumOf { it.size })}").joinToString(" · ")
                pick.text = "Tick the extras"
                pick.setOnClickListener { g.items.forEach { it.checked = it !== g.keep }; refresh() }
            } else {
                title.text = g.title
                sub.text = "${g.items.size} item(s) · ${mb(g.items.sumOf { it.size })}"
                pick.text = "Tick all"
                pick.setOnClickListener { g.items.forEach { it.checked = true }; refresh() }
            }
            clear.setOnClickListener { g.items.forEach { it.checked = false }; refresh() }
        }
    }

    inner class TileVH(val box: LinearLayout, private val page: Boolean) : RecyclerView.ViewHolder(box) {
        val frame = FrameLayout(box.context)
        val img = object : ImageView(box.context) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w,
                if (page) MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w) * 13 / 10, MeasureSpec.EXACTLY) else w)
        }.apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Ui.PANEL) }
        val ext = text("", 18f, bold = true).apply { gravity = Gravity.CENTER }
        val check = text("", 22f, Ui.INK, bold = true).apply { gravity = Gravity.CENTER }
        val tag = text("KEEP", 13f, Ui.INK, bold = true).apply { setPadding(dp(8), dp(2), dp(8), dp(2)); background = Ui.round(context, Ui.GREEN, 6) }
        val label = text("", 14f).apply { maxLines = 4 }
        val view = Ui.tile(this@MainActivity, "View", Ui.BLUE, 15f) {}
        init {
            box.orientation = LinearLayout.VERTICAL
            box.setPadding(dp(4), dp(4), dp(4), dp(8))
            box.layoutParams = RecyclerView.LayoutParams(-1, -2)
            frame.addView(img, FrameLayout.LayoutParams(-1, -2))
            frame.addView(ext, FrameLayout.LayoutParams(-1, -1))
            frame.addView(check, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.TOP or Gravity.END).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) })
            frame.addView(tag, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) })
            box.addView(frame)
            box.addView(label)
            box.addView(view, LinearLayout.LayoutParams(-1, dp(46)).apply { setMargins(0, dp(4), 0, 0) })
        }
        fun bind(r: Row.Tile) {
            val it = r.item
            val day = android.text.format.DateFormat.getMediumDateFormat(this@MainActivity).format(it.date * 1000)
            label.text = "${it.name}\n$day · ${mb(it.size)}\n${it.folder.trimEnd('/').ifEmpty { "Main" }}"
            tag.visibility = if (r.keep) View.VISIBLE else View.GONE
            paintCheck(it)
            frame.contentDescription = it.name
            frame.setOnClickListener { _ -> it.checked = !it.checked; paintCheck(it); updateBar() }
            frame.setOnLongClickListener { _ -> look(it); true }
            view.setOnClickListener { _ -> look(it) }
            img.setImageBitmap(null)
            ext.text = ""
            val type = Kind.ext(it.name).uppercase().ifEmpty { "FILE" }.take(6)
            val key = it.uri.toString()
            img.tag = key
            thumbs.get(key)?.let { b -> img.setImageBitmap(b); return }
            if (it.kind == Kind.OTHER) { ext.text = type; return }
            lifecycleScope.launch {
                val b = twoAtATime.withPermit { if (img.tag == key) withContext(Dispatchers.IO) { face(it) } else null }
                if (b != null) thumbs.put(key, b)
                if (img.tag == key) { if (b != null) img.setImageBitmap(b) else ext.text = type }
            }
        }
        private fun paintCheck(it: Item) {
            check.text = if (it.checked) "✓" else ""
            check.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (it.checked) Ui.YELLOW else 0xB0000000.toInt())
                setStroke(dp(3), Ui.WHITE)
            }
            frame.foreground = if (it.checked) GradientDrawable().apply { setStroke(dp(4), Ui.YELLOW) } else null
        }
    }

    /** The picture on the tile: first page of a document, or the phone's own thumbnail. */
    private fun face(it: Item): Bitmap? = try {
        when {
            it.kind == Kind.DOC -> Pages.face(contentResolver, it, 420)
            it.id >= 0 -> contentResolver.loadThumbnail(it.uri, Size(240, 240), null)
            it.kind == Kind.PHOTO -> android.media.ThumbnailUtils.createImageThumbnail(File(it.path!!), Size(240, 240), null)
            it.kind == Kind.VIDEO -> android.media.ThumbnailUtils.createVideoThumbnail(File(it.path!!), Size(240, 240), null)
            it.kind == Kind.MUSIC -> android.media.ThumbnailUtils.createAudioThumbnail(File(it.path!!), Size(240, 240), null)
            else -> null
        }
    } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }

    private fun look(it: Item) { if (Viewer.canShow(it)) Viewer(this, it) { openItem(it) }.show() else openItem(it) }

    private fun openItem(it: Item) {
        if (it.id < 0) { say("Put it back first to open it in another app."); return }
        try {
            val type = contentResolver.getType(it.uri) ?: "*/*"
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(it.uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) { say("No app can open this.") }
    }

    // ---------------- Helpers ----------------

    private fun dp(v: Int) = Ui.dp(this, v)
    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun mb(b: Long) = when {
        b >= 1_000_000_000 -> "%.2f GB".format(b / 1e9)
        b >= 100_000 -> "%.1f MB".format(b / 1e6)
        else -> "${maxOf(1, b / 1000)} KB"
    }
    private fun text(s: String, size: Float, color: Int = Ui.WHITE, bold: Boolean = false) = Ui.text(this, s, size, color, bold)
}
