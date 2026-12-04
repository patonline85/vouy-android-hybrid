package vn.io.vouy.app.notifications

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import vn.io.vouy.app.BuildConfig
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.security.VouySecurityPolicy
import vn.io.vouy.app.update.AppUpdateManager
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Tự động kiểm tra bài Pháp Thoại mới (cms.vouy.io.vn) & bài Blog mới (latest-posts)
 * mỗi 1 giờ khi có mạng -> tự động gửi thông báo nổi dù Admin chưa bấm gửi FCM thủ công.
 */
class ContentUpdateWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val prefs = applicationContext.getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)

        if (prefs.getBoolean("push_radio", true)) {
            checkNewRadio(prefs)
        }
        if (prefs.getBoolean("push_blog", true)) {
            checkNewBlog(prefs)
        }
        if (BuildConfig.ENABLE_SELF_UPDATE) {
            checkNewAppRelease()
        }

        Result.success()
    }

    private suspend fun checkNewAppRelease() {
        runCatching {
            val latest = AppUpdateManager.checkForUpdate(applicationContext, forceManual = false)
            if (latest != null) {
                AppUpdateManager.notifyUpdateAvailableIfNew(applicationContext, latest)
            }
        }
    }

    private fun checkNewRadio(prefs: android.content.SharedPreferences) {
        runCatching {
            val req = Request.Builder()
                .url("https://cms.vouy.io.vn/api/collections/playlist/records?perPage=1&sort=-created")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return
                val root = JSONObject(resp.body?.string().orEmpty())
                val items = root.optJSONArray("items") ?: return
                if (items.length() == 0) return
                val latest = items.getJSONObject(0)
                val latestId = latest.optString("id").trim()
                val title = latest.optString("title").trim()
                val cat = latest.optString("category").trim()
                if (latestId.isBlank() || title.isBlank()) return

                val lastSeen = prefs.getString("last_seen_radio_id", "").orEmpty()
                if (lastSeen.isBlank()) {
                    // Lần đầu: lưu mốc hiện tại để không báo bài cũ
                    prefs.edit().putString("last_seen_radio_id", latestId).apply()
                    return
                }
                if (lastSeen != latestId) {
                    prefs.edit().putString("last_seen_radio_id", latestId).apply()
                    val url = if (cat.isNotBlank()) {
                        "https://radio.vouy.io.vn/?category=${URLEncoder.encode(cat, "UTF-8")}&track=${URLEncoder.encode(latestId, "UTF-8")}"
                    } else {
                        "https://radio.vouy.io.vn/"
                    }
                    LunarReminderScheduler.showHighPriorityNotification(
                        context = applicationContext,
                        channelId = VouyApplication.CHANNEL_UPDATES,
                        notifId = 9101,
                        title = "Pháp Thoại Mới — Radio Vô Úy",
                        body = title,
                        url = url
                    )
                }
            }
        }
    }

    private fun checkNewBlog(prefs: android.content.SharedPreferences) {
        runCatching {
            val req = Request.Builder()
                .url("https://vouy.io.vn/.netlify/functions/latest-posts")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return
                val raw = resp.body?.string().orEmpty().trim()
                val postsArr: JSONArray = if (raw.startsWith("[")) {
                    JSONArray(raw)
                } else {
                    val obj = JSONObject(raw)
                    obj.optJSONArray("posts") ?: obj.optJSONArray("items") ?: return
                }
                if (postsArr.length() == 0) return
                val latest = postsArr.getJSONObject(0)
                val rawPostUrl = latest.optString("url").ifBlank { latest.optString("link") }.trim()
                val title = latest.optString("title").trim()
                if (rawPostUrl.isBlank() || title.isBlank()) return
                val safePostUrl = rawPostUrl.takeIf { VouySecurityPolicy.isTrustedVouyHttpsUrl(it) }
                    ?: "https://blog.vouy.io.vn/"

                val lastSeen = prefs.getString("last_seen_blog_url", "").orEmpty()
                if (lastSeen.isBlank()) {
                    prefs.edit().putString("last_seen_blog_url", rawPostUrl).apply()
                    return
                }
                if (lastSeen != rawPostUrl) {
                    prefs.edit().putString("last_seen_blog_url", rawPostUrl).apply()
                    LunarReminderScheduler.showHighPriorityNotification(
                        context = applicationContext,
                        channelId = VouyApplication.CHANNEL_UPDATES,
                        notifId = 9102,
                        title = "Bài Viết Mới — Vô Úy Blog",
                        body = title,
                        url = safePostUrl
                    )
                }
            }
        }
    }

    companion object {
        private const val WORK_NAME = "vouy_content_update_hourly"

        fun ensureScheduled(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val work = PeriodicWorkRequestBuilder<ContentUpdateWorker>(1, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                work
            )
        }
    }
}
