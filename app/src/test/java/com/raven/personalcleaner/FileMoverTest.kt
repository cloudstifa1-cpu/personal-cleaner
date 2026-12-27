package com.raven.personalcleaner

import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileMoverTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var m: FileMover
    private lateinit var home: File
    @Before fun go() { home = tmp.newFolder("Papers"); m = FileMover(tmp.newFolder("Download"), File(tmp.root, "ledger.txt")) }
    private fun f(n: String, t: String = n) = File(home, n).apply { writeText(t) }

    @Test fun trashAndRecover() {
        val a = f("a.pdf")
        assertTrue(m.trash(a)); assertFalse(a.exists()); assertEquals(1, m.trashed().size)
        assertTrue(m.restore(m.trashed()[0])); assertEquals("a.pdf", a.readText()); assertTrue(m.trashed().isEmpty())
    }

    @Test fun recoverNeverWritesOverANewFile() {
        val a = f("a.pdf", "old"); m.trash(a); f("a.pdf", "new")
        assertTrue(m.restore(m.trashed()[0]))
        assertEquals("new", a.readText()); assertEquals("old", File(home, "1_a.pdf").readText())
    }

    @Test fun foldersAreNumberedAndNamedByType() {
        m.sortInto("Documents", listOf(f("a.pdf"), f("b.pdf")))
        m.sortInto("Documents", listOf(f("c.pdf")))
        m.sortInto("Pictures", listOf(f("d.jpg")))
        assertEquals(listOf("Documents Duplicate 1", "Documents Duplicate 2", "Pictures Duplicate 1"), m.sorted().map { it.first.name })
        assertEquals(2, m.sorted()[0].second.size)
    }

    @Test fun sortedThenTrashedStillGoesHome() {
        val a = f("a.pdf")
        m.sortInto("Documents", listOf(a)); m.trash(m.sorted()[0].second[0])
        assertTrue("empty folder is tidied", m.sorted().isEmpty())
        assertTrue(m.restore(m.trashed()[0])); assertTrue(a.exists())
    }

    @Test fun sameNamesDoNotCollide() {
        val b = File(tmp.newFolder("Other"), "a.pdf").apply { writeText("two") }
        assertEquals(2, m.sortInto("Documents", listOf(f("a.pdf", "one"), b)).size)
        assertEquals(setOf("one", "two"), m.sorted()[0].second.map { it.readText() }.toSet())
    }

    @Test fun deleteForeverOnlyWorksInOurFolders() {
        val a = f("a.pdf")
        assertFalse(m.deleteForever(a)); assertTrue(a.exists())
        assertFalse(m.deleteForever(File(m.trashDir, "../../Papers/a.pdf"))); assertTrue(a.exists())
        m.trash(a); assertTrue(m.deleteForever(m.trashed()[0])); assertTrue(m.trashed().isEmpty())
    }

    @Test fun ourFoldersAreSkippedWhenScanning() {
        assertTrue(FileMover.isOurs("/x/Download/PersonalCleaner Trash/a")); assertTrue(FileMover.isOurs("/x/Download/PersonalCleaner Copies/Music/a"))
        assertTrue(FileMover.isOurs("/x/Download/PDF Editor Trash/a"))
        assertFalse(FileMover.isOurs("/x/Download/a"))
    }

    @Test fun oldTrashFromTheLastVersionStillRecovers() {
        m.trashDir.mkdirs()
        val t = File(m.trashDir, "z.txt").apply { writeText("z") }
        File(tmp.root, "ledger.txt").writeText("${t.absolutePath}\t${home.absolutePath}/z.txt\n")
        assertTrue(m.restore(t)); assertTrue(File(home, "z.txt").exists())
    }
}
