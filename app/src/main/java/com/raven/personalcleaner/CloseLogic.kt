package com.raven.personalcleaner

import java.util.Locale

/**
 * Rules for "Close all apps", free of Android classes so they can be tested.
 * It only ever presses "Force stop" and the OK that follows. Never Uninstall, Disable or Clear.
 */
object CloseLogic {
    data class App(val pkg: String, val label: String, val google: Boolean)

    private fun norm(s: CharSequence?) = (s ?: "").toString().lowercase(Locale.ROOT).replace(Regex("[^\\p{L} ]"), " ").replace(Regex("\\s+"), " ").trim()

    private val stop = setOf("force stop", "force close", "stop app", "beenden erzwingen", "stoppen erzwingen", "forzar detención", "forzar cierre", "forcer l arrêt", "forçar parada", "termina", "arresto forzato")

    fun isForceStop(label: CharSequence?) = norm(label) in stop

    /** The "yes" in the question that comes after Force stop. [id] must be a pop-up's own yes button. */
    fun isConfirm(id: CharSequence?, label: CharSequence?): Boolean =
        id?.toString() == "android:id/button1" && norm(label).let { it in stop || it in setOf("ok", "aceptar") }

    /** These keep the phone itself working, so they are never on the list. */
    private val core = setOf("android", "com.android.settings", "com.android.systemui", "com.android.phone", "com.android.server.telecom",
        "com.google.android.gms", "com.google.android.gsf", "com.google.android.permissioncontroller", "com.google.android.packageinstaller", "com.google.android.webview")

    fun isGoogle(pkg: String) = pkg == "com.android.chrome" || pkg == "com.android.vending" || pkg.startsWith("com.google.android.") || pkg.startsWith("com.google.ar.")

    /** Google helpers with no icon that still run in the background, like Android Auto and Digital Wellbeing. */
    private fun hiddenGoogle(pkg: String) = pkg.startsWith("com.google.android.apps.") || pkg == "com.google.android.projection.gearhead" || pkg == "com.google.android.googlequicksearchbox"

    /** [inUse] = this app, the home screen, the keyboard, the phone dialer and accessibility helpers. */
    fun belongs(pkg: String, hasIcon: Boolean, alreadyStopped: Boolean, inUse: Set<String>): Boolean =
        !alreadyStopped && pkg !in core && pkg !in inUse && (hasIcon || hiddenGoogle(pkg))

    /** Google's apps first, then A to Z. */
    fun sort(l: List<App>) = l.sortedWith(compareByDescending<App> { it.google }.thenBy { it.label.lowercase(Locale.ROOT) })
}
