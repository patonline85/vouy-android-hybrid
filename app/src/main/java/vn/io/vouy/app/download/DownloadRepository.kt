package vn.io.vouy.app.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import vn.io.vouy.app.data.AudioTrack
import vn.io.vouy.app.data.DownloadStatus
import vn.io.vouy.app.data.VouyDatabaseHelper
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

class DownloadRepository(
    private val context: Context,
    private val db: VouyDatabaseHelper
) {
    private val prefs = context.getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val _tracks = MutableStateFlow<List<AudioTrack>>(emptyList())
    val tracks: StateFlow<List<AudioTrack>> = _tracks.asStateFlow()

    val audioStorageDir: File
        get() {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir
            return File(base, "phapthoai").apply { mkdirs() }
        }

    init {
        reloadFromDb()
    }

    fun reloadFromDb() {
        val list = db.getAllTracks().map { t ->
            if (t.status == DownloadStatus.COMPLETED && t.localPath.isNotBlank() && !File(t.localPath).exists()) {
                db.updateProgress(t.id, DownloadStatus.FAILED, 0)
                t.copy(status = DownloadStatus.FAILED, progress = 0)
            } else {
                t
            }
        }
        _tracks.value = list
    }

    fun isWifiOnlyEnabled(): Boolean = prefs.getBoolean("dl_wifi_only", false)

    fun setWifiOnlyEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("dl_wifi_only", enabled).apply()
    }

    fun getCompletedLocalFile(trackId: String): File? {
        val track = db.getTrack(trackId) ?: return null
        if (track.status != DownloadStatus.COMPLETED || track.localPath.isBlank()) return null
        val file = File(track.localPath)
        return if (file.exists() && file.length() > 0L) file else null
    }

    /**
     * A5: Tra cứu thông tin bài Pháp Thoại từ PocketBase khi người dùng bấm nút tải trong Radio
     * rồi tự động đưa vào hàng đợi tải về kho ngoại tuyến.
     */
    fun enqueueFromCmsUrl(recordId: String, audioUrl: String, onQueued: (String) -> Unit) {
        scope.launch {
            var title = runCatching {
                val seg = Uri.parse(audioUrl).lastPathSegment ?: "Pháp Thoại"
                URLDecoder.decode(seg, "UTF-8").substringBeforeLast('.')
            }.getOrDefault("Pháp Thoại Vô Úy")
            var category = ""
            var categoryName = "Pháp Thoại"
            var duration = ""
            var created = ""

            runCatching {
                val req = Request.Builder()
                    .url("https://cms.vouy.io.vn/api/collections/playlist/records/$recordId")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val json = JSONObject(resp.body?.string().orEmpty())
                        title = json.optString("title").trim().ifEmpty { title }
                        category = json.optString("category").trim()
                        categoryName = when (category) {
                            "phat-phap-trong-doi-song" -> "Phật Pháp trong Đời Sống"
                            "phap-thoai" -> "Trích Đoạn Pháp Thoại"
                            "nhac-phat-giao" -> "Nhạc Phật Giáo"
                            else -> "Pháp Thoại"
                        }
                        duration = json.optString("duration").trim()
                        created = json.optString("created").trim()
                    }
                }
            }

            val track = AudioTrack(
                id = recordId,
                title = title,
                category = category,
                categoryName = categoryName,
                durationText = duration,
                createdDate = created,
                remoteUrl = audioUrl,
                status = DownloadStatus.QUEUED,
                progress = 0
            )
            enqueueDownload(track)
            onQueued(title)
        }
    }

    fun enqueueDownload(track: AudioTrack) {
        if (track.remoteUrl.isBlank()) return
        val existing = db.getTrack(track.id)
        if (existing != null && existing.status == DownloadStatus.COMPLETED && File(existing.localPath).exists()) {
            reloadFromDb()
            return
        }

        val queued = track.copy(
            status = DownloadStatus.QUEUED,
            progress = 0,
            localPath = resolveTargetFile(track.id, track.remoteUrl).absolutePath
        )
        db.upsertTrack(queued)
        reloadFromDb()

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (isWifiOnlyEnabled()) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresStorageNotLow(true)
            .build()

        val input = Data.Builder()
            .putString(AudioDownloadWorker.KEY_TRACK_ID, queued.id)
            .putString(AudioDownloadWorker.KEY_TITLE, queued.title)
            .putString(AudioDownloadWorker.KEY_REMOTE_URL, queued.remoteUrl)
            .putString(AudioDownloadWorker.KEY_LOCAL_PATH, queued.localPath)
            .build()

        // B21: setExpedited để Android 12+ không chặn tải khi chuyển sang nền
        val work = OneTimeWorkRequestBuilder<AudioDownloadWorker>()
            .setConstraints(constraints)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(input)
            .addTag("download_${queued.id}")
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "vouy_dl_${queued.id}",
            ExistingWorkPolicy.REPLACE,
            work
        )
    }

    fun updateDownloadProgress(trackId: String, status: String, progress: Int, sizeBytes: Long = -1L, localPath: String? = null) {
        db.updateProgress(trackId, status, progress, sizeBytes, localPath)
        reloadFromDb()
    }

    fun deleteTrack(trackId: String) {
        WorkManager.getInstance(context).cancelUniqueWork("vouy_dl_$trackId")
        val existing = db.getTrack(trackId)
        if (existing != null && existing.localPath.isNotBlank()) {
            runCatching { File(existing.localPath).delete() }
            runCatching { File("${existing.localPath}.part").delete() }
        }
        db.deleteTrack(trackId)
        reloadFromDb()
    }

    fun getTotalStorageBytes(): Long {
        return _tracks.value
            .filter { it.status == DownloadStatus.COMPLETED }
            .sumOf { t ->
                val f = File(t.localPath)
                if (f.exists()) f.length() else t.fileSizeBytes
            }
    }

    fun exportToDeviceMusic(track: AudioTrack): Uri? {
        val src = File(track.localPath)
        if (!src.exists()) return null
        val safeName = track.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { track.id }
        val ext = src.extension.ifBlank { "mp3" }
        val displayName = "$safeName.$ext"
        val mime = when (ext.lowercase()) {
            "m4a", "aac" -> "audio/mp4"
            "wav" -> "audio/wav"
            "ogg" -> "audio/ogg"
            else -> "audio/mpeg"
        }

        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val cv = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Audio.Media.MIME_TYPE, mime)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/VoUy")
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
                resolver.openOutputStream(uri)?.use { out ->
                    src.inputStream().use { input -> input.copyTo(out) }
                }
                cv.clear()
                cv.put(MediaStore.Audio.Media.IS_PENDING, 0)
                resolver.update(uri, cv, null, null)
                uri
            } else {
                val outDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                    "VoUy"
                ).apply { mkdirs() }
                val dest = File(outDir, displayName)
                src.copyTo(dest, overwrite = true)
                Uri.fromFile(dest)
            }
        }.getOrNull()
    }

    fun toWebStatesJson(): String {
        val arr = JSONArray()
        _tracks.value.forEach { arr.put(it.toStateJson()) }
        return arr.toString()
    }

    private fun resolveTargetFile(trackId: String, remoteUrl: String): File {
        val safeId = trackId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val ext = Uri.parse(remoteUrl).lastPathSegment
            ?.substringAfterLast('.', "")
            ?.lowercase()
            ?.takeIf { it in setOf("mp3", "m4a", "aac", "ogg", "wav", "flac") }
            ?: "mp3"
        return File(audioStorageDir, "$safeId.$ext")
    }
}
