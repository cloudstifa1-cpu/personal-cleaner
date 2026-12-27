package com.raven.personalcleaner

import java.io.File

/**
 * Moves files to our trash folder or the sorted folders, and back again.
 * The ledger remembers where each file came from. Plain java.io, so it's fully tested.
 */
class FileMover(downloads: File, private val ledger: File, private val moved: (List<File>) -> Unit = {}) {
    val trashDir = File(downloads, TRASH)
    val copiesDir = File(downloads, COPIES)

    private fun lines() = if (ledger.exists()) ledger.readLines().filter { it.contains('\t') } else emptyList()
    private fun origin(f: File) = lines().lastOrNull { it.startsWith(f.absolutePath + "\t") }?.substringAfter("\t")

    /** Never writes over anything: adds a number when the name is taken. */
    private fun free(dir: File, name: String): File {
        var f = File(dir, name)
        var n = 1
        while (f.exists()) f = File(dir, "${n++}_$name")
        return f
    }

    private fun move(src: File, dest: File): Boolean {
        if (!src.isFile) return false
        dest.parentFile?.mkdirs()
        if (src.renameTo(dest)) return true
        // Different storage (an SD card): copy, check, then remove the first one.
        return try {
            val date = src.lastModified()
            src.copyTo(dest)
            if (dest.length() == src.length() && src.delete()) { dest.setLastModified(date); true } else { dest.delete(); false }
        } catch (_: Exception) { dest.delete(); false }
    }

    private fun put(src: File, dest: File): Boolean {
        val from = origin(src) ?: src.absolutePath // sorted first, trashed later: still remembers the first home
        if (!move(src, dest)) return false
        ledger.writeText((lines().filterNot { it.startsWith(src.absolutePath + "\t") } + "${dest.absolutePath}\t$from").joinToString("") { "$it\n" })
        moved(listOf(src, dest))
        tidy(src)
        return true
    }

    fun trash(src: File): Boolean {
        trashDir.mkdirs()
        try { File(trashDir, ".nomedia").createNewFile() } catch (_: Exception) { } // keeps trashed pictures out of the gallery
        return put(src, free(trashDir, src.name))
    }

    /** Makes the next numbered folder, like "Documents Duplicate 3", and moves the copies in. Returns what moved. */
    fun sortInto(kind: String, copies: List<File>): List<File> {
        val parent = File(copiesDir, kind)
        val last = parent.listFiles()?.mapNotNull { it.name.substringAfterLast(' ').toIntOrNull() }?.maxOrNull() ?: 0
        val dir = File(parent, "$kind Duplicate ${last + 1}")
        return copies.filter { put(it, free(dir, it.name)) }
    }

    fun restore(f: File): Boolean {
        val home = File(origin(f) ?: File(trashDir.parentFile, f.name).absolutePath)
        val dest = free(home.parentFile ?: trashDir.parentFile!!, home.name)
        if (!move(f, dest)) return false
        forget(f); moved(listOf(f, dest)); tidy(f)
        return true
    }

    /** Gone for good. Only touches files inside our own two folders. */
    fun deleteForever(f: File): Boolean {
        val p = f.canonicalPath
        if (!p.startsWith(trashDir.canonicalPath + File.separator) && !p.startsWith(copiesDir.canonicalPath + File.separator)) return false
        if (!f.delete()) return false
        forget(f); moved(listOf(f)); tidy(f)
        return true
    }

    private fun forget(f: File) = ledger.writeText(lines().filterNot { it.startsWith(f.absolutePath + "\t") }.joinToString("") { "$it\n" })

    /** Removes an emptied "Duplicate" folder. */
    private fun tidy(f: File) {
        val d = f.parentFile ?: return
        if (d.path.startsWith(copiesDir.path + File.separator) && d.list()?.isEmpty() == true) d.delete()
    }

    fun trashed(): List<File> = trashDir.listFiles()?.filter { it.isFile && it.name != ".nomedia" }.orEmpty()

    /** Kind folder name, duplicate folder, files inside. */
    fun sorted(): List<Pair<File, List<File>>> = copiesDir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()
        .flatMap { k -> k.listFiles()?.filter { it.isDirectory }.orEmpty().sortedBy { it.name.substringAfterLast(' ').toIntOrNull() ?: 0 } }
        .map { d -> d to d.listFiles()?.filter { it.isFile }.orEmpty() }.filter { it.second.isNotEmpty() }

    companion object {
        const val TRASH = "PersonalCleaner Trash"
        const val COPIES = "PersonalCleaner Copies"
        fun isOurs(path: String) = listOf(TRASH, COPIES, "PDF Editor Trash", "PDF Editor Copies").any { path.contains("/$it/") } // the PDF Editor has its own trash
    }
}
