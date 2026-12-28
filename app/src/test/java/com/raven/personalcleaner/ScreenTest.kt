package com.raven.personalcleaner

import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Opens the real screens and draws them. Pictures land in app/build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31], qualifiers = "w360dp-h740dp-xhdpi")
class ScreenTest {
    private val act = Robolectric.buildActivity(MainActivity::class.java).setup().get()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun seen() = all(act.window.decorView).filter { it.isShown }.filterIsInstance<TextView>()
    private fun words() = seen().map { it.text.toString() }
    private fun tap(s: String) { seen().first { it.text.toString() == s }.performClick(); settle() }
    private fun settle() { repeat(15) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idle() } }
    private fun shot(name: String, v: View = act.window.decorView) {
        settle()
        v.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1480, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 720, 1480); settle()
        val b = Bitmap.createBitmap(720, 1480, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File("build/screens").mkdirs(); File("build/screens/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun doc(name: String, text: String, date: Long): Item {
        val f = File(act.cacheDir, name).apply { writeText(text) }
        return Item(-1, Uri.fromFile(f), name, f.length(), date, f.absolutePath, "Download/", Kind.DOC)
    }
    private val letter = "Dear Office,\n\nPlease find my application enclosed. I am asking for a review of the record.\n\nThank you for your time.\n" .repeat(3)
    private fun found(): List<Group> {
        val a = doc("Zebra letter.txt", letter, 1_700_000_000); val b = doc("Letter copy.txt", letter + " ", 1_750_000_000)
        val c = doc("Budget.csv", "Rent,500\nPower,80\nWater,40\nPhone,60\n", 1_760_000_000); val d = doc("Budget (1).csv", "Rent,500\nPower,80\nWater,40\nPhone,60\n", 1_720_000_000)
        return listOf(Group(mutableListOf(a, b), b, "Same words"), Group(mutableListOf(c, d), d, "Same words"))
    }

    @Test fun menuHasAButtonForEachTypeAndLevel() {
        val w = words()
        listOf("Pictures", "Videos", "Documents", "Music", "Other files", "Sorted copies", "Trash", "Clear app cache", "Close all apps", "Exact", "Very close", "Medium", "Loose")
            .forEach { assertTrue(it, it in w) }
        shot("menu")
        tap("Loose"); assertTrue(Level.LOOSE.hint in words())
    }

    @Test fun resultsSortTickAndPlanFolders() {
        act.showGroups(found(), MainActivity.Mode.FOUND); shot("documents")
        fun names() = seen().map { it.text.toString() }.filter { it.contains("Download") }.map { it.substringBefore("\n") }
        assertEquals("Budget.csv", names().first())
        tap("Name"); shot("name"); assertEquals("Budget (1).csv", names().first())
        tap("Oldest"); shot("oldest"); assertEquals("Zebra letter.txt", names().first())
        // Nothing ticked: every extra is sorted, the kept copy never is.
        assertEquals(setOf("Zebra letter.txt", "Budget.csv"), act.toSort().flatMap { it.second }.map { it.name }.toSet())
        tap("Tick the extras")
        assertTrue(words().any { it.startsWith("Delete 1 ticked") })
        assertEquals(listOf("Zebra letter.txt"), act.toSort().flatMap { it.second }.map { it.name })
        shot("ticked")
    }

    @Test fun trashCanRecoverOrDelete() {
        val g = found()
        act.showGroups(listOf(Group((g[0].items + g[1].items).toMutableList(), title = "Documents")), MainActivity.Mode.TRASH)
        shot("trash"); tap("Tick all")
        assertTrue(words().any { it.startsWith("Recover 4") }); assertTrue(words().any { it.startsWith("Delete 4 forever") })
    }

    @Test fun viewShowsTheWholeDocument() {
        val d = Viewer(act, found()[0].items[0]) {}.show(); settle()
        assertTrue(all(d.window!!.decorView).filterIsInstance<TextView>().any { it.text.contains("review of the record") })
        shot("view", d.window!!.decorView)
    }

    @Test fun cacheScreenStillOpens() {
        val c = Robolectric.buildActivity(CacheActivity::class.java).setup().get(); settle()
        assertTrue(all(c.window.decorView).filterIsInstance<TextView>().any { it.text == "Clear app cache" })
        shot("cache", c.window.decorView)
    }

    private fun install(pkg: String, label: String, icon: Boolean = true, stopped: Boolean = false) {
        val pm = shadowOf(act.packageManager)
        pm.installPackage(android.content.pm.PackageInfo().apply {
            packageName = pkg
            applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = pkg; name = label; nonLocalizedLabel = label; enabled = true; flags = if (stopped) android.content.pm.ApplicationInfo.FLAG_STOPPED else 0 }
        })
        if (icon) {
            val c = android.content.ComponentName(pkg, "$pkg.Main")
            pm.addActivityIfNotPresent(c)
            pm.addIntentFilterForActivity(c, android.content.IntentFilter(android.content.Intent.ACTION_MAIN).apply { addCategory(android.content.Intent.CATEGORY_LAUNCHER) })
        }
    }

    @Test fun closeAppsListsOpenAppsAndRemembersWhatToLeave() {
        install("com.android.chrome", "Chrome"); install("com.google.android.youtube", "YouTube"); install("com.google.android.apps.wellbeing", "Digital Wellbeing", icon = false)
        install("com.game.fun", "Fun Game"); install("com.old.closed", "Closed One", stopped = true); install("com.google.android.gms", "Google Play services"); install("com.hidden.helper", "Helper", icon = false)
        val c = Robolectric.buildActivity(CloseActivity::class.java).setup().get(); settle()
        shot("close", c.window.decorView)
        fun w() = all(c.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
        listOf("Chrome", "YouTube", "Digital Wellbeing", "Fun Game").forEach { assertTrue("$it in ${w()}", it in w()) }
        listOf("Closed One", "Google Play services", "Helper", "Personal Cleaner").forEach { assertFalse(it, it in w()) }
        assertTrue("${w()}", "Close 4 app(s)" in w())
        all(c.window.decorView).filterIsInstance<TextView>().first { it.text == "Google only" }.performClick(); settle()
        assertTrue("Close 3 app(s)" in w())
        val again = Robolectric.buildActivity(CloseActivity::class.java).setup().get(); settle()
        assertTrue(all(again.window.decorView).filterIsInstance<TextView>().any { it.text.toString() == "Close 3 app(s)" })
    }
}
