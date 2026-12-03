package vn.io.vouy.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import vn.io.vouy.app.data.OfflineSnapshotStore
import vn.io.vouy.app.data.VouyDatabaseHelper
import vn.io.vouy.app.download.DownloadRepository
import vn.io.vouy.app.notifications.LunarReminderScheduler

class VouyApplication : Application() {

    lateinit var database: VouyDatabaseHelper
        private set
    lateinit var downloadRepository: DownloadRepository
        private set
    lateinit var snapshotStore: OfflineSnapshotStore
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannels()
        database = VouyDatabaseHelper(this)
        downloadRepository = DownloadRepository(this, database)
        snapshotStore = OfflineSnapshotStore(this)
        LunarReminderScheduler.ensureScheduled(this)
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
        }

        val updatesChannel = NotificationChannel(
            CHANNEL_UPDATES,
            "Bài Viết & Pháp Thoại Mới",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Thông báo khi có bài Pháp Thoại hoặc bài Blog mới từ Vô Úy"
        }

        nm.createNotificationChannels(
            listOf(mediaChannel, downloadChannel, reminderChannel, updatesChannel)
        )
    }

    companion object {
        const val CHANNEL_MEDIA = "vouy_media_channel"
        const val CHANNEL_DOWNLOADS = "vouy_downloads_channel"
        const val CHANNEL_REMINDERS = "vouy_reminders_channel"
        const val CHANNEL_UPDATES = "vouy_updates_channel"

        @Volatile
        lateinit var instance: VouyApplication
            private set
    }
}
