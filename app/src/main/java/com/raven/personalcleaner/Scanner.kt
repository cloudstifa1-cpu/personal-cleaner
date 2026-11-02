package com.raven.personalcleaner

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import java.io.InputStream
import java.security.MessageDigest

enum class Kind { PHOTO, VIDEO, FILE }

class Item(
    val id: Long,
    val uri: Uri,
    val name: String,
    val size: Long,
    val date: Long,
    val path: String?,
    val folder: String,
    val kind: Kind,
) {
    var checked = false
}

class Group(val items: MutableList<Item>)

/** Finds duplicates. Never deletes anything — it only reports groups. */
class Scanner(private val cr: ContentResolver, private val progress: (String) -> Unit) {

    fun load(kind: Kind): List<Item> {
        val uri: Uri = when (kind) {
            Kind.PHOTO -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            Kind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            Kind.FILE -> MediaStore.Files.getContentUri("external")
        }
        val proj = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.RELATIVE_PATH,
        )
        var sel = "${MediaStore.MediaColumns.SIZE} > 0"
        if (kind == Kind.FILE) {
            sel += " AND ${MediaStore.Files.FileColumns.MEDIA_TYPE} NOT IN (" +
                "${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}," +
                "${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})" +
                " AND ${MediaStore.MediaColumns.MIME_TYPE} IS NOT NULL"
        }
        val out = ArrayList<Item>()
        cr.query(uri, proj, sel, null, null)?.use { c ->
            val iId = c.getColumnIndexOrThrow(proj[0])
            val iName = c.getColumnIndexOrThrow(proj[1])
            val iSize = c.getColumnIndexOrThrow(proj[2])
            val iDate = c.getColumnIndexOrThrow(proj[3])
            val iData = c.getColumnIndexOrThrow(proj[4])
            val iRel = c.getColumnIndexOrThrow(proj[5])
            while (c.moveToNext()) {
                val id = c.getLong(iId)
                val path = c.getString(iData)
                // Skip our own trash folder so trashed files aren't found again.
                if (path != null && path.contains(TRASH_DIR_NAME)) continue
                out.add(
                    Item(
                        id, ContentUris.withAppendedId(uri, id),
                        c.getString(iName) ?: "unnamed",
                        c.getLong(iSize), c.getLong(iDate), path,
                        c.getString(iRel) ?: "", kind,
                    )
                )
            }
        }
        return out
    }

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
                byFull.values.filter { it.size > 1 }.forEach { groups.add(Group(sortBest(it))) }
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
        return map.values.filter { it.size > 1 }.map { Group(sortBest(it)) }
            .sortedByDescending { it.items.size }
    }

    // Biggest file first (usually best quality), then the oldest.
    private fun sortBest(l: List<Item>) =
        l.sortedWith(compareByDescending<Item> { it.size }.thenBy { it.date }).toMutableList()

    private fun open(it: Item): InputStream? = try { cr.openInputStream(it.uri) } catch (e: Exception) { null }

    private fun quickHash(it: Item): String? {
        val md = MessageDigest.getInstance("MD5")
        val buf = ByteArray(64 * 1024)
        open(it)?.use { s ->
            val n = s.read(buf); if (n > 0) md.update(buf, 0, n)
        } ?: return null
        return hex(md.digest())
    }

    private fun fullHash(it: Item): String? {
        val md = MessageDigest.getInstance("MD5")
        val buf = ByteArray(64 * 1024)
        open(it)?.use { s ->
            while (true) { val n = s.read(buf); if (n <= 0) break; md.update(buf, 0, n) }
        } ?: return null
        return hex(md.digest())
    }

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

    companion object { const val TRASH_DIR_NAME = "PersonalCleaner Trash" }
}
