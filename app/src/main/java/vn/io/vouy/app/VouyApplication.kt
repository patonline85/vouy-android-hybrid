package vn.io.vouy.app

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import vn.io.vouy.app.data.OfflineSnapshotStore
import vn.io.vouy.app.data.VouyDatabaseHelper
import vn.io.vouy.app.download.DownloadRepository
import vn.io.vouy.app.notifications.ContentUpdateWorker
import vn.io.vouy.app.notifications.LunarReminderScheduler

class VouyApplication : Application() {

    lateinit var database: VouyDatabaseHelper
        private set
    lateinit var downloadRepository: DownloadRepository
        private set
    lateinit var snapshotStore: OfflineSnapshotStore
        private set

    override fun onCreate() {
        applySavedNightModeBeforeUi()
        super.onCreate()
        instance = this
        createNotificationChannels()
        database = VouyDatabaseHelper(this)
        downloadRepository = DownloadRepository(this, database)
        snapshotStore = OfflineSnapshotStore(this)
        LunarReminderScheduler.scheduleAll(this)
        ContentUpdateWorker.ensureScheduled(this)
    }

    private fun applySavedNightModeBeforeUi() {
        val prefs = getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
        when (prefs.getString("theme_mode", "system")) {
            "dark" -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
            "light" -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
            else -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return

        val mediaChannel = NotificationChannel(
            CHANNEL_MEDIA,
            "Trình phát Radio Pháp Thoại",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Hiển thị điều khiển phát Pháp Thoại trên thanh thông báo và màn hình khóa"
            setShowBadge(false)
        }

        val downloadChannel = NotificationChannel(
            CHANNEL_DOWNLOADS,
            "Tải Pháp Thoại & Xuất Tệp",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Tiến trình tải Pháp Thoại ngoại tuyến và xuất tệp từ Studio"
            setShowBadge(false)
        }

        val reminderChannel = NotificationChannel(
            CHANNEL_REMINDERS,
            "Nhắc Lịch Âm & Niệm Kinh",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Nhắc ngày Mùng 1, Rằm, ngày Lễ Phật LPĐSHV và giờ niệm kinh hàng ngày"
            enableVibration(true)
            enableLights(true)
            setShowBadge(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        val updatesChannel = NotificationChannel(
            CHANNEL_UPDATES,
            "Bài Viết & Pháp Thoại Mới",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Thông báo nổi khi có bài Pháp Thoại hoặc bài Blog mới từ Vô Úy"
            enableVibration(true)
            enableLights(true)
            setShowBadge(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        nm.createNotificationChannels(
            listOf(mediaChannel, downloadChannel, reminderChannel, updatesChannel)
        )
    }

    companion object {
        const val CHANNEL_MEDIA = "vouy_media_channel"
        const val CHANNEL_DOWNLOADS = "vouy_downloads_channel"
        const val CHANNEL_REMINDERS = "vouy_reminders_channel_v2"
        const val CHANNEL_UPDATES = "vouy_updates_channel_v2"

        @Volatile
        lateinit var instance: VouyApplication
            private set
    }
}
