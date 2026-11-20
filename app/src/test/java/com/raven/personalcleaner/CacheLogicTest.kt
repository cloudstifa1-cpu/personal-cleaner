package com.raven.personalcleaner

import org.junit.Assert.*
import org.junit.Test

class CacheLogicTest {

    // --- Safety: the cleaner must NEVER press these ---
    @Test fun neverPressesClearStorageOrData() {
        listOf("Clear storage", "CLEAR STORAGE", "Clear data", "Clear all data", "Manage space",
            "Clear cache and data", "Clear storage & cache", "Speicher löschen", "Borrar datos", "Clear")
            .forEach { assertFalse("should refuse: $it", CacheLogic.isClearCacheButton(it)) }
    }

    @Test fun pressesClearCacheVariants() {
        listOf("Clear cache", "CLEAR CACHE", "clear cache", " Clear  cache ", "Clear Cache.", "Delete cache", "Cache leeren", "Vider le cache")
            .forEach { assertTrue("should accept: $it", CacheLogic.isClearCacheButton(it)) }
    }

    @Test fun nullOrBlankIsNotAButton() {
        assertFalse(CacheLogic.isClearCacheButton(null))
        assertFalse(CacheLogic.isClearCacheButton("  "))
        assertFalse(CacheLogic.isStorageEntry(null))
    }

    @Test fun findsStorageRow() {
        listOf("Storage & cache", "Storage and cache", "Storage", "STORAGE & CACHE", "Almacenamiento y caché")
            .forEach { assertTrue("row: $it", CacheLogic.isStorageEntry(it)) }
    }

    @Test fun storageRowIsNotAClearButtonOrOtherRow() {
        listOf("Clear storage", "Clear cache", "Mobile data", "Battery", "Storage used: 120 MB", "Permissions")
            .forEach { assertFalse("not row: $it", CacheLogic.isStorageEntry(it)) }
    }

    @Test fun onlyActsInSettings() {
        assertTrue(CacheLogic.isSettingsPackage("com.android.settings"))
        assertTrue(CacheLogic.isSettingsPackage("com.samsung.android.settings"))
        assertFalse(CacheLogic.isSettingsPackage("com.facebook.katana"))
        assertFalse(CacheLogic.isSettingsPackage("com.raven.personalcleaner"))
        assertFalse(CacheLogic.isSettingsPackage(null))
    }

    // --- Sizes and list ---
    @Test fun formatsSizes() {
        assertEquals("512 B", CacheLogic.formatBytes(512))
        assertEquals("15 KB", CacheLogic.formatBytes(15_000))
        assertEquals("12.5 MB", CacheLogic.formatBytes(12_500_000))
        assertEquals("1.50 GB", CacheLogic.formatBytes(1_500_000_000))
    }

    @Test fun sortsBiggestCacheFirstThenName() {
        val s = CacheLogic.sortApps(listOf(
            CacheLogic.AppCache("a", "beta", 10), CacheLogic.AppCache("b", "Alpha", 10),
            CacheLogic.AppCache("c", "Zed", 500), CacheLogic.AppCache("d", "Unknown", -1)))
        assertEquals(listOf("c", "b", "a", "d"), s.map { it.pkg })
    }

    @Test fun listingSkipsSelfAndEmpty() {
        assertFalse(CacheLogic.worthListing(CacheLogic.AppCache("me", "Me", 999), "me"))
        assertFalse(CacheLogic.worthListing(CacheLogic.AppCache("x", "X", 0), "me"))
        assertTrue(CacheLogic.worthListing(CacheLogic.AppCache("x", "X", -1), "me"))
        assertTrue(CacheLogic.worthListing(CacheLogic.AppCache("x", "X", 5), "me"))
    }

    @Test fun nothingIsPreTicked() {
        assertFalse(CacheLogic.AppCache("x", "X", 5).checked)
    }

    @Test fun freedBytesMath() {
        assertEquals(90, CacheLogic.freedBytes(100, 10))
        assertEquals(0, CacheLogic.freedBytes(-1, 10))
        assertEquals(0, CacheLogic.freedBytes(10, 50))
        assertEquals(100, CacheLogic.freedBytes(100, -1))
    }

    // --- The run itself ---
    @Test fun jobWalksThroughEveryApp() {
        val j = CacheJob(listOf("a", "b"))
        assertEquals("a", j.advance(0)); j.opened(0); j.storageClicked(100); j.appDone(true)
        assertEquals("b", j.advance(200)); j.opened(200); j.appDone(false)
        assertNull(j.advance(300))
        assertEquals(CacheJob.Step.FINISHED, j.step)
        assertEquals(listOf("a"), j.cleaned); assertEquals(listOf("b"), j.skipped)
        assertEquals(2, j.doneCount)
    }

    @Test fun slowAppIsSkippedNotStuck() {
        val j = CacheJob(listOf("a", "b"), perAppTimeoutMs = 1000)
        j.advance(0); j.opened(0)
        assertFalse(j.checkTimeout(900))
        assertTrue(j.checkTimeout(1500))
        assertEquals(listOf("a"), j.skipped)
        assertEquals("b", j.advance(1500))
    }

    @Test fun pressingHomeStopsEverything() {
        val j = CacheJob(listOf("a", "b", "c"), awayLimitMs = 1000)
        j.advance(0); j.opened(0)
        assertFalse(j.checkAway(false, 100))
        assertFalse(j.checkAway(true, 600))   // came back -> timer resets
        assertFalse(j.checkAway(false, 700))
        assertTrue(j.checkAway(false, 1800))
        assertTrue(j.stoppedByUser)
        assertEquals(CacheJob.Step.FINISHED, j.step)
        assertEquals(listOf("a", "b", "c"), j.skipped)
        assertTrue(j.cleaned.isEmpty())
    }

    @Test fun stopAfterAppDoneDoesNotCountTwice() {
        val j = CacheJob(listOf("a", "b"))
        j.advance(0); j.opened(0); j.appDone(true); j.stop()
        assertEquals(listOf("a"), j.cleaned); assertEquals(listOf("b"), j.skipped)
    }

    @Test fun emptyJobFinishesRightAway() {
        val j = CacheJob(emptyList())
        assertNull(j.advance(0)); assertEquals(CacheJob.Step.FINISHED, j.step)
    }
}
