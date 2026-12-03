package vn.io.vouy.app.notifications

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import vn.io.vouy.app.R
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.ui.MainActivity
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

data class LunarEventEntry(
    val solarKey: String,
    val lunarKey: String,
    val eventName: String,
    val maxCount: Int,
    val note: String
)

/**
 * Bộ đặt lịch nhắc Lịch Âm LPĐSHV (19:00 tối trước lễ & 06:00 sáng hôm lễ)
 * và nhắc thời khóa Niệm Kinh hằng ngày chính xác tới từng giây (setExactAndAllowWhileIdle).
 */
object LunarReminderScheduler {

    const val ACTION_EVE_LUNAR = "vn.io.vouy.app.ALARM_EVE_LUNAR"
    const val ACTION_MORNING_LUNAR = "vn.io.vouy.app.ALARM_MORNING_LUNAR"
    const val ACTION_DAILY_CHANT = "vn.io.vouy.app.ALARM_DAILY_CHANT"

    fun canUseExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return am.canScheduleExactAlarms()
    }

    fun clearTodayDeliveredFlags(context: Context) {
        context.getSharedPreferences("vouy_settings", Context.MODE_PRIVATE).edit()
            .remove("last_lunar_eve_tag")
            .remove("last_lunar_morning_tag")
            .remove("last_daily_chant_tag")
            .apply()
    }

    fun scheduleAll(context: Context) {
        val prefs = context.getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
        val lunarEnabled = prefs.getBoolean("remind_lunar", true)
        val chantEnabled = prefs.getBoolean("remind_daily_chant", false)
        val chantHour = prefs.getInt("chant_hour", 19)
        val chantMinute = prefs.getInt("chant_minute", 30)

        if (lunarEnabled) {
            scheduleDailyAlarm(context, ACTION_EVE_LUNAR, 8101, 19, 0)
            scheduleDailyAlarm(context, ACTION_MORNING_LUNAR, 8102, 6, 0)
        } else {
            cancelAlarm(context, ACTION_EVE_LUNAR, 8101)
            cancelAlarm(context, ACTION_MORNING_LUNAR, 8102)
        }

        if (chantEnabled) {
            scheduleDailyAlarm(context, ACTION_DAILY_CHANT, 8103, chantHour, chantMinute)
        } else {
            cancelAlarm(context, ACTION_DAILY_CHANT, 8103)
        }
    }

    private fun scheduleDailyAlarm(context: Context, action: String, reqCode: Int, hour: Int, minute: Int) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildPendingIntent(context, action, reqCode)

        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis() + 5_000L) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }

        runCatching {
            if (canUseExactAlarms(context)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            }
        }
    }

    private fun cancelAlarm(context: Context, action: String, reqCode: Int) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(buildPendingIntent(context, action, reqCode))
    }

    private fun buildPendingIntent(context: Context, action: String, reqCode: Int): PendingIntent {
        val intent = Intent(context, LunarAlarmReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun sendTestNotification(context: Context): Boolean {
        return showHighPriorityNotification(
            context = context,
            channelId = VouyApplication.CHANNEL_REMINDERS,
            notifId = 9099,
            title = "Thông báo Vô Úy hoạt động tốt",
            body = "Bạn sẽ nhận được nhắc Mùng 1/Rằm, giờ Niệm Kinh và bài Pháp Thoại/Blog mới ngay tại đây.",
            url = "https://vouy.io.vn/"
        )
    }

    fun showHighPriorityNotification(
        context: Context,
        channelId: String,
        notifId: Int,
        title: String,
        body: String,
        url: String
    ): Boolean {
        val openIntent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(url)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_lotus_notif)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching {
            nm.notify(notifId, notif)
            true
        }.getOrDefault(false)
    }

    fun parseLpdshvMarkdown(rawInput: String): Map<String, LunarEventEntry> {
        var raw = rawInput.trim()
        if (raw.startsWith("{")) {
            runCatching {
                val obj = JSONObject(raw)
                val inner = obj.optString("text", "")
                if (inner.isNotBlank()) raw = inner
            }
        }

        val bySolarDate = mutableMapOf<String, LunarEventEntry>()
        raw.lines().forEach { line ->
            val trimmed = line.trim()
            if (!trimmed.startsWith("|") || trimmed.contains("---")) return@forEach
            val cols = trimmed.split("|").map { it.trim().replace("**", "") }
            if (cols.size < 6) return@forEach

            val dateRaw = cols[1]
            val lunarRaw = cols[3]
            val eventRaw = cols[4]
            val countRaw = cols[5]
            val noteRaw = if (cols.size > 6) cols[6] else ""

            if (dateRaw.lowercase().contains("dương") || dateRaw.lowercase().contains("ngày")) return@forEach
            val parts = dateRaw.split("/")
            if (parts.size < 2) return@forEach

            val dd = parts[0].filter { it.isDigit() }.padStart(2, '0')
            val mm = parts[1].filter { it.isDigit() }.padStart(2, '0')
            if (dd.length != 2 || mm.length != 2) return@forEach

            val count = Regex("(\\d+)").find(countRaw)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val hasEvent = eventRaw.isNotBlank() && eventRaw != "..."
            if (!hasEvent && count <= 0) return@forEach

            val key = "$dd/$mm"
            bySolarDate[key] = LunarEventEntry(
                solarKey = key,
                lunarKey = lunarRaw,
                eventName = if (hasEvent) eventRaw else "Ngày Rằm / Mùng 1",
                maxCount = count,
                note = noteRaw
            )
        }
        return bySolarDate
    }
}

class LunarAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val prefs = context.getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
        val todayTag = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Calendar.getInstance().time)

        when (action) {
            LunarReminderScheduler.ACTION_EVE_LUNAR -> {
                if (prefs.getBoolean("remind_lunar", true) && prefs.getString("last_lunar_eve_tag", "") != todayTag) {
                    val raw = VouyApplication.instance.snapshotStore.readLunarCalendarRaw()
                    val map = LunarReminderScheduler.parseLpdshvMarkdown(raw)
                    val tomorrow = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1) }
                    val tKey = String.format(Locale.US, "%02d/%02d", tomorrow.get(Calendar.DAY_OF_MONTH), tomorrow.get(Calendar.MONTH) + 1)
                    map[tKey]?.let { ev ->
                        val countStr = if (ev.maxCount > 0) " • Tối đa ${ev.maxCount} biến LPĐSHV" else ""
                        LunarReminderScheduler.showHighPriorityNotification(
                            context,
                            VouyApplication.CHANNEL_REMINDERS,
                            9001,
                            "Ngày mai: ${ev.eventName}",
                            "Âm lịch ${ev.lunarKey}$countStr. Hoan hỉ sắp xếp thời gian niệm tụng.",
                            "https://lich.vouy.io.vn/"
                        )
                        prefs.edit().putString("last_lunar_eve_tag", todayTag).apply()
                    }
                }
            }
            LunarReminderScheduler.ACTION_MORNING_LUNAR -> {
                if (prefs.getBoolean("remind_lunar", true) && prefs.getString("last_lunar_morning_tag", "") != todayTag) {
                    val raw = VouyApplication.instance.snapshotStore.readLunarCalendarRaw()
                    val map = LunarReminderScheduler.parseLpdshvMarkdown(raw)
                    val now = Calendar.getInstance()
                    val todayKey = String.format(Locale.US, "%02d/%02d", now.get(Calendar.DAY_OF_MONTH), now.get(Calendar.MONTH) + 1)
                    map[todayKey]?.let { ev ->
                        val countStr = if (ev.maxCount > 0) " (Tối đa ${ev.maxCount} biến LPĐSHV)" else ""
                        LunarReminderScheduler.showHighPriorityNotification(
                            context,
                            VouyApplication.CHANNEL_REMINDERS,
                            9002,
                            "Hôm nay: ${ev.eventName}",
                            "Âm lịch ${ev.lunarKey}$countStr. Chúc bạn một ngày an lạc tinh tấn.",
                            "https://lich.vouy.io.vn/"
                        )
                        prefs.edit().putString("last_lunar_morning_tag", todayTag).apply()
                    }
                }
            }
            LunarReminderScheduler.ACTION_DAILY_CHANT -> {
                if (prefs.getBoolean("remind_daily_chant", false) && prefs.getString("last_daily_chant_tag", "") != todayTag) {
                    LunarReminderScheduler.showHighPriorityNotification(
                        context,
                        VouyApplication.CHANNEL_REMINDERS,
                        9003,
                        "Nhắc Thời Khóa Niệm Kinh",
                        "Đã đến giờ tĩnh tâm niệm kinh hằng ngày. Chạm để mở Tiện Ích Niệm Kinh Vô Úy.",
                        "https://niemkinh.vouy.io.vn/"
                    )
                    prefs.edit().putString("last_daily_chant_tag", todayTag).apply()
                }
            }
        }

        LunarReminderScheduler.scheduleAll(context)
    }
}

class BootReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            LunarReminderScheduler.scheduleAll(context)
            ContentUpdateWorker.ensureScheduled(context)
        }
    }
}
