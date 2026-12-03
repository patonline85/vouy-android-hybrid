package vn.io.vouy.app.notifications

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import vn.io.vouy.app.R
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.ui.MainActivity
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit

data class LunarEventEntry(
    val solarKey: String,
    val lunarKey: String,
    val eventName: String,
    val maxCount: Int,
    val note: String
)

object LunarReminderScheduler {

    private const val WORK_NAME = "vouy_lunar_reminder_periodic"

    fun ensureScheduled(context: Context) {
        val work = PeriodicWorkRequestBuilder<LunarReminderWorker>(6, TimeUnit.HOURS)
            .setInitialDelay(15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            work
        )
    }

    /**
     * Phân tích bảng Markdown lịch LPĐSHV (2026.txt) giống logic của index.html.
     */
    fun parseLpdshvMarkdown(raw: String): Map<String, LunarEventEntry> {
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

class LunarReminderWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
        val lunarEnabled = prefs.getBoolean("remind_lunar", true)
        val dailyChantEnabled = prefs.getBoolean("remind_daily_chant", false)

        val now = Calendar.getInstance()
        val hour = now.get(Calendar.HOUR_OF_DAY)
        val todayTag = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now.time)

        if (lunarEnabled) {
            val raw = VouyApplication.instance.snapshotStore.readLunarCalendarRaw()
            if (raw.isNotBlank()) {
                val map = LunarReminderScheduler.parseLpdshvMarkdown(raw)

                // Nhắc tối hôm trước (18h-22h) cho ngày lễ ngày mai
                if (hour in 18..22 && prefs.getString("last_lunar_eve_tag", "") != todayTag) {
                    val tomorrow = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }
                    val tKey = String.format(
                        Locale.US,
                        "%02d/%02d",
                        tomorrow.get(Calendar.DAY_OF_MONTH),
                        tomorrow.get(Calendar.MONTH) + 1
                    )
                    map[tKey]?.let { ev ->
                        val countStr = if (ev.maxCount > 0) " • Tối đa ${ev.maxCount} biến LPĐSHV" else ""
                        showReminder(
                            notifId = 9001,
                            title = "Ngày mai: ${ev.eventName}",
                            body = "Âm lịch ${ev.lunarKey}$countStr. Hoan hỉ sắp xếp thời gian niệm tụng.",
                            url = "https://lich.vouy.io.vn/"
                        )
                        prefs.edit().putString("last_lunar_eve_tag", todayTag).apply()
                    }
                }

                // Nhắc buổi sáng hôm lễ (05h-09h)
                if (hour in 5..9 && prefs.getString("last_lunar_morning_tag", "") != todayTag) {
                    val todayKey = String.format(
                        Locale.US,
                        "%02d/%02d",
                        now.get(Calendar.DAY_OF_MONTH),
                        now.get(Calendar.MONTH) + 1
                    )
                    map[todayKey]?.let { ev ->
                        val countStr = if (ev.maxCount > 0) " (Tối đa ${ev.maxCount} biến LPĐSHV)" else ""
                        showReminder(
                            notifId = 9002,
                            title = "Hôm nay: ${ev.eventName}",
                            body = "Âm lịch ${ev.lunarKey}$countStr. Chúc bạn một ngày an lạc tinh tấn.",
                            url = "https://lich.vouy.io.vn/"
                        )
                        prefs.edit().putString("last_lunar_morning_tag", todayTag).apply()
                    }
                }
            }
        }

        if (dailyChantEnabled && hour in 19..21 && prefs.getString("last_daily_chant_tag", "") != todayTag) {
            showReminder(
                notifId = 9003,
                title = "Nhắc Niệm Kinh Hàng Ngày",
                body = "Đã đến thời khóa tĩnh tâm niệm kinh. Chạm để mở Tiện Ích Niệm Kinh Vô Úy.",
                url = "https://niemkinh.vouy.io.vn/"
            )
            prefs.edit().putString("last_daily_chant_tag", todayTag).apply()
        }

        return Result.success()
    }

    private fun showReminder(notifId: Int, title: String, body: String, url: String) {
        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(url)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            applicationContext,
            notifId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(applicationContext, VouyApplication.CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_lotus_notif)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        val nm = applicationContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(notifId, notif) }
    }
}

class BootReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            LunarReminderScheduler.ensureScheduled(context)
        }
    }
}
