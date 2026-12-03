package vn.io.vouy.app.update

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import vn.io.vouy.app.BuildConfig
import vn.io.vouy.app.R
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.ui.MainActivity
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class AppUpdateInfo(
    val versionName: String,
    val downloadUrl: String,
    val fileName: String,
    val sizeLabel: String = "",
    val changelog: String = ""
)

/**
 * Hệ thống tự động quét & cập nhật APK từ kênh lưu trữ Cloudflare `https://dl.vouy.io.vn/`:
 *  - Hỗ trợ quét trực tiếp danh sách file HTML trên https://dl.vouy.io.vn/ (chỉ cần upload file `VoUy-Android-vX.Y.Z.apk` lên là tự nhận).
 *  - Hỗ trợ thêm tùy chọn https://dl.vouy.io.vn/latest.json (nếu muốn kèm ghi chú changelog).
 *  - So sánh phiên bản SemVer chuẩn số học (2.10.0 > 2.9.9), tải trực tiếp có tiến trình % và xác thực header APK hợp lệ.
 */
object AppUpdateManager {

    const val UPDATE_BASE_URL = "https://dl.vouy.io.vn/"
    const val UPDATE_JSON_URL = "https://dl.vouy.io.vn/latest.json"
    private const val PREF_LAST_AUTO_CHECK_MS = "update_last_auto_check_ms"
    private const val PREF_SKIPPED_VERSION = "update_skipped_version"
    private const val PREF_LAST_NOTIFIED_VERSION = "update_last_notified_version"
    private const val AUTO_CHECK_INTERVAL_MS = 4L * 60L * 60L * 1000L

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun currentVersionName(): String = normalizeVersionString(BuildConfig.VERSION_NAME)

    fun normalizeVersionString(raw: String): String {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        return cleaned.substringBefore('-').substringBefore('+').trim()
    }

    fun parseVersionParts(version: String): List<Int> {
        val clean = normalizeVersionString(version)
        if (clean.isBlank()) return emptyList()
        return clean.split('.').mapNotNull { it.toIntOrNull() }
    }

