package com.raven.personalcleaner

import org.junit.Assert.*
import org.junit.Test
import java.util.zip.GZIPInputStream

class MatchTest {
    private val list = (1..300).map { "word${it * 7919 % 1000}" }
    private fun w(l: List<String>) = Match.words(l.joinToString(" "))!!

    // --- Words: Exact must be word by word ---
    @Test fun exactIgnoresSpacingOnly() {
        val a = Match.words("The court finds for\nthe  plaintiff today.")!!
        assertTrue(Match.sameWords(a, Match.words("The court finds for the plaintiff\ttoday. ")!!, Level.EXACT))
        listOf("The court finds for the defendant today.", "The court finds for the plaintiff today", "the court finds for the plaintiff today.",
            "The court for finds the plaintiff today.").forEach { assertFalse(it, Match.sameWords(a, Match.words(it)!!, Level.EXACT)) }
    }

    @Test fun oneWordChangedInALongPaperIsNotExact() {
        val b = list.toMutableList().also { it[150] = "CHANGED" }
        assertFalse(Match.sameWords(w(list), w(b), Level.EXACT))
        assertTrue(Match.sameWords(w(list), w(b), Level.VERY_CLOSE))
    }

    @Test fun mediumAndLoose() {
        val some = list.take(260) + (1..40).map { "new$it" }
        val half = list.take(170) + (1..130).map { "other$it" }
        val none = (1..300).map { "zzz$it" }
        assertTrue(Match.sameWords(w(list), w(some), Level.MEDIUM)); assertFalse(Match.sameWords(w(list), w(some), Level.VERY_CLOSE))
        assertTrue(Match.sameWords(w(list), w(half), Level.LOOSE)); assertFalse(Match.sameWords(w(list), w(half), Level.MEDIUM))
        Level.values().forEach { assertFalse(Match.sameWords(w(list), w(none), it)) }
    }

    @Test fun almostEmptyDocumentsAreNotMatchedByWords() = assertNull(Match.words("page 1"))

    // --- Pages, on real drawn sample papers ---
    private fun page(n: String) = GZIPInputStream(javaClass.getResourceAsStream("/pages/$n.gz")).readBytes().also { assertEquals(Match.PAGE_W * Match.PAGE_H, it.size) }
    private fun score(a: String, b: String) = Match.samePage(page(a), page(b))

    @Test fun sameAndNearlySamePages() {
        assertEquals(1.0, score("a", "a"), 0.0)
        assertTrue("one word changed ${score("a", "one")}", score("a", "one") >= Match.pageLimit(Level.VERY_CLOSE))
        assertTrue("crooked scan ${score("a", "scan")}", score("a", "scan") >= Match.pageLimit(Level.MEDIUM))
        assertTrue("half the same ${score("a", "half")}", score("a", "half") >= Match.pageLimit(Level.LOOSE))
    }

    @Test fun differentPapersOnTheSameLetterheadDoNotMatchEvenLoosely() {
        assertTrue("${score("a", "difftmpl")}", score("a", "difftmpl") < Match.pageLimit(Level.LOOSE))
        assertTrue("${score("a", "diff")}", score("a", "diff") < Match.pageLimit(Level.LOOSE))
    }

    @Test fun stoppingEarlyNeverChangesTheAnswer() {
        for (b in listOf("one", "half", "diff", "scan")) for (l in Level.values()) {
            val t = Match.pageLimit(l)
            assertEquals(score("a", b) >= t, Match.samePage(page("a"), page(b), t) >= t)
        }
    }

    @Test fun blankPagesNeverMatch() = assertEquals(0.0, Match.samePage(ByteArray(Match.PAGE_W * Match.PAGE_H) { -1 }, ByteArray(Match.PAGE_W * Match.PAGE_H) { -1 }), 0.0)

    // --- Grouping and songs ---
    @Test fun groupsDoNotChain() {
        // 1~2 and 2~3, but 1 is not like 3
        assertEquals(listOf(listOf(1, 2)), Match.group(listOf(1, 2, 3)) { a, b -> kotlin.math.abs(a - b) <= 1 })
    }

    @Test fun songTitles() {
        listOf("My Song (1).mp3", "my song - Copy.mp3", "01 My Song.mp3", "My_Song [Official Video].m4a").forEach { assertEquals("my song", Match.cleanTitle(it)) }
    }
}
