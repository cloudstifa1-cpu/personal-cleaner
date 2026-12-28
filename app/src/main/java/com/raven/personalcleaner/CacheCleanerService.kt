package com.raven.personalcleaner

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Presses "Storage & cache" → "Clear cache" in Android Settings for the apps YOU picked.
 * It does nothing at all unless a cleaning run was started from the Personal Cleaner app,
 * it only acts inside the Settings app, and it never presses "Clear storage".
 * For "Close all apps" it presses "Force stop" and its OK instead, and nothing else.
 */
class CacheCleanerService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { step(); if (job != null) handler.postDelayed(this, 450) }
    }

    override fun onServiceConnected() { instance = this }
    override fun onDestroy() { instance = null; job?.stop(); finish(); super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun start(packages: List<String>, close: Boolean = false) {
        job = CacheJob(packages, close = close)
        handler.removeCallbacks(tick)
        openNext()
        handler.postDelayed(tick, 900)
    }

    private fun openNext() {
        val j = job ?: return
        val pkg = j.advance(SystemClock.uptimeMillis())
        if (pkg == null) { finish(); return }
        onProgress?.invoke(j)
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            j.opened(SystemClock.uptimeMillis())
        } catch (e: Exception) { j.appDone(false); openNext() }
    }

    private fun step() {
        val j = job ?: return
        val now = SystemClock.uptimeMillis()
        val root = rootInActiveWindow
        val inSettings = root != null && CacheLogic.isSettingsPackage(root.packageName)
        if (j.checkAway(inSettings || j.step == CacheJob.Step.OPEN_APP_INFO, now)) { finish(); return }
        if (j.checkTimeout(now)) { openNext(); return }
        if (!inSettings) return
        when (j.step) {
            CacheJob.Step.FIND_STORAGE -> {
                val n = findNode(root!!) { CacheLogic.isStorageEntry(it) }
                if (n != null) { if (clickUp(n)) j.storageClicked(now) }
                else scrollDown(root)
            }
            CacheJob.Step.FIND_CLEAR -> {
                val n = findNode(root!!) { CacheLogic.isClearCacheButton(it) }
                if (n != null) {
                    val ok = if (n.isEnabled) clickUp(n) else true // greyed out = nothing to clear
                    if (ok) { j.appDone(true); handler.postDelayed({ openNext() }, 500) }
                } else scrollDown(root)
            }
            CacheJob.Step.FIND_STOP -> {
                val n = findNode(root!!) { CloseLogic.isForceStop(it) }
                if (n == null) scrollDown(root)
                else if (!n.isEnabled) { j.appDone(true); openNext() }      // greyed out = already closed, or Android won't allow it
                else if (clickUp(n)) j.stopClicked(now)
            }
            CacheJob.Step.CONFIRM_STOP -> {
                val yes = root!!.findAccessibilityNodeInfosByViewId("android:id/button1").firstOrNull { CloseLogic.isConfirm(it.viewIdResourceName, it.text) }
                if (yes != null && clickUp(yes)) { j.appDone(true); handler.postDelayed({ openNext() }, 600) }
            }
            else -> {}
        }
    }

    private fun findNode(root: AccessibilityNodeInfo, test: (CharSequence?) -> Boolean): AccessibilityNodeInfo? {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var seen = 0
        while (stack.isNotEmpty() && seen < 600) {
            val n = stack.removeLast(); seen++
            if (n.isVisibleToUser && (test(n.text) || (n.text == null && test(n.contentDescription)))) return n
            for (i in n.childCount - 1 downTo 0) n.getChild(i)?.let { stack.add(it) }
        }
        return null
    }

    private fun clickUp(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        var hops = 0
        while (n != null && hops < 6) {
            if (n.isClickable && n.isEnabled) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            n = n.parent; hops++
        }
        return false
    }

    private fun scrollDown(root: AccessibilityNodeInfo) {
        val stack = ArrayDeque<AccessibilityNodeInfo>(); stack.add(root)
        while (stack.isNotEmpty()) {
            val n = stack.removeLast()
            if (n.isScrollable) { n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD); return }
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
        }
    }

    private fun finish() {
        handler.removeCallbacks(tick)
        val j = job ?: return
        job = null
        if (j.close) lastClose = j else lastResult = j
        performGlobalAction(GLOBAL_ACTION_BACK)
        try {
            startActivity(Intent(this, if (j.close) CloseActivity::class.java else CacheActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(CacheActivity.EXTRA_FINISHED, true))
        } catch (_: Exception) {}
    }

    companion object {
        var instance: CacheCleanerService? = null; private set
        var job: CacheJob? = null; private set
        var lastResult: CacheJob? = null
        var lastClose: CacheJob? = null
        var onProgress: ((CacheJob) -> Unit)? = null
    }
}
