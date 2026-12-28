package com.raven.personalcleaner

import java.util.Locale

/**
 * Plain-Kotlin rules for the app-cache cleaner, kept free of Android classes so they can be unit-tested.
 * The most important rule: we only ever press "Clear cache" — never "Clear storage" / "Clear data",
 * which would wipe an app's logins and saved stuff.
 */
object CacheLogic {

    private fun norm(s: CharSequence?): String =
        (s ?: "").toString().lowercase(Locale.ROOT).replace('&', ' ').replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ").trim()

    // Words that must NEVER be on a button we press.
    private val forbidden = listOf("storage", "data", "space", "all", "everything", "speicher", "datos", "données", "dados", "dati")

    private val clearCacheLabels = setOf(
        "clear cache", "delete cache", "empty cache", "wipe cache",
        "cache leeren", "borrar caché", "borrar cache", "vaciar caché", "vaciar cache",
        "vider le cache", "limpar cache", "svuota cache", "cancella cache",
    ).map { norm(it) }.toSet()

    private val storageEntryLabels = setOf(
        "storage cache", "storage and cache", "storage", "storage usage", "storage & memory",
        "speicher und cache", "speicher", "almacenamiento y caché", "almacenamiento",
        "stockage et cache", "stockage", "armazenamento e cache", "armazenamento",
        "spazio di archiviazione e cache", "memoria e cache",
    ).map { norm(it) }.toSet()

    /** True only for a button whose whole label is a "clear cache" phrase. */
    fun isClearCacheButton(label: CharSequence?): Boolean {
        val n = norm(label)
        if (n.isEmpty()) return false
        if (forbidden.any { Regex("\\b$it\\b").containsMatchIn(n) }) return false
        return n in clearCacheLabels
    }

    /** True for the "Storage & cache" row on an app's info page. */
    fun isStorageEntry(label: CharSequence?): Boolean {
        val n = norm(label)
        if (n.isEmpty()) return false
        if (n.startsWith("clear")) return false
        return n in storageEntryLabels
    }

    fun isSettingsPackage(pkg: CharSequence?): Boolean {
        val p = (pkg ?: "").toString()
        return p == "com.android.settings" || p.endsWith(".settings") || p == "com.google.android.settings.intelligence"
    }

    fun formatBytes(b: Long): String = when {
        b >= 1_000_000_000 -> String.format(Locale.US, "%.2f GB", b / 1e9)
        b >= 1_000_000 -> String.format(Locale.US, "%.1f MB", b / 1e6)
        b >= 1_000 -> String.format(Locale.US, "%.0f KB", b / 1e3)
        else -> "$b B"
    }

    data class AppCache(val pkg: String, val label: String, val cacheBytes: Long, var checked: Boolean = false)

    /** Biggest cache first, then A–Z. */
    fun sortApps(apps: List<AppCache>): List<AppCache> =
        apps.sortedWith(compareByDescending<AppCache> { it.cacheBytes }.thenBy { it.label.lowercase(Locale.ROOT) })

    /** Space freed for one app. Unknown sizes (-1) count as 0; never negative. */
    fun freedBytes(before: Long, after: Long): Long = if (before < 0) 0 else maxOf(0, before - maxOf(after, 0))

    /** Apps worth listing: anything with cache, plus apps we can't measure (size unknown = -1). */
    fun worthListing(a: AppCache, self: String): Boolean = a.pkg != self && a.cacheBytes != 0L
}

/** Tracks one "clean these apps" or "close these apps" ([close]) run. Pure Kotlin so it can be tested. */
class CacheJob(packages: List<String>, private val perAppTimeoutMs: Long = 10_000, private val awayLimitMs: Long = 4_000, val close: Boolean = false) {

    enum class Step { OPEN_APP_INFO, FIND_STORAGE, FIND_CLEAR, FIND_STOP, CONFIRM_STOP, NEXT, FINISHED }

    private val queue = ArrayDeque(packages)
    var current: String? = null; private set
    var step = Step.NEXT; private set
    val cleaned = ArrayList<String>()
    val skipped = ArrayList<String>()
    var stoppedByUser = false; private set
    private var stepStart = 0L
    private var awaySince = -1L

    val total = packages.size
    val doneCount get() = cleaned.size + skipped.size

    /** Move to the next app. Returns the package to open, or null when finished. */
    fun advance(now: Long): String? {
        current = queue.removeFirstOrNull()
        if (current == null) { step = Step.FINISHED; return null }
        step = Step.OPEN_APP_INFO; stepStart = now; awaySince = -1
        return current
    }

    fun opened(now: Long) { step = if (close) Step.FIND_STOP else Step.FIND_STORAGE; stepStart = now }
    fun stopClicked(now: Long) { step = Step.CONFIRM_STOP; stepStart = now }
    fun storageClicked(now: Long) { step = Step.FIND_CLEAR; stepStart = now }

    fun appDone(success: Boolean) {
        current?.let { if (success) cleaned.add(it) else skipped.add(it) }
        step = Step.NEXT
    }

    /** Call on every tick. Returns true if the current app took too long and was skipped. */
    fun checkTimeout(now: Long): Boolean {
        if (step == Step.FINISHED || step == Step.NEXT) return false
        if (now - stepStart > perAppTimeoutMs) { appDone(false); return true }
        return false
    }

    /** The person left Settings (pressed Home, opened another app) → stop the whole run. */
    fun checkAway(inSettings: Boolean, now: Long): Boolean {
        if (step == Step.FINISHED) return false
        if (inSettings) { awaySince = -1; return false }
        if (awaySince < 0) awaySince = now
        if (now - awaySince > awayLimitMs) { stop(); return true }
        return false
    }

    fun stop() {
        stoppedByUser = true
        current?.let { if (step != Step.NEXT) skipped.add(it) }
        skipped.addAll(queue); queue.clear()
        current = null; step = Step.FINISHED
    }
}
