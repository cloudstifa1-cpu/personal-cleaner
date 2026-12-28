package com.raven.personalcleaner

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import java.io.InputStream
import java.security.MessageDigest

/** Finds duplicates. Never deletes anything — it only reports groups. */
class Scanner(private val cr: ContentResolver, private val progress: (String) -> Unit) {

    fun load(kind: Kind): List<Item> {
        val uri: Uri = when (kind) {
            Kind.PHOTO -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            Kind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            Kind.MUSIC -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            Kind.DOC, Kind.OTHER -> MediaStore.Files.getContentUri("external")
        }
        val proj = arrayListOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.RELATIVE_PATH,
        )
        val timed = kind == Kind.VIDEO || kind == Kind.MUSIC
        if (timed) proj.add(MediaStore.MediaColumns.DURATION)
        if (kind == Kind.MUSIC) { proj.add(MediaStore.MediaColumns.TITLE); proj.add(MediaStore.MediaColumns.ARTIST) }
        var sel = "${MediaStore.MediaColumns.SIZE} > 0"
        if (kind == Kind.DOC || kind == Kind.OTHER) {
            sel += " AND ${MediaStore.Files.FileColumns.MEDIA_TYPE} NOT IN (" +
                "${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}," +
                "${MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO}," +
                "${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})"
            // Folders and apps' nameless bits have no type. Documents are picked by their ending instead (.md often has no type).
            if (kind == Kind.OTHER) sel += " AND ${MediaStore.MediaColumns.MIME_TYPE} IS NOT NULL"
        }
        val out = ArrayList<Item>()
        cr.query(uri, proj.toTypedArray(), sel, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val path = c.getString(4)
                // Skip our own trash and sorted folders so those files aren't found again.
                if (path != null && FileMover.isOurs(path)) continue
                val name = c.getString(1) ?: path?.substringAfterLast('/') ?: "unnamed"
                // Every file lands in exactly one of Documents / Other files.
                if (kind == Kind.DOC && !Kind.isDoc(name)) continue
                if (kind == Kind.OTHER && Kind.isDoc(name)) continue
                if (path != null && java.io.File(path).isDirectory) continue // the phone's list holds folders too
                out.add(
                    Item(
                        id, ContentUris.withAppendedId(uri, id), name,
                        c.getLong(2), c.getLong(3), path, c.getString(5) ?: "", kind,
                        duration = if (timed) c.getLong(6) else 0,
                        title = if (kind == Kind.MUSIC) c.getString(7) ?: "" else "",
                        artist = if (kind == Kind.MUSIC) c.getString(8) ?: "" else "",
                    )
                )
            }
        }
        return out
    }

    fun find(kind: Kind, items: List<Item>, level: Level): List<Group> = when {
        kind == Kind.DOC -> documents(items, level)
        level == Level.EXACT || kind == Kind.OTHER -> exactDuplicates(items)
        kind == Kind.PHOTO -> lookAlikes(items, Match.pictureLimit(level))
        kind == Kind.VIDEO -> videos(items, level)
        else -> withExact(items, exactDuplicates(items)) { a, b -> Match.sameSong(a, b, level) }
    }

    /** Look-alikes plus the true copies among them (a copy can have a different name or no tags). */
    private fun withExact(items: List<Item>, exact: List<Group>, alike: (Item, Item) -> Boolean): List<Group> {
        val set = HashMap<Item, Int>()
        exact.forEachIndexed { i, g -> g.items.forEach { set[it] = i } }
        progress("Comparing…")
        return Match.group(items.sortedByDescending { it.size }) { a, b -> (set[a] != null && set[a] == set[b]) || alike(a, b) }.map { made(it) }
    }

    private fun videos(items: List<Item>, level: Level): List<Group> {
        val look = HashMap<Item, Long>()
        items.forEachIndexed { i, it ->
            progress("Looking at video ${i + 1} of ${items.size}…")
            dHash(it)?.let { h -> look[it] = h }
        }
        return withExact(items, exactDuplicates(items)) { a, b ->
            val x = look[a]; val y = look[b]
            x != null && y != null && a.duration > 0 && kotlin.math.abs(a.duration - b.duration) <= Match.videoTimeLimit(level) &&
                java.lang.Long.bitCount(x xor y) <= Match.pictureLimit(level)
        }
    }

    // ---------- documents ----------

    private class Doc(val item: Item, val words: Match.Words?, val pages: Int, val look: ByteArray?)

    /**
     * Word, text, Excel and web files are compared by their words. PDFs are compared by how their pages look.
     * Anything that can't be read (locked PDFs, old .doc files) must be the same file, byte for byte.
     */
    private fun documents(items: List<Item>, level: Level): List<Group> {
        val groups = ArrayList<Group>()
        val unread = ArrayList<Item>()
        val texts = ArrayList<Doc>()
        val pdfs = ArrayList<Doc>()
        items.sortedByDescending { it.size }.forEachIndexed { i, it ->
            progress("Reading document ${i + 1} of ${items.size}…")
            if (Kind.ext(it.name) == "pdf") {
                val d = Pages.pdf(cr, it.uri) { r ->
                    Doc(it, null, r.pageCount, if (level == Level.EXACT) null else Pages.gray(r, 0))
                }
                if (d == null || d.pages == 0) unread.add(it) else pdfs.add(d)
            } else {
                val w = if (DocText.canRead(it.name) && it.size <= 24_000_000) Pages.text(cr, it)?.let(Match::words) else null
                if (w == null) unread.add(it) else texts.add(Doc(it, w, 0, null))
            }
        }
        progress("Comparing the words…")
        if (level == Level.EXACT) {
            texts.groupBy { it.words!!.key }.values.filter { it.size > 1 }.forEach { g -> groups.add(made(g.map { it.item }, "Same words")) }
            groups.addAll(samePdfs(pdfs, unread))
        } else {
            Match.group(texts) { a, b -> Match.sameWords(a.words!!, b.words!!, level) }
                .forEach { g -> groups.add(made(g.map { it.item }, if (g.all { it.words!!.key == g[0].words!!.key }) "Same words" else "Similar words")) }
            val limit = Match.pageLimit(level)
            var n = 0
            Match.group(pdfs) { a, b ->
                if (n++ % 20 == 0) progress("Comparing how pages look… ($n checks)")
                Match.pagesNear(a.pages, b.pages, level) && Match.samePage(a.look!!, b.look!!, limit) >= limit
            }.forEach { g -> groups.add(made(g.map { it.item }, "First pages look alike")) }
        }
        exactDuplicates(unread).forEach { groups.add(made(it.items, "Identical files")) }
        return groups.sortedByDescending { g -> g.extras().sumOf { it.size } }
    }

    /** PDFs where every single page looks identical, even if the files were saved at different times. */
    private fun samePdfs(pdfs: List<Doc>, unread: MutableList<Item>): List<Group> {
        val out = ArrayList<Group>()
        for (same in pdfs.groupBy { it.pages }.values.filter { it.size > 1 }) {
            var sets: List<List<Item>> = listOf(same.map { it.item })
            for (page in 0 until same[0].pages) {
                sets = sets.flatMap { set ->
                    val by = HashMap<String, MutableList<Item>>()
                    for (it in set) {
                        progress("Checking page ${page + 1} of ${same[0].pages}: ${it.name}")
                        val p = Pages.pdf(cr, it.uri) { r -> Pages.print(r, page) }
                        if (p == null) unread.add(it) else by.getOrPut(p) { ArrayList() }.add(it)
                    }
                    by.values.filter { it.size > 1 }
                }
                if (sets.isEmpty()) break
            }
            sets.forEach { out.add(made(it, "Every page looks identical")) }
        }
        return out
    }

    private fun made(l: List<Item>, why: String? = null) = Group(sortBest(l), Sorting.best(l), why)

    /** Byte-for-byte duplicates: same size, then same fingerprint of the whole file. */
    fun exactDuplicates(items: List<Item>): List<Group> {
        val bySize = items.groupBy { it.size }.values.filter { it.size > 1 }
        val total = bySize.sumOf { it.size }
        var done = 0
        val groups = ArrayList<Group>()
        for (same in bySize) {
            val byQuick = HashMap<String, MutableList<Item>>()
            for (it in same) {
                done++
                if (done % 5 == 0) progress("Checking $done of $total possible matches…")
                val q = quickHash(it) ?: continue
                byQuick.getOrPut(q) { ArrayList() }.add(it)
            }
            for (cand in byQuick.values.filter { it.size > 1 }) {
                val byFull = HashMap<String, MutableList<Item>>()
                for (it in cand) {
                    val h = fullHash(it) ?: continue
                    byFull.getOrPut(h) { ArrayList() }.add(it)
                }
                byFull.values.filter { it.size > 1 }.forEach { groups.add(made(it)) }
            }
        }
        return groups.sortedByDescending { g -> g.items.drop(1).sumOf { it.size } }
    }

    /** Photos that look the same (resized, re-saved, screenshots of the same thing, bursts). */
    fun lookAlikes(items: List<Item>, maxDiff: Int): List<Group> {
        val hashes = LongArray(items.size)
        val ok = BooleanArray(items.size)
        for (i in items.indices) {
            if (i % 10 == 0) progress("Looking at photo ${i + 1} of ${items.size}…")
            val h = dHash(items[i])
            if (h != null) { hashes[i] = h; ok[i] = true }
        }
        progress("Comparing photos…")
        val parent = IntArray(items.size) { it }
        fun find(x: Int): Int { var a = x; while (parent[a] != a) { parent[a] = parent[parent[a]]; a = parent[a] }; return a }
        for (i in items.indices) {
            if (!ok[i]) continue
            for (j in i + 1 until items.size) {
                if (!ok[j]) continue
                if (java.lang.Long.bitCount(hashes[i] xor hashes[j]) <= maxDiff) {
                    val a = find(i); val b = find(j)
                    if (a != b) parent[b] = a
                }
            }
        }
        val map = HashMap<Int, MutableList<Item>>()
        for (i in items.indices) if (ok[i]) map.getOrPut(find(i)) { ArrayList() }.add(items[i])
        return map.values.filter { it.size > 1 }.map { made(it) }
            .sortedByDescending { it.items.size }
    }

    // Biggest file first (usually best quality), then the oldest.
    private fun sortBest(l: List<Item>) =
        l.sortedWith(compareByDescending<Item> { it.size }.thenBy { it.date }).toMutableList()

    private fun open(it: Item): InputStream? = try { cr.openInputStream(it.uri) } catch (e: Exception) { null }

    private fun quickHash(it: Item): String? = try {
        val md = MessageDigest.getInstance("MD5")
        val buf = ByteArray(64 * 1024)
        open(it)?.use { s ->
            val n = s.read(buf); if (n > 0) md.update(buf, 0, n)
        }?.let { hex(md.digest()) }
    } catch (_: java.io.IOException) { null } // can't be read: never a match

    private fun fullHash(it: Item): String? = try {
        val md = MessageDigest.getInstance("MD5")
        val buf = ByteArray(64 * 1024)
        open(it)?.use { s ->
            while (true) { val n = s.read(buf); if (n <= 0) break; md.update(buf, 0, n) }
        }?.let { hex(md.digest()) }
    } catch (_: java.io.IOException) { null } // can't be read: never a match

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** 64-bit "difference hash": a tiny fingerprint of the picture's light and dark pattern. */
    private fun dHash(it: Item): Long? {
        val thumb: Bitmap = try { cr.loadThumbnail(it.uri, Size(96, 96), null) } catch (e: Exception) { return null }
        val small = Bitmap.createScaledBitmap(thumb, 9, 8, true)
        if (small !== thumb) thumb.recycle()
        val px = IntArray(72)
        small.getPixels(px, 0, 9, 0, 0, 9, 8)
        small.recycle()
        val g = IntArray(72) { i ->
            val c = px[i]
            ((c shr 16 and 255) * 299 + (c shr 8 and 255) * 587 + (c and 255) * 114) / 1000
        }
        var h = 0L
        var bit = 0
        for (y in 0 until 8) for (x in 0 until 8) {
            if (g[y * 9 + x] > g[y * 9 + x + 1]) h = h or (1L shl bit)
            bit++
        }
        return h
    }
}
