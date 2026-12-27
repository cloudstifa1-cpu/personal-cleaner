package com.raven.personalcleaner

import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.sqrt

/** The deciding part: how alike are two things? No Android in here, so every rule is tested. */
object Match {

    /** Puts things into groups. Everything in a group is alike to the group's FIRST thing (no long chains of maybe). */
    fun <T> group(things: List<T>, alike: (T, T) -> Boolean): List<List<T>> {
        val groups = ArrayList<MutableList<T>>()
        for (t in things) {
            val g = groups.firstOrNull { alike(it[0], t) }
            if (g != null) g.add(t) else groups.add(arrayListOf(t))
        }
        return groups.filter { it.size > 1 }
    }

    // ---------- words ----------

    /** What we remember about a document's words. */
    class Words(val key: String, val count: Int, val sketch: IntArray)

    private const val SKETCH = 400
    /** With fewer words than this, "same words" means too little (think: a scan pasted into a Word file). */
    const val FEW_WORDS = 5

    fun words(text: String): Words? {
        val w = DocText.words(text)
        if (w.size < FEW_WORDS) return null
        val md = MessageDigest.getInstance("SHA-256")
        w.forEach { md.update(it.toByteArray()); md.update(0) }
        val low = w.map { it.lowercase().trim { c -> !c.isLetterOrDigit() } }.filter { it.isNotEmpty() }
        val set = HashSet<Int>()
        for (i in 0..maxOf(0, low.size - 3)) set.add(mix(low.subList(i, minOf(i + 3, low.size)).hashCode()))
        return Words(md.digest().joinToString("") { "%02x".format(it) }, w.size, set.sorted().take(SKETCH).toIntArray())
    }

    private fun mix(h: Int): Int { var x = h * -0x61c88647; x = x xor (x ushr 15); x *= -0x7a143589; return x xor (x ushr 13) }

    /** 0..1: how much of the wording (three words at a time) the two documents share. */
    fun shared(a: Words, b: Words): Double {
        if (a.key == b.key) return 1.0
        var i = 0; var j = 0; var both = 0; var seen = 0
        while (seen < SKETCH && i < a.sketch.size && j < b.sketch.size) {
            val x = a.sketch[i]; val y = b.sketch[j]
            if (x == y) { both++; i++; j++ } else if (x < y) i++ else j++
            seen++
        }
        seen = minOf(SKETCH, seen + (a.sketch.size - i) + (b.sketch.size - j))
        return if (seen == 0) 0.0 else both.toDouble() / seen
    }

    fun sameWords(a: Words, b: Words, level: Level) = when (level) {
        Level.EXACT -> a.key == b.key
        Level.VERY_CLOSE -> shared(a, b) >= 0.90
        Level.MEDIUM -> shared(a, b) >= 0.65
        Level.LOOSE -> shared(a, b) >= 0.30
    }

    // ---------- how a page looks ----------

    /** A page shrunk to this many gray dots. Tested on sample papers; change these only with the tests. */
    const val PAGE_W = 300
    const val PAGE_H = 388
    private const val BW = 50
    private const val BH = 32
    private const val SHIFT = 3

    /** 0..1: how much of the page is the same, checked piece by piece, allowing for a slightly crooked scan. */
    fun samePage(a: ByteArray, b: ByteArray, atLeast: Double = 0.0): Double {
        val spots = ArrayList<IntArray>()
        for (y in 0..PAGE_H - BH step BH) for (x in 0..PAGE_W - BW step BW)
            if (busy(a, x, y) || busy(b, x, y)) spots.add(intArrayOf(x, y))
        if (spots.isEmpty()) return 0.0
        // Jump around the page so a page that's clearly different is dropped early.
        val order = spots.indices.sortedBy { (it * 7) % 11 }
        var ok = 0
        order.forEachIndexed { n, k ->
            if (pieceMatches(a, b, spots[k][0], spots[k][1])) ok++
            if (ok + (spots.size - n - 1) < atLeast * spots.size) return ok.toDouble() / spots.size
        }
        return ok.toDouble() / spots.size
    }

