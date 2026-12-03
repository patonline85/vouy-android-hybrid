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
 * Worker tải Pháp Thoại chạy nền (WorkManager + OkHttp Streaming + Hỗ trợ tải tiếp Range).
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

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val trackId = inputData.getString(KEY_TRACK_ID) ?: return@withContext Result.failure()
        val title = inputData.getString(KEY_TITLE) ?: "Pháp Thoại"
        val remoteUrl = inputData.getString(KEY_REMOTE_URL) ?: return@withContext Result.failure()
        val localPath = inputData.getString(KEY_LOCAL_PATH) ?: return@withContext Result.failure()

        val repo = VouyApplication.instance.downloadRepository
        val notifId = trackId.hashCode() and 0x7FFFFFFF
        val targetFile = File(localPath).also { it.parentFile?.mkdirs() }
        val partFile = File("$localPath.part")

        runCatching { setForeground(createForegroundInfo(notifId, title, 0)) }
        repo.updateDownloadProgress(trackId, DownloadStatus.DOWNLOADING, 0)

        try {
            val existingBytes = if (partFile.exists()) partFile.length() else 0L
            val reqBuilder = Request.Builder().url(remoteUrl)
            if (existingBytes > 0L) {
                reqBuilder.addHeader("Range", "bytes=$existingBytes-")
            }

            client.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful && response.code != 206) {
                    // Nếu server không hỗ trợ Range (416) -> xóa file tạm tải lại từ đầu
                    if (response.code == 416 && partFile.exists()) {
                        partFile.delete()
                        return@withContext Result.retry()
                    }
                    repo.updateDownloadProgress(trackId, DownloadStatus.FAILED, 0)
                    return@withContext Result.failure()
                }

                val isResume = response.code == 206 && existingBytes > 0L
                val body = response.body ?: run {
                    repo.updateDownloadProgress(trackId, DownloadStatus.FAILED, 0)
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
                            if (isStopped) {
                                return@withContext Result.retry()
                            }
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

                if (targetFile.exists()) targetFile.delete()
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }

                val finalSize = targetFile.length()
                repo.updateDownloadProgress(
                    trackId = trackId,
                    status = DownloadStatus.COMPLETED,
                    progress = 100,
                    sizeBytes = finalSize,
                    localPath = targetFile.absolutePath
                )
                notifyCompleted(notifId + 1, title)
                Result.success()
            }
        } catch (e: Exception) {
            if (runAttemptCount < 2) {
                Result.retry()
            } else {
                repo.updateDownloadProgress(trackId, DownloadStatus.FAILED, 0)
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

    private fun notifyCompleted(notifId: Int, title: String) {
        val nm = applicationContext.getSystemService(NotificationManager::class.java) ?: return
        val notif = NotificationCompat.Builder(applicationContext, VouyApplication.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_lotus_notif)
            .setContentTitle("Đã tải xong Pháp Thoại")
            .setContentText(title)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(notifId, notif) }
    }

    companion object {
        const val KEY_TRACK_ID = "track_id"
        const val KEY_TITLE = "title"
        const val KEY_REMOTE_URL = "remote_url"
        const val KEY_LOCAL_PATH = "local_path"
    }
}
