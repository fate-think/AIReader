package me.aireader.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

data class QuickReadPreference(val guideCompleted: Boolean = false, val enabled: Boolean = false)

class QuickReadSettings(private val context: Context) {
    private val guideKey = booleanPreferencesKey("quick_read_guide_completed")
    private val enabledKey = booleanPreferencesKey("quick_read_notification_enabled")
    val preferences: Flow<QuickReadPreference> = context.dataStore.data.map {
        QuickReadPreference(it[guideKey] ?: false, it[enabledKey] ?: false)
    }

    suspend fun setEnabled(enabled: Boolean) {
        context.dataStore.edit { it[guideKey] = true; it[enabledKey] = enabled }
    }
}

object QuickReadNotification {
    const val CHANNEL_ID = "aireader_quick_read_v1"
    const val NOTIFICATION_ID = 2106
    const val ACTION_IMPORT = "me.aireader.app.IMPORT_CLIPBOARD_FOR_READING"
    const val ACTION_OPEN = "me.aireader.app.OPEN_AIREADER"
    private const val EXTRA_TOKEN = "quick_read_action_token"
    private const val TOKEN_STORE = "quick_read_action_auth"

    private fun actionToken(context: Context): String {
        val store = context.getSharedPreferences(TOKEN_STORE, Context.MODE_PRIVATE)
        store.getString(EXTRA_TOKEN, null)?.let { return it }
        val token = UUID.randomUUID().toString()
        if (!store.edit().putString(EXTRA_TOKEN, token).commit())
            throw IllegalStateException("无法保存快捷阅读操作凭证。")
        return token
    }

    fun isAuthorizedImport(context: Context, intent: Intent): Boolean = try {
        intent.action == ACTION_IMPORT && intent.getStringExtra(EXTRA_TOKEN) == actionToken(context)
    } catch (_: Exception) { false }

    private fun manager(context: Context) =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun createChannel(context: Context) {
        val channel = NotificationChannel(CHANNEL_ID, "AIReader 快捷阅读",
            NotificationManager.IMPORTANCE_LOW).apply {
            description = "在通知栏提供剪贴板阅读快捷入口。"
            setSound(null, null)
            enableVibration(false)
        }
        manager(context).createNotificationChannel(channel)
    }

    fun allowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return false
        val manager = manager(context)
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun postIfAllowed(context: Context): Boolean = try {
        createChannel(context)
        if (!allowed(context)) false else {
            val open = pendingIntent(context, ACTION_OPEN, 0)
            val importAction = pendingIntent(context, ACTION_IMPORT, 1)
            val notification = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_quick_read_notification)
                .setContentTitle("AIReader · 快捷阅读")
                .setContentText("复制文字后，点击「剪贴板阅读」快速导入文章。")
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, "剪贴板阅读", importAction).build())
                .addAction(Notification.Action.Builder(null, "打开 AIReader", open).build())
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .build()
            manager(context).notify(NOTIFICATION_ID, notification)
            true
        }
    } catch (_: Exception) { false }

    fun cancel(context: Context) { manager(context).cancel(NOTIFICATION_ID) }

    private fun pendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            this.action = action
            if (action == ACTION_IMPORT) putExtra(EXTRA_TOKEN, actionToken(context))
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}

class QuickReadBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (withTimeoutOrNull(8000L) {
                    QuickReadSettings(context.applicationContext).preferences.first().enabled
                } == true)
                    QuickReadNotification.postIfAllowed(context)
            } catch (_: Exception) {
                // Normal app launch will retry if the system has not made storage available yet.
            } finally { pending.finish() }
        }
    }
}
