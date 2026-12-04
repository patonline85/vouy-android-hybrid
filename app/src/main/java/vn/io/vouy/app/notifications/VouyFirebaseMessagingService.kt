package vn.io.vouy.app.notifications

import android.content.Context
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.security.VouySecurityPolicy

class VouyFirebaseMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        syncTopicSubscriptions(applicationContext)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val title = message.notification?.title ?: message.data["title"] ?: "Vô Úy Blog"
        val body = message.notification?.body ?: message.data["body"] ?: "Có nội dung mới từ Vô Úy"
        val targetUrl = message.data["url"]
            ?.takeIf { VouySecurityPolicy.isTrustedVouyHttpsUrl(it) }
            ?: "https://vouy.io.vn/"

        LunarReminderScheduler.showHighPriorityNotification(
            context = this,
            channelId = VouyApplication.CHANNEL_UPDATES,
            notifId = (System.currentTimeMillis() % 100_000).toInt(),
            title = title,
            body = body,
            url = targetUrl
        )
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
