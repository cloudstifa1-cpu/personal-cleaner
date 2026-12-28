package com.raven.personalcleaner

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.io.IOException
import java.io.InputStream

/** The phone's own file list also holds folders and files that can't be read. Neither may stop a search. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class ScannerTest {
    private val cr = RuntimeEnvironment.getApplication().contentResolver
    private val dir = File(RuntimeEnvironment.getApplication().cacheDir, "list").apply { mkdirs() }
    private val broken = object : InputStream() { override fun read(): Int = throw IOException("Is a directory") }

    class Files : ContentProvider() {
        override fun onCreate() = true
        override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = MatrixCursor(p!!).apply {
            rows.forEachIndexed { i, f -> addRow(p.map { c -> when (c) { "_id" -> i + 1L; "_display_name" -> f.name; "_size" -> 4096L; "date_modified" -> 1L; "_data" -> f.path; else -> "Download/" } }) }
        }
        override fun getType(u: Uri) = null
        override fun insert(u: Uri, v: ContentValues?) = null
        override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
        override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }
    companion object { var rows = listOf<File>() }

    @Before fun list() {
        ShadowContentResolver.registerProviderInternal("media", Robolectric.setupContentProvider(Files::class.java, "media"))
        val names = listOf("a.zip", "b.zip", "gone.zip")
        names.forEach { File(dir, it).writeBytes(ByteArray(4096)) }
        rows = listOf(File(dir, "Folder one"), File(dir, "Folder two"), File(dir, "Papers.pdf")).onEach { it.mkdirs() } + names.map { File(dir, it) }
        rows.forEachIndexed { i, f ->
            val u = Uri.parse("content://media/external/file/${i + 1}")
            shadowOf(cr).registerInputStreamSupplier(u) { if (f.isDirectory || f.name == "gone.zip") broken else f.inputStream() }
        }
    }

    @Test fun otherFilesSkipsFoldersAndSurvivesUnreadableFiles() {
        val s = Scanner(cr) {}
        val items = s.load(Kind.OTHER)
        val g = s.find(Kind.OTHER, items, Level.EXACT)
        assertEquals(listOf("a.zip", "b.zip", "gone.zip"), items.map { it.name })
        assertEquals(listOf(setOf("a.zip", "b.zip")), g.map { x -> x.items.map { it.name }.toSet() })
    }

    @Test fun aFolderNamedLikeADocumentIsNotADocument() = assertTrue(Scanner(cr) {}.load(Kind.DOC).isEmpty())
}