    private fun busy(p: ByteArray, x: Int, y: Int): Boolean {
        var s = 0L; var q = 0L
        for (r in y until y + BH) for (c in x until x + BW) { val v = p[r * PAGE_W + c].toInt() and 255; s += v; q += v * v }
        val n = (BW * BH).toDouble()
        return q / n - (s / n) * (s / n) >= 64
    }

    private fun pieceMatches(a: ByteArray, b: ByteArray, x: Int, y: Int): Boolean {
        val n = (BW * BH).toDouble()
        for (dy in intArrayOf(0, 1, -1, 2, -2, 3, -3)) for (dx in intArrayOf(0, 1, -1, 2, -2, 3, -3)) {
            if (abs(dx) > SHIFT || y + dy < 0 || x + dx < 0 || y + dy + BH > PAGE_H || x + dx + BW > PAGE_W) continue
            var sa = 0L; var sb = 0L; var aa = 0L; var bb = 0L; var ab = 0L
            for (r in 0 until BH) {
                var i = (y + r) * PAGE_W + x; var j = (y + dy + r) * PAGE_W + x + dx
                for (c in 0 until BW) {
                    val p = a[i++].toInt() and 255; val q = b[j++].toInt() and 255
                    sa += p; sb += q; aa += p * p; bb += q * q; ab += p * q
                }
            }
            val va = aa - sa * sa / n; val vb = bb - sb * sb / n
            if (va < n || vb < n) continue
            if ((ab - sa * sb / n) / sqrt(va * vb) > 0.75) return true
        }
        return false
    }

    fun pageLimit(level: Level) = when (level) { Level.EXACT -> 1.0; Level.VERY_CLOSE -> 0.90; Level.MEDIUM -> 0.65; Level.LOOSE -> 0.40 }

    fun pagesNear(a: Int, b: Int, level: Level) = when (level) {
        Level.EXACT, Level.VERY_CLOSE -> a == b
        Level.MEDIUM -> abs(a - b) <= 1
        Level.LOOSE -> abs(a - b) <= maxOf(2, maxOf(a, b) / 4)
    }

    // ---------- pictures, videos, songs ----------

    fun pictureLimit(level: Level) = when (level) { Level.EXACT -> 0; Level.VERY_CLOSE -> 3; Level.MEDIUM -> 6; Level.LOOSE -> 10 }

    fun videoTimeLimit(level: Level) = when (level) { Level.EXACT -> 0L; Level.VERY_CLOSE -> 1_000L; Level.MEDIUM -> 2_000L; Level.LOOSE -> 5_000L }

    /** "My Song (1).mp3", "my song - Copy.mp3" and "01 My Song.mp3" are the same name. */
    fun cleanTitle(s: String) = s.lowercase()
        .replace(Regex("\\.(mp3|m4a|aac|ogg|opus|flac|wav|wma)$"), "")
        .replace(Regex("[(\\[][^)\\]]*[)\\]]"), " ")
        .replace(Regex("\\bcopy\\b"), " ")
        .replace(Regex("^\\s*\\d{1,3}[\\s._-]+(?=\\p{L})"), "")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    fun sameSong(a: Item, b: Item, level: Level): Boolean {
        val apart = abs(a.duration - b.duration)
        val ta = a.title.ifEmpty { a.name }.lowercase().trim(); val tb = b.title.ifEmpty { b.name }.lowercase().trim()
        if (a.duration <= 0 || b.duration <= 0) return false
        return when (level) {
            Level.EXACT -> false
            Level.VERY_CLOSE -> ta == tb && a.artist.equals(b.artist, true) && apart <= 1_000
            Level.MEDIUM -> ta == tb && apart <= 3_000
            Level.LOOSE -> apart <= 15_000 && cleanTitle(ta).let { it.isNotEmpty() && it == cleanTitle(tb) }
        }
    }
}
