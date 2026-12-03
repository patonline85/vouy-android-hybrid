package vn.io.vouy.app.download

import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import vn.io.vouy.app.R
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.data.DownloadStatus
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Worker tải Pháp Thoại nền (v2.1):
 *  - Tải vào staging với Resume Range + If-Range ETag chống ghép nhầm file hỏng (Bug 7).
 *  - Xác thực Content-Type âm thanh thật & kích thước > 8KB chống lưu nhầm trang HTML lỗi (Bug 2).
 *  - Ghi kết quả vào đúng nơi người dùng đã chọn (Music/VoUy, Bộ nhớ riêng, hoặc Thư mục SAF/Thẻ SD).
 */
class AudioDownloadWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val trackId = inputData.getString(KEY_TRACK_ID) ?: "dl"
        val title = inputData.getString(KEY_TITLE) ?: "Pháp Thoại"
        return createForegroundInfo(trackId.hashCode() and 0x7FFFFFFF, title, 0)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val trackId = inputData.getString(KEY_TRACK_ID) ?: return@withContext Result.failure()
        val title = inputData.getString(KEY_TITLE) ?: "Pháp Thoại"
        val remoteUrl = inputData.getString(KEY_REMOTE_URL) ?: return@withContext Result.failure()

        val repo = VouyApplication.instance.downloadRepository
        val notifId = trackId.hashCode() and 0x7FFFFFFF
        val safeId = trackId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val partFile = File(repo.stagingDir, "$safeId.part")
        val etagFile = File(repo.stagingDir, "$safeId.etag")

        runCatching { setForeground(createForegroundInfo(notifId, title, 0)) }
        repo.updateDownloadProgress(trackId, DownloadStatus.DOWNLOADING, 0)

        try {
            val existingBytes = if (partFile.exists()) partFile.length() else 0L
            val savedEtag = if (etagFile.exists()) runCatching { etagFile.readText().trim() }.getOrDefault("") else ""

            val reqBuilder = Request.Builder().url(remoteUrl)
            if (existingBytes > 0L) {
                reqBuilder.addHeader("Range", "bytes=$existingBytes-")
                if (savedEtag.isNotBlank()) {
                    reqBuilder.addHeader("If-Range", savedEtag)
                }
            }

            client.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful && response.code != 206) {
                    if (response.code == 416 && partFile.exists()) {
                        partFile.delete()
                        etagFile.delete()
                        return@withContext Result.retry()
                    }
                    repo.updateDownloadProgress(trackId, DownloadStatus.FAILED, 0)
                    notifyFailed(notifId + 2, title, "Máy chủ trả mã lỗi HTTP ${response.code}")
                    return@withContext Result.failure()
                }

                // Xác thực Content-Type không phải trang HTML/JSON lỗi
                val contentType = response.header("Content-Type").orEmpty().lowercase()
                if (contentType.startsWith("text/html") || contentType.startsWith("text/plain") || contentType.startsWith("application/json")) {
                    partFile.delete()
                    etagFile.delete()
                    repo.updateDownloadProgress(trackId, DownloadStatus.FAILED, 0)
                    notifyFailed(notifId + 2, title, "Tệp máy chủ không phải định dạng âm thanh hợp lệ")
                    return@withContext Result.failure()
                }

                response.header("ETag")?.trim()?.takeIf { it.isNotBlank() }?.let { etag ->
                    runCatching { etagFile.writeText(etag) }
                }

                val isResume = response.code == 206 && existingBytes > 0L
                val body = response.body ?: run {
                    repo.updateDownloadProgress(trackId, DownloadStatus.FAILED, 0)
                    notifyFailed(notifId + 2, title, "Không nhận được dữ liệu âm thanh")
                    return@withContext Result.failure()
                }

                val contentLength = body.contentLength()
                val totalBytes = if (contentLength > 0L) {
                    if (isResume) existingBytes + contentLength else contentLength
                } else -1L

                var downloaded = if (isResume) existingBytes else 0L
                var lastReportedPercent = -1
                var lastNotifTime = 0L

                FileOutputStream(partFile, isResume).use { output ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            if (isStopped) return@withContext Result.retry()
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read

                            val percent = if (totalBytes > 0L) {
                                ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99)
                            } else 50

                            val now = System.currentTimeMillis()
                            if (percent != lastReportedPercent && (now - lastNotifTime > 450L || percent - lastReportedPercent >= 5)) {
                                lastReportedPercent = percent
                                lastNotifTime = now
                                repo.updateDownloadProgress(trackId, DownloadStatus.DOWNLOADING, percent, downloaded)
                                runCatching { setForeground(createForegroundInfo(notifId, title, percent)) }
                            }
                        }
                    }
                }

                // Xác thực dung lượng tệp hợp lệ (> 8 KB) trước khi xác nhận hoàn tất
                if (!partFile.exists() || partFile.length() < 8192L) {
                    partFile.delete()
                    etagFile.delete()
                    repo.updateDownloadProgress(trackId, DownloadStatus.FAILED, 0)
                    notifyFailed(notifId + 2, title, "Tệp tải về bị thiếu dữ liệu, vui lòng thử lại")
                    return@withContext Result.failure()
                }

                runCatching { etagFile.delete() }
                val (finalLocation, finalSize) = repo.persistCompletedFileToConfiguredStorage(
                    stagedFile = partFile,
                    trackId = trackId,
                    title = title,
                    remoteUrl = remoteUrl
                )

                repo.updateDownloadProgress(
                    trackId = trackId,
                    status = DownloadStatus.COMPLETED,
                    progress = 100,
                    sizeBytes = finalSize,
                    localPath = finalLocation
                )
                notifyCompleted(notifId + 1, title, repo.getStorageDisplayLabel())
                Result.success()
            }
        } catch (e: Exception) {
            if (runAttemptCount < 2) {
                Result.retry()
            } else {
                repo.updateDownloadProgress(trackId, DownloadStatus.FAILED, 0)
                notifyFailed(notifId + 2, title, e.localizedMessage ?: "Lỗi kết nối mạng")
                Result.failure()
            }
        }
    }

    private fun createForegroundInfo(notifId: Int, title: String, progress: Int): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, VouyApplication.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_lotus_notif)
            .setContentTitle("Đang tải Pháp Thoại ($progress%)")
            .setContentText(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress, progress == 0)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    private fun notifyCompleted(notifId: Int, title: String, storageLabel: String) {
        val nm = applicationContext.getSystemService(NotificationManager::class.java) ?: return
        val notif = NotificationCompat.Builder(applicationContext, VouyApplication.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_lotus_notif)
            .setContentTitle("Đã tải xong ($storageLabel)")
            .setContentText(title)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(notifId, notif) }
    }

    private fun notifyFailed(notifId: Int, title: String, reason: String) {
        val nm = applicationContext.getSystemService(NotificationManager::class.java) ?: return
        val notif = NotificationCompat.Builder(applicationContext, VouyApplication.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_lotus_notif)
            .setContentTitle("Không thể tải: $title")
            .setContentText(reason)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(notifId, notif) }
    }

    companion object {
        const val KEY_TRACK_ID = "track_id"
        const val KEY_TITLE = "title"
        const val KEY_REMOTE_URL = "remote_url"
    }
}
