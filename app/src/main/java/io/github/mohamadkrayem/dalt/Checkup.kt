package io.github.mohamadkrayem.dalt

import android.Manifest
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import androidx.annotation.StringRes

/** What an app may use, in the order in which it is listed. */
enum class Access(@StringRes val title: Int, @StringRes val text: Int) {
    SCREEN(R.string.access_screen, R.string.access_screen_text),
    NOTIFICATIONS(R.string.access_notifications, R.string.access_notifications_text),
    ADMIN(R.string.access_admin, R.string.access_admin_text),
    OVERLAY(R.string.access_overlay, R.string.access_overlay_text),
    CAMERA(R.string.access_camera, R.string.access_camera_text),
    MICROPHONE(R.string.access_microphone, R.string.access_microphone_text),
    LOCATION_ALWAYS(R.string.access_location_always, R.string.access_location_always_text),
    LOCATION(R.string.access_location, R.string.access_location_text),
    CONTACTS(R.string.access_contacts, R.string.access_contacts_text),
    SMS(R.string.access_sms, R.string.access_sms_text),
    CALLS(R.string.access_calls, R.string.access_calls_text),
    CALENDAR(R.string.access_calendar, R.string.access_calendar_text),
    PHOTOS(R.string.access_photos, R.string.access_photos_text),
    FILES(R.string.access_files, R.string.access_files_text),
}

class AppAccess(
    val name: String,
    val label: String,
    val preinstalled: Boolean,
    val isGame: Boolean,
    val access: Set<Access>,
    /** The user's own choice for messages or calls, which needs access to them. */
    val isDefault: Boolean = false,
)

/** Finds what is worth a look. Only fixed rules, so that each result can be explained. */
object Checkup {
    private val POWERFUL = setOf(Access.SCREEN, Access.NOTIFICATIONS, Access.ADMIN, Access.LOCATION_ALWAYS, Access.SMS, Access.CALLS)
    private val ODD_FOR_GAMES = setOf(Access.CAMERA, Access.MICROPHONE, Access.LOCATION, Access.CONTACTS, Access.CALENDAR)
    private val ODD_FOR_TOOLS = setOf(Access.MICROPHONE, Access.CONTACTS, Access.CALENDAR)
    private val TOOLS = Regex("\\b(flashlight|torch|calculator|wallpapers?|qr|barcode)\\b", RegexOption.IGNORE_CASE)

    enum class Reason { POWERFUL, GAME, TOOL }

    /** Why [access] of [app] is worth a look, or null. */
    fun reason(app: AppAccess, access: Access): Reason? = when {
        app.preinstalled || access !in app.access -> null
        access in POWERFUL -> if (app.isDefault && (access == Access.SMS || access == Access.CALLS)) null else Reason.POWERFUL
        app.isGame && access in ODD_FOR_GAMES -> Reason.GAME
        TOOLS.containsMatchIn(app.label) && access in ODD_FOR_TOOLS -> Reason.TOOL
        else -> null
    }

    /** The key under which the user's "this is fine" is saved. */
    fun key(app: String, access: Access) = "$app|$access"

    /** What is worth a look, without what the user has [accepted]. */
    fun findings(app: AppAccess, accepted: Set<String>): List<Access> =
        app.access.filter { reason(app, it) != null && key(app.name, it) !in accepted }.sorted()
}

/** Reads what Android lets apps use. Slow; not for the main thread. */
class AccessReader(private val context: Context) {
    private val pm = context.packageManager
    private val ops = context.getSystemService(AppOpsManager::class.java)
    private val screenReaders = components("enabled_accessibility_services")
    private val notificationReaders = components("enabled_notification_listeners")
    private val admins = context.getSystemService(DevicePolicyManager::class.java).activeAdmins.orEmpty().map { it.packageName }.toSet()
    private val defaults = setOfNotNull(
        runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull(),
        context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage,
    )

    private fun components(setting: String): Set<String> =
        Settings.Secure.getString(context.contentResolver, setting).orEmpty().split(':')
            .mapNotNull { ComponentName.unflattenFromString(it)?.packageName }.toSet()

    /** [info] must include the permissions. */
    fun read(info: PackageInfo, app: ApplicationInfo): AppAccess {
        val flags = info.requestedPermissionsFlags ?: IntArray(0)
        val granted = info.requestedPermissions.orEmpty().filterIndexed { i, _ ->
            (flags.getOrElse(i) { 0 } and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0
        }.toSet()
        // Apps for very old Android versions hold everything they ask for; there, Android takes it away through "app ops".
        fun may(vararg permissions: String) = permissions.any { it in granted && !refused(it, app) }

        val location = may(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val always = location && (Build.VERSION.SDK_INT < 29 || may(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
        val oldStorage = Build.VERSION.SDK_INT < 33 || app.targetSdkVersion < 33
        val access = Access.entries.filter {
            when (it) {
                Access.SCREEN -> info.packageName in screenReaders
                Access.NOTIFICATIONS -> info.packageName in notificationReaders
                Access.ADMIN -> info.packageName in admins
                Access.OVERLAY -> special(Manifest.permission.SYSTEM_ALERT_WINDOW, "android:system_alert_window", info, granted, app)
                Access.CAMERA -> may(Manifest.permission.CAMERA)
                Access.MICROPHONE -> may(Manifest.permission.RECORD_AUDIO)
                Access.LOCATION_ALWAYS -> always
                Access.LOCATION -> location && !always
                Access.CONTACTS -> may(Manifest.permission.READ_CONTACTS)
                Access.SMS -> may(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
                Access.CALLS -> may(Manifest.permission.READ_CALL_LOG)
                Access.CALENDAR -> may(Manifest.permission.READ_CALENDAR)
                Access.PHOTOS -> may("android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO") ||
                    oldStorage && may(Manifest.permission.READ_EXTERNAL_STORAGE)
                Access.FILES -> Build.VERSION.SDK_INT >= 30 &&
                    special(Manifest.permission.MANAGE_EXTERNAL_STORAGE, "android:manage_external_storage", info, granted, app)
            }
        }.toSet()
        return AppAccess(
            info.packageName, app.loadLabel(pm).toString(),
            preinstalled = app.flags and ApplicationInfo.FLAG_SYSTEM != 0,
            isGame = isGame(app), access, isDefault = info.packageName in defaults,
        )
    }

    @Suppress("DEPRECATION") // The old flag is all there is before Android 8.
    private fun isGame(app: ApplicationInfo) = app.flags and ApplicationInfo.FLAG_IS_GAME != 0 ||
        Build.VERSION.SDK_INT >= 26 && app.category == ApplicationInfo.CATEGORY_GAME

    private fun refused(permission: String, app: ApplicationInfo): Boolean {
        if (app.targetSdkVersion >= 23) return false
        val op = AppOpsManager.permissionToOp(permission) ?: return false
        return mode(op, app) == AppOpsManager.MODE_IGNORED
    }

    /** Access with a switch of its own in Android's settings. */
    private fun special(permission: String, op: String, info: PackageInfo, granted: Set<String>, app: ApplicationInfo): Boolean {
        if (info.requestedPermissions?.contains(permission) != true) return false
        return when (mode(op, app)) {
            AppOpsManager.MODE_ALLOWED -> true
            AppOpsManager.MODE_DEFAULT -> permission in granted
            else -> false
        }
    }

    @Suppress("DEPRECATION")
    private fun mode(op: String, app: ApplicationInfo) =
        runCatching { ops.checkOpNoThrow(op, app.uid, app.packageName) }.getOrDefault(AppOpsManager.MODE_ERRORED)
}
