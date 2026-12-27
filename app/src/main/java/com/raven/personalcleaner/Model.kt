package com.raven.personalcleaner

import android.net.Uri

/** The five things you can look through. [folder] is also the name used on the sorted folders. */
enum class Kind(val label: String, val folder: String, val color: Int) {
    PHOTO("Pictures", "Pictures", Ui.BLUE),
    VIDEO("Videos", "Videos", Ui.ORANGE),
    DOC("Documents", "Documents", Ui.GREEN),
    MUSIC("Music", "Music", Ui.PURPLE),
    OTHER("Other files", "Other files", Ui.YELLOW);

    companion object {
        private val DOCS = setOf(
            "pdf", "doc", "docx", "docm", "dotx", "odt", "rtf", "txt", "md", "log", "html", "htm", "xml", "json",
            "csv", "tsv", "xls", "xlsx", "xlsm", "ods", "ppt", "pptx", "pptm", "odp", "epub", "mobi",
        )
        private val PICS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif", "dng")
        private val VIDS = setOf("mp4", "mkv", "webm", "3gp", "mov", "avi", "m4v", "ts", "mpg", "mpeg")
        private val SONGS = setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "wma", "amr", "mid", "midi")

        fun ext(name: String) = name.substringAfterLast('.', "").lowercase()
        fun isDoc(name: String) = ext(name) in DOCS
        fun ofName(name: String): Kind = when (ext(name)) {
            in PICS -> PHOTO; in VIDS -> VIDEO; in DOCS -> DOC; in SONGS -> MUSIC; else -> OTHER
        }
    }
}

/** How alike two things must be. */
enum class Level(val label: String, val hint: String) {
    EXACT("Exact", "True duplicates only. Documents must match word for word, or look identical on every page."),
    VERY_CLOSE("Very close", "Nearly the same, with tiny differences."),
    MEDIUM("Medium", "Mostly the same: edited copies, resized pictures."),
    LOOSE("Loose", "Anything similar. Look before you delete."),
}

enum class SortBy(val label: String) { NEWEST("Newest"), OLDEST("Oldest"), NAME("Name"), BIGGEST("Biggest") }

class Item(
    val id: Long, // -1 when it's a plain file in one of our own folders
    val uri: Uri,
    val name: String,
    val size: Long,
    val date: Long,
    val path: String?,
    val folder: String,
    val kind: Kind,
    val duration: Long = 0,
    val title: String = "",
    val artist: String = "",
) {
    var checked = false
    /** Pictures and videos the phone keeps track of go to the phone's own trash. */
    val inPhoneTrash get() = id >= 0 && (kind == Kind.PHOTO || kind == Kind.VIDEO)
}

/** [keep] is the copy the app suggests keeping. It stays the same however the list is sorted. */
class Group(var items: MutableList<Item>, val keep: Item? = null, val title: String? = null) {
    fun extras() = items.filter { it !== keep }
}

object Sorting {
    private fun order(by: SortBy): Comparator<Item> = when (by) {
        SortBy.NEWEST -> compareByDescending<Item> { it.date }.thenBy { it.name.lowercase() }
        SortBy.OLDEST -> compareBy<Item> { it.date }.thenBy { it.name.lowercase() }
        SortBy.NAME -> compareBy<Item> { it.name.lowercase() }.thenByDescending { it.date }
        SortBy.BIGGEST -> compareByDescending<Item> { it.size }.thenBy { it.date }
    }

    /** Sorts the copies inside every group, then the groups by their first copy. */
    fun apply(groups: List<Group>, by: SortBy, moveGroups: Boolean = true): MutableList<Group> {
        val o = order(by)
        groups.forEach { it.items = it.items.sortedWith(o).toMutableList() }
        if (!moveGroups) return groups.toMutableList()
        return (if (by == SortBy.BIGGEST) groups.sortedByDescending { g -> g.extras().sumOf { it.size } }
        else groups.sortedWith { a, b -> o.compare(a.items.first(), b.items.first()) }).toMutableList()
    }

    /** Biggest first (usually best quality), then the oldest. */
    fun best(l: List<Item>): Item = l.minWith(order(SortBy.BIGGEST))
}
