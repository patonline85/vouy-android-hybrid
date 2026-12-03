package vn.io.vouy.app.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Lưu trữ bản snapshot mới nhất của giao diện Trang Chủ (index.html, CSS, JS, Lịch Âm LPĐSHV)
 * để khi người dùng mở App không có mạng, giao diện index.html vẫn hiển thị đầy đủ, sắc nét.
 */
class OfflineSnapshotStore(private val context: Context) {

    private val snapshotDir = File(context.filesDir, "offline_snapshots").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var lastRefreshMs = 0L

    fun openSnapshotOrAsset(fileName: String): InputStream? {
        val cached = File(snapshotDir, fileName)
        if (cached.exists() && cached.length() > 64) {
            return runCatching { cached.inputStream() }.getOrNull()
        }
        return runCatching { context.assets.open("offline_bundle/$fileName") }.getOrNull()
    }

    fun openAsset(assetRelativePath: String): InputStream? {
        return runCatching { context.assets.open("offline_bundle/$assetRelativePath") }.getOrNull()
    }

    fun saveLunarCalendarRaw(rawMarkdown: String) {
        if (rawMarkdown.length < 30) return
        runCatching {
            File(snapshotDir, "lpdshv_calendar.txt").writeText(rawMarkdown, Charsets.UTF_8)
        }
    }

    fun readLunarCalendarRaw(): String {
        val file = File(snapshotDir, "lpdshv_calendar.txt")
        if (file.exists()) {
            return runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
        }
        return ""
    }

    /**
     * Âm thầm cập nhật bản snapshot mới nhất của trang chủ khi có mạng (tối đa 1 lần / 15 phút).
     */
    fun refreshHomeSnapshotsInBackground() {
        val now = System.currentTimeMillis()
        if (now - lastRefreshMs < 15 * 60 * 1000L) return
        lastRefreshMs = now

        val targets = mapOf(
            "index.html" to "https://vouy.io.vn/index.html",
            "vouy-theme.css" to "https://vouy.io.vn/vouy-theme.css",
            "vouy-theme.js" to "https://vouy.io.vn/vouy-theme.js",
            "android-bridge.js" to "https://vouy.io.vn/android-bridge.js"
        )

        scope.launch {
            targets.forEach { (name, url) ->
                runCatching {
                    val req = Request.Builder().url(url).build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val bytes = resp.body?.bytes()
                            if (bytes != null && bytes.size > 100) {
                                val tmp = File(snapshotDir, "$name.tmp")
                                tmp.writeBytes(bytes)
                                tmp.renameTo(File(snapshotDir, name))
                            }
                        }
                    }
                }
            }
        }
    }
}
