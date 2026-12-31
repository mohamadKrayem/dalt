package io.github.mohamadkrayem.dalt

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import kotlin.concurrent.thread

/** Freezing: Android turns the app off, so it can't run and has no icon. Its data stays. */
object AppControl {
    /** Android 12 is the first version that lets apps read the secret of a TLS connection, which [PhoneLink] needs. */
    @get:ChecksSdkIntAtLeast(api = 31)
    val supported get() = Build.VERSION.SDK_INT >= 31

    enum class Result { DONE, OFF, NOT_PAIRED, REFUSED }

    fun isFrozen(pm: PackageManager, app: String) =
        runCatching { pm.getApplicationEnabledSetting(app) }.getOrNull() == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER

    @RequiresApi(31)
    fun freeze(context: Context, app: String, on: Boolean): Result {
        if (!NAME.matches(app)) return Result.REFUSED
        val user = Process.myUid() / 100_000
        try {
            PhoneLink.run(context, if (on) "pm disable-user --user $user $app" else "pm enable --user $user $app")
        } catch (_: PhoneLink.NotPaired) {
            return Result.NOT_PAIRED
        } catch (_: Exception) {
            return Result.OFF
        }
        // What counts is what Android says now, not what the command printed.
        return if (isFrozen(context.packageManager, app) == on) Result.DONE else Result.REFUSED
    }

    private val NAME = Regex("[A-Za-z0-9_.]+")

    /** Apps that the phone can't do without, or that the user depends on right now. */
    class Essentials(private val context: Context) {
        private val pm = context.packageManager

        private fun handlers(intent: Intent) = pm.queryIntentActivities(intent, 0).map { it.activityInfo.packageName }

        @SuppressLint("QueryPermissionsNeeded") // Dalt may see all apps.
        private val names: Set<String> = buildSet {
            add(context.packageName)
            add("com.google.android.gms")
            add("com.android.vending")
            addAll(handlers(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)))
            addAll(handlers(Intent(Settings.ACTION_SETTINGS)))
            addAll(handlers(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)))
            addAll(handlers(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")))
            context.getSystemService(InputMethodManager::class.java).enabledInputMethodList.forEach { add(it.packageName) }
            context.getSystemService(DevicePolicyManager::class.java).activeAdmins?.forEach { add(it.packageName) }
            Settings.Secure.getString(context.contentResolver, "enabled_accessibility_services").orEmpty().split(':')
                .forEach { service -> ComponentName.unflattenFromString(service)?.let { add(it.packageName) } }
            context.getSystemService(TelecomManager::class.java)?.let { it.defaultDialerPackage?.let(::add); it.systemDialerPackageOrNull()?.let(::add) }
            runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()?.let(::add)
            if (Build.VERSION.SDK_INT >= 26) WebView.getCurrentWebViewPackage()?.let { add(it.packageName) }
        }

        private fun TelecomManager.systemDialerPackageOrNull() = if (Build.VERSION.SDK_INT >= 29) systemDialerPackage else null

        fun contains(app: ApplicationInfo) = app.packageName in names ||
            app.uid % 100_000 < Process.FIRST_APPLICATION_UID || // Shares its identity with Android itself.
            app.flags and ApplicationInfo.FLAG_PERSISTENT != 0
    }
}

/**
 * Takes the pairing code from a notification. Android's window with the code closes as soon as
 * the user leaves it, so they can't type the code into Dalt itself.
 */
class PairReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!AppControl.supported) return
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(CODE)?.filter(Char::isDigit)?.toString().orEmpty()
        val pending = goAsync()
        show(context, R.string.pairing, R.string.pairing_text, asks = false)
        thread {
            try {
                PhoneLink.pair(context, code)
                Prefs(context).paired = true
                show(context, R.string.paired, R.string.paired_text, asks = false)
            } catch (_: PhoneLink.Unreachable) {
                show(context, R.string.pair_not_found, R.string.pair_not_found_text, asks = true)
            } catch (_: Exception) {
                show(context, R.string.pair_failed, R.string.pair_failed_text, asks = true)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val CODE = "code"
        private const val CHANNEL = "pairing"
        private const val ID = 3

        fun ask(context: Context) = show(context, R.string.pair_ask, R.string.pair_ask_text, asks = true)

        private fun show(context: Context, title: Int, text: Int, asks: Boolean) {
            if (!AppControl.supported) return
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.control), NotificationManager.IMPORTANCE_HIGH))
            val open = Intent(context, MainActivity::class.java).putExtra(MainActivity.OPEN_CONTROL, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP) // Android's settings are open on top of Dalt
            val builder = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_freeze)
                .setContentTitle(context.getString(title))
                .setContentText(context.getString(text))
                .setStyle(Notification.BigTextStyle().bigText(context.getString(text)))
                .setGroup(CHANNEL) // Not bundled with what is being blocked, so that the code field is easy to reach.
                .setOnlyAlertOnce(!asks)
                .setAutoCancel(true)
            if (asks) {
                builder.setTimeoutAfter(10 * 60_000L) // Nobody typed a code: nothing stays behind.
                // Mutable, because Android puts the typed code into it.
                val reply = PendingIntent.getBroadcast(context, 5, Intent(context, PairReceiver::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val label = context.getString(R.string.pair_enter)
                builder.addAction(
                    Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_freeze), label, reply)
                        .addRemoteInput(RemoteInput.Builder(CODE).setLabel(label).build()).build()
                )
            } else builder.setContentIntent(PendingIntent.getActivity(context, 7, open, PendingIntent.FLAG_IMMUTABLE))
            manager.notify(ID, builder.build())
        }
    }
}
