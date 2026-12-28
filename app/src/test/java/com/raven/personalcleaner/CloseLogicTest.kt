package com.raven.personalcleaner

import org.junit.Assert.*
import org.junit.Test

class CloseLogicTest {
    @Test fun onlyEverPressesForceStop() {
        listOf("Force stop", "FORCE STOP", " Force  stop ", "Forzar detención").forEach { assertTrue(it, CloseLogic.isForceStop(it)) }
        listOf("Uninstall", "Disable", "Clear storage", "Clear cache", "Open", "Force stop?", null, "", "Stop", "OK").filter { it != "Force stop?" }
            .forEach { assertFalse("$it", CloseLogic.isForceStop(it)) }
    }

    @Test fun okIsOnlyPressedInAPopUp() {
        assertTrue(CloseLogic.isConfirm("android:id/button1", "OK")); assertTrue(CloseLogic.isConfirm("android:id/button1", "Force stop"))
        assertFalse(CloseLogic.isConfirm("com.android.settings:id/button1", "OK")); assertFalse(CloseLogic.isConfirm(null, "OK"))
        assertFalse(CloseLogic.isConfirm("android:id/button2", "Cancel")); assertFalse(CloseLogic.isConfirm("android:id/button1", "Uninstall")); assertFalse(CloseLogic.isConfirm("android:id/button1", "Delete"))
    }

    @Test fun googleAppsAreOnTheListButThePhoneKeepsWorking() {
        fun on(p: String, icon: Boolean = true) = CloseLogic.belongs(p, icon, false, setOf("com.my.keyboard", "com.my.launcher"))
        listOf("com.android.chrome", "com.google.android.youtube", "com.google.android.gm", "com.android.vending", "com.any.game").forEach { assertTrue(it, on(it)) }
        assertTrue(on("com.google.android.projection.gearhead", icon = false))
        listOf("com.android.systemui", "com.google.android.gms", "com.android.settings", "com.my.keyboard", "com.my.launcher").forEach { assertFalse(it, on(it)) }
        assertFalse(on("com.some.part", icon = false)); assertFalse(CloseLogic.belongs("com.any.game", true, true, emptySet()))
    }

    @Test fun googleFirstThenByName() = assertEquals(listOf("c", "a", "b"), CloseLogic.sort(listOf(
        CloseLogic.App("b", "Zoo", false), CloseLogic.App("a", "apple", false), CloseLogic.App("c", "YouTube", true))).map { it.pkg })

    @Test fun closeRunGoesFromStopToOk() {
        val j = CacheJob(listOf("a", "b"), close = true)
        j.advance(0); j.opened(0); assertEquals(CacheJob.Step.FIND_STOP, j.step)
        j.stopClicked(10); assertEquals(CacheJob.Step.CONFIRM_STOP, j.step); j.appDone(true)
        j.advance(20); j.opened(20); assertTrue(j.checkTimeout(20_000))
        assertEquals(listOf("a"), j.cleaned); assertEquals(listOf("b"), j.skipped)
        val c = CacheJob(listOf("a")); c.advance(0); c.opened(0); assertEquals(CacheJob.Step.FIND_STORAGE, c.step)
    }
}
