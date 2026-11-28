package uk.mr_biz.fourpdfs

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/**
 * The app's verbs as launcher shortcuts (long-press the icon; gesture apps and launchers offer
 * them by name), after the family's shape (4Dictate `GestureShortcuts.kt`). Published as
 * dynamic shortcuts on every start; the same list feeds [ShortcutPickerActivity] for
 * `ACTION_CREATE_SHORTCUT`. Budget: Android allows 15 per activity; five are used.
 *
 * Each verb is an intent action on [MainActivity]. 4PDFs binds NO keys of its own: a key for
 * any of these is recorded in 4Zones, which lists them through `ACTION_CREATE_SHORTCUT`.
 * See the note on [MainActivity.dispatchKeyEvent] for why.
 */
object AppShortcuts {
    const val ACTION_SCAN = "uk.mr_biz.fourpdfs.action.SCAN"
    const val ACTION_LIBRARY = "uk.mr_biz.fourpdfs.action.LIBRARY"
    const val ACTION_SETTINGS = "uk.mr_biz.fourpdfs.action.SETTINGS"
    const val ACTION_EXPORT_LATEST = "uk.mr_biz.fourpdfs.action.EXPORT_LATEST"

    /**
     * A shortcut that opens the app so the user can change page size, image quality and the rest
     * before scanning. [ACTION_SCAN] cannot serve: it opens the camera at
     * once, and the page size, image mode, JPEG quality and resolution cards live on the Scan
     * page (`OutputCards`), not in Settings. So this one lands there and starts nothing.
     */
    const val ACTION_OPEN = "uk.mr_biz.fourpdfs.action.OPEN"

    class Verb(val id: String, val action: String, val shortLabel: Int, val longLabel: Int, val icon: Int)

    val verbs = listOf(
        Verb("scan", ACTION_SCAN, R.string.shortcut_scan, R.string.shortcut_scan_long, R.drawable.ic_shortcut_scan),
        Verb("library", ACTION_LIBRARY, R.string.shortcut_library, R.string.shortcut_library_long, R.drawable.ic_shortcut_library),
        Verb("settings", ACTION_SETTINGS, R.string.shortcut_settings, R.string.shortcut_settings_long, R.drawable.ic_shortcut_settings),
        Verb("export", ACTION_EXPORT_LATEST, R.string.shortcut_export, R.string.shortcut_export_long, R.drawable.ic_shortcut_export),
        Verb("open", ACTION_OPEN, R.string.shortcut_open, R.string.shortcut_open_long, R.drawable.ic_shortcut_open),
    )

    /**
     * **`fourpdfs://<host>` NAMES A VERB, AND THESE HOSTS ARE FIXED.** 4Zones stores a link's
     * address and binds a key to it, so renaming a host breaks a key somebody set. Declared on
     * [MainActivity] with VIEW + DEFAULT and deliberately NO BROWSABLE: an address that makes the
     * app act must not be one a web page can fire, and with BROWSABLE any page could. An app that
     * knows the address can still fire it explicitly, which is the point — that is how 4Zones
     * does it. The build enforces the rule (`checkNoBrowsableTrigger`).
     */
    private val hosts = mapOf(
        "open" to ACTION_OPEN,
        "scan" to ACTION_SCAN,
        "export-latest" to ACTION_EXPORT_LATEST,
        "library" to ACTION_LIBRARY,
        "settings" to ACTION_SETTINGS,
    )

    /**
     * The host names, so a test can enumerate the table instead of repeating it. The names
     * themselves are pinned one by one in `AppShortcutsTest`; what this is for is the other
     * question — whether every verb has an address and every address a verb.
     */
    internal val hostNames: Set<String> get() = hosts.keys

    /**
     * The verb `<scheme>://<host>` names, or null for anything else. Pure, so the host table is
     * asserted on the host JVM (`AppShortcutsTest`) rather than needing a device for a map lookup.
     * Scheme and host are matched case-insensitively, as Android itself lower-cases them.
     *
     * **An unknown host resolves to no verb, and the activity still starts.** The manifest filter
     * matches on the scheme alone, so `fourpdfs://setings` brings 4PDFs forward and then does
     * nothing. That is deliberate: naming the five hosts in the manifest as well would make a
     * second list to keep in step, and a verb added to the table but forgotten there would be
     * UNREACHABLE by address — a dead row in 4Zones and a key that never works, which is worse
     * than an address that opens the app and fires nothing.
     */
    fun actionForHost(scheme: String?, host: String?): String? =
        if (!scheme.equals("fourpdfs", ignoreCase = true)) null else hosts[host?.lowercase()]

    /** [actionForHost] for a real address. */
    fun actionForLink(uri: android.net.Uri?): String? = actionForHost(uri?.scheme, uri?.host)

    fun intentFor(context: Context, verb: Verb): Intent =
        Intent(verb.action, null, context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    fun info(context: Context, verb: Verb): ShortcutInfoCompat =
        ShortcutInfoCompat.Builder(context, verb.id)
            .setShortLabel(context.getString(verb.shortLabel))
            .setLongLabel(context.getString(verb.longLabel))
            .setIcon(IconCompat.createWithResource(context, verb.icon))
            .setIntent(intentFor(context, verb))
            .build()

    /** Publish (or refresh) the dynamic shortcuts. Safe to call on every start. */
    fun publish(context: Context) {
        try {
            ShortcutManagerCompat.setDynamicShortcuts(context, verbs.map { info(context, it) })
        } catch (e: Exception) {
            android.util.Log.w("AppShortcuts", "could not publish shortcuts", e)
        }
    }
}