    /**
     * Trả về > 0 nếu `remote` mới hơn `current`, 0 nếu bằng nhau, < 0 nếu cũ hơn.
     */
    fun compareVersions(remote: String, current: String): Int {
        val a = parseVersionParts(remote)
        val b = parseVersionParts(current)
        if (a.isEmpty() || b.isEmpty()) return 0
        val maxLen = maxOf(a.size, b.size)
        for (i in 0 until maxLen) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av.compareTo(bv)
        }
        return 0
    }

    fun extractVersionFromFileName(fileName: String): String? {
        val match = Regex("(?:^|[^0-9])v?(\\d+\\.\\d+(?:\\.\\d+){0,2})(?:[^0-9]|$)", RegexOption.IGNORE_CASE)
            .find(fileName)
        return match?.groupValues?.getOrNull(1)
    }

    /**
     * Quét HTML danh sách file trên https://dl.vouy.io.vn/ và chọn ra bản APK có số phiên bản cao nhất.
     */
    fun parseLatestApkFromHtml(html: String, baseUrl: String = UPDATE_BASE_URL): AppUpdateInfo? {
        if (html.isBlank()) return null
        val anchorRegex = Regex(
            "<a\\b[^>]*href\\s*=\\s*[\"']([^\"']+\\.apk(?:\\?[^\"']*)?)[\"'][^>]*>([\\s\\S]*?)</a>",
            RegexOption.IGNORE_CASE
        )
        val sizeRegex = Regex(
            "<span[^>]*class\\s*=\\s*[\"'][^\"']*size[^\"']*[\"'][^>]*>([^<]+)</span>",
            RegexOption.IGNORE_CASE
        )

        val candidates = mutableListOf<AppUpdateInfo>()
        val cleanBase = baseUrl.trimEnd('/')

        anchorRegex.findAll(html).forEach { m ->
            val rawHref = m.groupValues[1].trim()
            val innerHtml = m.groupValues[2]
            val fullUrl = when {
                rawHref.startsWith("http://", ignoreCase = true) || rawHref.startsWith("https://", ignoreCase = true) -> rawHref
                rawHref.startsWith("/") -> "$cleanBase$rawHref"
                else -> "$cleanBase/$rawHref"
            }
            val fileName = rawHref.substringBefore('?').substringAfterLast('/').trim()
            val version = extractVersionFromFileName(fileName) ?: return@forEach
            val sizeText = sizeRegex.find(innerHtml)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            candidates.add(
                AppUpdateInfo(
                    versionName = version,
                    downloadUrl = fullUrl,
                    fileName = fileName,
                    sizeLabel = sizeText
                )
            )
        }

        return candidates.maxWithOrNull { x, y -> compareVersions(x.versionName, y.versionName) }
    }

    fun parseOptionalLatestJson(rawJson: String, baseUrl: String = UPDATE_BASE_URL): AppUpdateInfo? {
        return runCatching {
            val obj = JSONObject(rawJson)
            val ver = normalizeVersionString(obj.optString("version").ifBlank { obj.optString("versionName") })
            val rawUrl = obj.optString("apkUrl").ifBlank { obj.optString("url") }.trim()
            if (ver.isBlank() || rawUrl.isBlank()) return null
            val cleanBase = baseUrl.trimEnd('/')
            val fullUrl = when {
                rawUrl.startsWith("http://", ignoreCase = true) || rawUrl.startsWith("https://", ignoreCase = true) -> rawUrl
                rawUrl.startsWith("/") -> "$cleanBase$rawUrl"
                else -> "$cleanBase/$rawUrl"
            }
            val fileName = fullUrl.substringBefore('?').substringAfterLast('/').ifBlank { "VoUy-Android-v$ver.apk" }
            AppUpdateInfo(
                versionName = ver,
                downloadUrl = fullUrl,
                fileName = fileName,
                sizeLabel = obj.optString("size").trim(),
                changelog = obj.optString("changelog").ifBlank { obj.optString("notes") }.trim()
            )
        }.getOrNull()
    }

    suspend fun fetchLatestRelease(): AppUpdateInfo? = withContext(Dispatchers.IO) {
        val noCache = CacheControl.Builder().noCache().noStore().build()

        // 1. Quét danh sách file trực tiếp trên https://dl.vouy.io.vn/
        val fromHtml = runCatching {
            val req = Request.Builder()
                .url(UPDATE_BASE_URL)
                .cacheControl(noCache)
                .header("User-Agent", "VouyAndroidApp/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    parseLatestApkFromHtml(resp.body?.string().orEmpty(), UPDATE_BASE_URL)
                } else null
            }
        }.getOrNull()

        // 2. Nếu có thêm latest.json tùy chọn (để gắn changelog), ưu tiên ghép thông tin
        val fromJson = runCatching {
            val req = Request.Builder()
                .url(UPDATE_JSON_URL)
                .cacheControl(noCache)
                .header("User-Agent", "VouyAndroidApp/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    parseOptionalLatestJson(resp.body?.string().orEmpty(), UPDATE_BASE_URL)
                } else null
            }
        }.getOrNull()

        when {
            fromHtml == null -> fromJson
            fromJson == null -> fromHtml
            compareVersions(fromJson.versionName, fromHtml.versionName) > 0 -> fromJson
            compareVersions(fromJson.versionName, fromHtml.versionName) == 0 -> fromHtml.copy(
                changelog = fromJson.changelog.ifBlank { fromHtml.changelog },
                sizeLabel = fromHtml.sizeLabel.ifBlank { fromJson.sizeLabel }
            )
            else -> fromHtml
        }
    }

    suspend fun checkForUpdate(
        context: Context,
        forceManual: Boolean
    ): AppUpdateInfo? {
        val prefs = context.getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!forceManual) {
            val lastCheck = prefs.getLong(PREF_LAST_AUTO_CHECK_MS, 0L)
            if (now - lastCheck < AUTO_CHECK_INTERVAL_MS) return null
        }

        val latest = fetchLatestRelease() ?: return null
        prefs.edit().putLong(PREF_LAST_AUTO_CHECK_MS, now).apply()

        val current = currentVersionName()
        if (compareVersions(latest.versionName, current) <= 0) return null

        if (!forceManual) {
            val skipped = prefs.getString(PREF_SKIPPED_VERSION, "").orEmpty()
            if (skipped == latest.versionName) return null
        }
        return latest
    }

    fun markVersionSkipped(context: Context, versionName: String) {
        context.getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
            .edit()
            .putString(PREF_SKIPPED_VERSION, versionName)
            .apply()
    }

    fun clearSkippedVersion(context: Context) {
        context.getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
            .edit()
            .remove(PREF_SKIPPED_VERSION)
            .apply()
    }

    fun notifyUpdateAvailableIfNew(context: Context, info: AppUpdateInfo) {
        val prefs = context.getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
        if (prefs.getString(PREF_LAST_NOTIFIED_VERSION, "") == info.versionName) return
        prefs.edit().putString(PREF_LAST_NOTIFIED_VERSION, info.versionName).apply()

        val intent = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_CHECK_UPDATE
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            9205,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val sizePart = if (info.sizeLabel.isNotBlank()) " (${info.sizeLabel})" else ""
        val body = if (info.changelog.isNotBlank()) {
            info.changelog
        } else {
            "Phiên bản v${info.versionName}$sizePart đã sẵn sàng trên dl.vouy.io.vn. Chạm để tải và cập nhật ngay."
        }

        val notif = NotificationCompat.Builder(context, VouyApplication.CHANNEL_UPDATES)
            .setSmallIcon(R.drawable.ic_lotus_notif)
            .setContentTitle("Có bản cập nhật mới — Vô Úy v${info.versionName}")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(9205, notif) }
    }

    suspend fun downloadApk(
        context: Context,
        info: AppUpdateInfo,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            // Dọn bản APK cũ trong cache
            updatesDir.listFiles()?.forEach { f ->
                if (f.isFile && f.name != info.fileName) runCatching { f.delete() }
            }

            val safeName = info.fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .let { if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk" }
            val tmpFile = File(updatesDir, "$safeName.tmp")
            val finalFile = File(updatesDir, safeName)
            if (tmpFile.exists()) tmpFile.delete()

            val req = Request.Builder()
                .url(info.downloadUrl)
                .header("User-Agent", "VouyAndroidApp/${BuildConfig.VERSION_NAME}")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Máy chủ trả mã lỗi HTTP ${resp.code}")
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (contentType.startsWith("text/html")) {
                    throw IllegalStateException("Đường dẫn cập nhật không trả về tệp APK hợp lệ")
                }
                val body = resp.body ?: throw IllegalStateException("Không nhận được dữ liệu tệp APK")
                val totalBytes = body.contentLength()
                var downloaded = 0L
                var lastEmitTime = 0L

                FileOutputStream(tmpFile).use { out ->
                    body.byteStream().use { inp ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            if (!isActive) {
                                tmpFile.delete()
                                throw java.util.concurrent.CancellationException("Đã hủy tải bản cập nhật")
                            }
                            val read = inp.read(buf)
                            if (read == -1) break
                            out.write(buf, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastEmitTime >= 120L || (totalBytes > 0L && downloaded >= totalBytes)) {
                                lastEmitTime = now
                                val pct = if (totalBytes > 0L) ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100) else -1
                                onProgress(pct, downloaded, totalBytes)
                            }
                        }
                    }
                }
            }

            // Xác thực tệp APK hợp lệ (magic header ZIP: PK\x03\x04 và kích thước > 1MB)
            if (!tmpFile.exists() || tmpFile.length() < 1_000_000L) {
                tmpFile.delete()
                throw IllegalStateException("Tệp APK tải về bị thiếu dung lượng, vui lòng thử lại")
            }
            val header = ByteArray(4)
            tmpFile.inputStream().use { it.read(header) }
            if (header[0] != 0x50.toByte() || header[1] != 0x4B.toByte() || header[2] != 0x03.toByte() || header[3] != 0x04.toByte()) {
                tmpFile.delete()
                throw IllegalStateException("Tệp tải về không đúng định dạng gói cài đặt APK")
            }

            if (finalFile.exists()) finalFile.delete()
            if (!tmpFile.renameTo(finalFile)) {
                tmpFile.copyTo(finalFile, overwrite = true)
                tmpFile.delete()
            }
            onProgress(100, finalFile.length(), finalFile.length())
            finalFile
        }
    }
}
