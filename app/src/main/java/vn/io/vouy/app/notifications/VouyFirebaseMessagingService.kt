package vn.io.vouy.app.notifications

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import vn.io.vouy.app.R
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.ui.MainActivity

/**
 * Dịch vụ nhận Thông báo Đẩy Firebase Cloud Messaging (dùng chung dự án gemini-key-manager).
 * Hỗ trợ Deep Link mở thẳng bài Pháp Thoại hoặc bài Blog mới khi người dùng chạm vào thông báo.
 */
class VouyFirebaseMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        syncTopicSubscriptions(applicationContext)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val title = message.notification?.title ?: message.data["title"] ?: "Vô Úy Blog"
        val body = message.notification?.body ?: message.data["body"] ?: "Có nội dung mới từ Vô Úy"
        val targetUrl = message.data["url"]?.takeIf { it.startsWith("https://") } ?: "https://vouy.io.vn/"

        val intent = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(targetUrl)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        val pi = PendingIntent.getActivity(
            this,
            targetUrl.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(this, VouyApplication.CHANNEL_UPDATES)
            .setSmallIcon(R.drawable.ic_lotus_notif)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify((System.currentTimeMillis() % 100_000).toInt(), notif) }
    }

    companion object {
        const val TOPIC_RADIO = "new_radio"
        const val TOPIC_BLOG = "new_blog"
        const val TOPIC_ANNOUNCEMENTS = "announcements"

        fun syncTopicSubscriptions(context: Context) {
            val prefs = context.getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
            val enableRadio = prefs.getBoolean("push_radio", true)
            val enableBlog = prefs.getBoolean("push_blog", true)

            runCatching {
                val fm = FirebaseMessaging.getInstance()
                if (enableRadio) fm.subscribeToTopic(TOPIC_RADIO) else fm.unsubscribeFromTopic(TOPIC_RADIO)
                if (enableBlog) fm.subscribeToTopic(TOPIC_BLOG) else fm.unsubscribeFromTopic(TOPIC_BLOG)
                fm.subscribeToTopic(TOPIC_ANNOUNCEMENTS)
            }
        }
    }
}
