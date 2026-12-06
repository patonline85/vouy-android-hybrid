package vn.io.vouy.app.update

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import vn.io.vouy.app.BuildConfig
import vn.io.vouy.app.R
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.security.VouySecurityPolicy
import vn.io.vouy.app.ui.MainActivity
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class AppUpdateInfo(
    val versionName: String,
    val downloadUrl: String,
    val fileName: String,
    val sizeLabel: String = "",
    val changelog: String = "",
    val sha256: String = "",
    val isStaging: Boolean = false
)

data class AdminReleaseChannelStatus(
    val publicLatest: AppUpdateInfo?,
    val stagingLatest: AppUpdateInfo?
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
    const val ADMIN_STAGING_LATEST_URL = "https://dl.vouy.io.vn/admin/staging/latest.json"
    const val ADMIN_STAGING_PROMOTE_URL = "https://dl.vouy.io.vn/admin/staging/promote"
    const val ADMIN_STAGING_DISCARD_URL = "https://dl.vouy.io.vn/admin/staging/discard"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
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
            if (!VouySecurityPolicy.isTrustedUpdateApkUrl(fullUrl)) return@forEach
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
            parseReleaseJsonObject(JSONObject(rawJson), baseUrl, forceStaging = null)
        }.getOrNull()
    }

    private fun parseReleaseJsonObject(
        obj: JSONObject?,
        baseUrl: String = UPDATE_BASE_URL,
        forceStaging: Boolean? = null
    ): AppUpdateInfo? {
        if (obj == null) return null
        val ver = normalizeVersionString(obj.optString("version").ifBlank { obj.optString("versionName") })
        val rawUrl = obj.optString("apkUrl").ifBlank { obj.optString("url") }.trim()
        if (ver.isBlank() || rawUrl.isBlank()) return null
        val cleanBase = baseUrl.trimEnd('/')
        val fullUrl = when {
            rawUrl.startsWith("http://", ignoreCase = true) || rawUrl.startsWith("https://", ignoreCase = true) -> rawUrl
            rawUrl.startsWith("/") -> "$cleanBase$rawUrl"
            else -> "$cleanBase/$rawUrl"
        }
        if (!VouySecurityPolicy.isTrustedUpdateApkUrl(fullUrl)) return null
        val fileName = obj.optString("fileName").trim()
            .ifBlank { fullUrl.substringBefore('?').substringAfterLast('/') }
            .ifBlank { "VoUy-Android-v$ver.apk" }
        val rawSha256 = obj.optString("sha256").trim().uppercase()
            .takeIf { it.matches(Regex("^[0-9A-F]{64}$")) }
            .orEmpty()
        val isStagingFlag = forceStaging ?: obj.optBoolean("isStaging", false)
        return AppUpdateInfo(
            versionName = ver,
            downloadUrl = fullUrl,
            fileName = fileName,
            sizeLabel = obj.optString("size").trim(),
            changelog = obj.optString("changelog").ifBlank { obj.optString("notes") }.trim(),
            sha256 = rawSha256,
            isStaging = isStagingFlag
        )
    }

    fun parseAdminStagingStatusJson(rawJson: String, baseUrl: String = UPDATE_BASE_URL): AdminReleaseChannelStatus? {
        return runCatching {
            val root = JSONObject(rawJson)
            if (!root.optBoolean("success", false)) return null
            val publicLatest = parseReleaseJsonObject(root.optJSONObject("publicLatest"), baseUrl, forceStaging = false)
            val stagingLatest = parseReleaseJsonObject(root.optJSONObject("stagingLatest"), baseUrl, forceStaging = true)
            AdminReleaseChannelStatus(publicLatest = publicLatest, stagingLatest = stagingLatest)
        }.getOrNull()
    }

    private fun isDlVouyHttpsUrl(rawUrl: String): Boolean {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return false
        return parsed.isHttps && parsed.host.equals("dl.vouy.io.vn", ignoreCase = true)
    }

    suspend fun fetchAdminStagingStatus(adminToken: String): Result<AdminReleaseChannelStatus> = withContext(Dispatchers.IO) {
        runCatching {
            val token = adminToken.trim()
            if (token.isBlank()) throw SecurityException("Chưa có phiên Super Admin hợp lệ")
            val noCache = CacheControl.Builder().noCache().noStore().build()
            val req = Request.Builder()
                .url(ADMIN_STAGING_LATEST_URL)
                .cacheControl(noCache)
                .header("Authorization", "Bearer $token")
                .header("User-Agent", "VouyAndroidApp/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val serverErr = runCatching { JSONObject(rawBody).optString("error") }.getOrNull().orEmpty()
                    throw IllegalStateException(serverErr.ifBlank { "Lỗi kiểm tra kênh thử nghiệm (HTTP ${resp.code})" })
                }
                parseAdminStagingStatusJson(rawBody, UPDATE_BASE_URL)
                    ?: throw IllegalStateException("Phản hồi kênh thử nghiệm không hợp lệ")
            }
        }
    }

    suspend fun promoteStagingRelease(adminToken: String, fileName: String): Result<AppUpdateInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val token = adminToken.trim()
            if (token.isBlank()) throw SecurityException("Chưa có phiên Super Admin hợp lệ")
            val payload = JSONObject().apply { put("fileName", fileName.trim()) }.toString()
            val req = Request.Builder()
                .url(ADMIN_STAGING_PROMOTE_URL)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .header("Authorization", "Bearer $token")
                .header("User-Agent", "VouyAndroidApp/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                val obj = runCatching { JSONObject(rawBody) }.getOrNull()
                if (!resp.isSuccessful || obj == null || !obj.optBoolean("success", false)) {
                    val errMsg = obj?.optString("error").orEmpty()
                    throw IllegalStateException(errMsg.ifBlank { "Không thể công khai phiên bản (HTTP ${resp.code})" })
                }
                parseReleaseJsonObject(obj, UPDATE_BASE_URL, forceStaging = false)
                    ?: throw IllegalStateException("Công khai thành công nhưng thiếu thông tin tệp")
            }
        }
    }

    suspend fun discardStagingRelease(adminToken: String, fileName: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val token = adminToken.trim()
            if (token.isBlank()) throw SecurityException("Chưa có phiên Super Admin hợp lệ")
            val payload = JSONObject().apply { put("fileName", fileName.trim()) }.toString()
            val req = Request.Builder()
                .url(ADMIN_STAGING_DISCARD_URL)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .header("Authorization", "Bearer $token")
                .header("User-Agent", "VouyAndroidApp/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                val obj = runCatching { JSONObject(rawBody) }.getOrNull()
                if (!resp.isSuccessful || obj == null || !obj.optBoolean("success", false)) {
                    val errMsg = obj?.optString("error").orEmpty()
                    throw IllegalStateException(errMsg.ifBlank { "Không thể xóa bản thử nghiệm (HTTP ${resp.code})" })
                }
                obj.optString("deleted").ifBlank { fileName }
            }
        }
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
                sizeLabel = fromHtml.sizeLabel.ifBlank { fromJson.sizeLabel },
                sha256 = fromJson.sha256.ifBlank { fromHtml.sha256 }
            )
            else -> fromHtml
        }
    }

    suspend fun checkForUpdate(
        context: Context,
        forceManual: Boolean,
        ignoreThrottle: Boolean = false
    ): AppUpdateInfo? {
        val prefs = context.getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!forceManual && !ignoreThrottle) {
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
        authToken: String = "",
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            if (!VouySecurityPolicy.isTrustedUpdateApkUrl(info.downloadUrl)) {
                throw SecurityException("Nguồn tải bản cập nhật không hợp lệ")
            }

            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val safeName = info.fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .trimStart('.')
                .ifBlank { "VoUy-Android-update.apk" }
                .let { if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk" }

            // Dọn bản APK cũ trong cache
            updatesDir.listFiles()?.forEach { f ->
                if (f.isFile && f.name != safeName) runCatching { f.delete() }
            }

            val tmpFile = File(updatesDir, "$safeName.tmp")
            val finalFile = File(updatesDir, safeName)
            if (!VouySecurityPolicy.isChildInsideDirectory(updatesDir, tmpFile) ||
                !VouySecurityPolicy.isChildInsideDirectory(updatesDir, finalFile)
            ) {
                throw SecurityException("Tên tệp cập nhật không hợp lệ")
            }
            if (tmpFile.exists()) tmpFile.delete()

            val reqBuilder = Request.Builder()
                .url(info.downloadUrl)
                .header("User-Agent", "VouyAndroidApp/${BuildConfig.VERSION_NAME}")
            // Chỉ gắn Bearer JWT cho kênh thử nghiệm Admin trên đúng tên miền HTTPS dl.vouy.io.vn
            val cleanAuth = authToken.trim()
            if (info.isStaging && cleanAuth.isNotBlank() && isDlVouyHttpsUrl(info.downloadUrl)) {
                reqBuilder.header("Authorization", "Bearer $cleanAuth")
            }
            val req = reqBuilder.build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Máy chủ trả mã lỗi HTTP ${resp.code}")
                }
                val finalUrl = resp.request.url.toString()
                if (!VouySecurityPolicy.isTrustedUpdateApkUrl(finalUrl)) {
                    throw SecurityException("Liên kết chuyển hướng cập nhật không thuộc máy chủ tin cậy")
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

            // Xác thực tệp APK hợp lệ (magic header ZIP: PK\x03\x04, kích thước > 1MB, SHA-256 tùy chọn & chữ ký ký số chính chủ)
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

            try {
                if (info.sha256.isNotBlank()) {
                    val actualSha256 = computeFileSha256Hex(tmpFile)
                    if (!actualSha256.equals(info.sha256, ignoreCase = true)) {
                        throw SecurityException("Mã kiểm tra SHA-256 của tệp APK không khớp")
                    }
                }
                verifyDownloadedApkSignatureAndPackage(context, tmpFile)
            } catch (secErr: Throwable) {
                runCatching { tmpFile.delete() }
                throw secErr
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

    private fun computeFileSha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        file.inputStream().use { inp ->
            while (true) {
                val read = inp.read(buf)
                if (read == -1) break
                md.update(buf, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02X".format(it) }
    }

    private fun verifyDownloadedApkSignatureAndPackage(context: Context, apkFile: File) {
        val pm = context.packageManager
        val archiveInfo = getPackageArchiveInfoCompat(pm, apkFile.absolutePath)
            ?: throw SecurityException("Không thể đọc chữ ký số của tệp APK tải về")

        if (archiveInfo.packageName != context.packageName) {
            throw SecurityException("Tệp APK không đúng mã ứng dụng Vô Úy")
        }

        val installedInfo = getInstalledPackageInfoCompat(pm, context.packageName)
            ?: throw SecurityException("Không thể xác minh chữ ký ứng dụng hiện tại")

        val installedVersionCode = PackageInfoCompat.getLongVersionCode(installedInfo)
        val archiveVersionCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
        if (archiveVersionCode < installedVersionCode) {
            throw SecurityException("Tệp APK tải về có phiên bản cũ hơn phiên bản đang cài đặt")
        }

        val installedDigests = extractSignerSha256Digests(installedInfo)
        val archiveDigests = extractSignerSha256Digests(archiveInfo)
        if (installedDigests.isEmpty() || archiveDigests.isEmpty() || archiveDigests.none { it in installedDigests }) {
            throw SecurityException("Chữ ký số của tệp APK không khớp với ứng dụng Vô Úy chính thức")
        }
    }

    @Suppress("DEPRECATION")
    private fun getPackageArchiveInfoCompat(pm: PackageManager, apkPath: String): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                apkPath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )?.takeIf { it.signingInfo != null }
                ?: pm.getPackageArchiveInfo(
                    apkPath,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNATURES.toLong())
                )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
                ?.takeIf { it.signingInfo != null }
                ?: pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
        } else {
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
        }
    }

    @Suppress("DEPRECATION")
    private fun getInstalledPackageInfoCompat(pm: PackageManager, pkgName: String): PackageInfo? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    pkgName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                ).takeIf { it.signingInfo != null }
                    ?: pm.getPackageInfo(
                        pkgName,
                        PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNATURES.toLong())
                    )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(pkgName, PackageManager.GET_SIGNING_CERTIFICATES)
                    .takeIf { it.signingInfo != null }
                    ?: pm.getPackageInfo(pkgName, PackageManager.GET_SIGNATURES)
            } else {
                pm.getPackageInfo(pkgName, PackageManager.GET_SIGNATURES)
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun extractSignerSha256Digests(info: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            if (signingInfo != null) {
                if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners
                else signingInfo.signingCertificateHistory
            } else {
                info.signatures
            }
        } else {
            info.signatures
        }
        if (sigs.isNullOrEmpty()) return emptySet()
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.map { sig ->
            md.digest(sig.toByteArray()).joinToString("") { "%02X".format(it) }
        }.toSet()
    }
}
