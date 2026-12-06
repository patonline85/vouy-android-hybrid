package vn.io.vouy.app.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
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
import vn.io.vouy.app.data.CustomPlaylist
import vn.io.vouy.app.data.DownloadStatus
import vn.io.vouy.app.data.VouyDatabaseHelper
import vn.io.vouy.app.security.VouySecurityPolicy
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

    private val _playlists = MutableStateFlow<List<CustomPlaylist>>(emptyList())
    val playlists: StateFlow<List<CustomPlaylist>> = _playlists.asStateFlow()

    val audioStorageDir: File
        get() {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir
            return File(base, "phapthoai").apply { mkdirs() }
        }

    val stagingDir: File
        get() = File(context.cacheDir, "dl_staging").apply { mkdirs() }

    init {
        reloadFromDb()
        reloadPlaylistsFromDb()
    }

    fun reloadPlaylistsFromDb() {
        _playlists.value = db.getAllPlaylists()
    }

    fun createPlaylist(name: String, initialTrackIds: List<String> = emptyList()): Long {
        val id = db.createPlaylist(name, initialTrackIds)
        reloadPlaylistsFromDb()
        return id
    }

    fun renamePlaylist(playlistId: Long, newName: String) {
        db.renamePlaylist(playlistId, newName)
        reloadPlaylistsFromDb()
    }

    fun deletePlaylist(playlistId: Long) {
        db.deletePlaylist(playlistId)
        reloadPlaylistsFromDb()
    }

    fun setPlaylistTracks(playlistId: Long, trackIds: List<String>) {
        db.setPlaylistTracks(playlistId, trackIds)
        reloadPlaylistsFromDb()
    }

    fun addTrackToPlaylist(playlistId: Long, trackId: String) {
        db.addTrackToPlaylist(playlistId, trackId)
        reloadPlaylistsFromDb()
    }

    fun removeTrackFromPlaylist(playlistId: Long, trackId: String) {
        db.removeTrackFromPlaylist(playlistId, trackId)
        reloadPlaylistsFromDb()
    }

    fun getStorageMode(): String = prefs.getString(PREF_STORAGE_MODE, STORAGE_PUBLIC_MUSIC) ?: STORAGE_PUBLIC_MUSIC

    fun setStorageMode(mode: String) {
        prefs.edit().putString(PREF_STORAGE_MODE, mode).apply()
    }

    fun getCustomSafTreeUri(): Uri? {
        val raw = prefs.getString(PREF_SAF_URI, null) ?: return null
        return runCatching { Uri.parse(raw) }.getOrNull()
    }

    fun setCustomSafFolder(treeUri: Uri, label: String) {
        prefs.edit()
            .putString(PREF_STORAGE_MODE, STORAGE_CUSTOM_SAF)
            .putString(PREF_SAF_URI, treeUri.toString())
            .putString(PREF_SAF_LABEL, label.ifBlank { "Thư mục đã chọn" })
            .apply()
    }

    fun getStorageDisplayLabel(): String = when (getStorageMode()) {
        STORAGE_PUBLIC_MUSIC -> "Music/VoUy (Công khai)"
        STORAGE_CUSTOM_SAF -> prefs.getString(PREF_SAF_LABEL, "Thư mục tùy chọn") ?: "Thư mục tùy chọn"
        else -> "Bộ nhớ riêng ứng dụng"
    }

    fun isLocalSourceReadable(localPath: String): Boolean {
        if (localPath.isBlank()) return false
        return if (localPath.startsWith("content://")) {
            runCatching {
                val uri = Uri.parse(localPath)
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    afd.length == -1L || afd.length > 4096L
                } ?: false
            }.getOrDefault(false)
        } else {
            val f = File(localPath)
            f.exists() && f.length() > 4096L
        }
    }

    fun reloadFromDb() {
        val list = db.getAllTracks().map { t ->
            if (t.status == DownloadStatus.COMPLETED && t.localPath.isNotBlank() && !isLocalSourceReadable(t.localPath)) {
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

    /**
     * Trả về Uri phát được cho ExoPlayer (hỗ trợ cả file:// cũ trong bộ nhớ riêng lẫn content:// của MediaStore / SAF).
     */
    fun resolvePlayableLocalUri(trackId: String): Uri? {
        val track = db.getTrack(trackId) ?: return null
        if (track.status != DownloadStatus.COMPLETED || track.localPath.isBlank()) return null
        if (!isLocalSourceReadable(track.localPath)) return null
        return if (track.localPath.startsWith("content://")) {
            Uri.parse(track.localPath)
        } else {
            Uri.fromFile(File(track.localPath))
        }
    }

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

    fun enqueueDownload(track: AudioTrack, forceRedownload: Boolean = false) {
        if (track.remoteUrl.isBlank()) return
        val existing = db.getTrack(track.id)
        if (!forceRedownload && existing != null && existing.status == DownloadStatus.COMPLETED && isLocalSourceReadable(existing.localPath)) {
            reloadFromDb()
            return
        }

        val queued = track.copy(
            status = DownloadStatus.QUEUED,
            progress = 0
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
            .build()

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

    /**
     * Lưu file tạm đã tải xong & xác thực hợp lệ vào đúng vị trí người dùng đã chọn:
     *  - Music/VoUy (MediaStore / công khai)
     *  - Thư mục tùy chọn SAF (Bộ nhớ trong / Thẻ nhớ SD)
     *  - Bộ nhớ riêng ứng dụng (fallback an toàn)
     */
    fun persistCompletedFileToConfiguredStorage(stagedFile: File, trackId: String, title: String, remoteUrl: String): Pair<String, Long> {
        val ext = resolveExtension(remoteUrl)
        val mime = guessAudioMime(ext)
        val safeIdFallback = trackId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "vouy_audio" }
        val safeTitle = VouySecurityPolicy.sanitizeFileNameSegment(title, fallback = safeIdFallback).take(90)
        val displayName = "$safeTitle.$ext"
        val sizeBytes = stagedFile.length()

        when (getStorageMode()) {
            STORAGE_CUSTOM_SAF -> {
                val treeUri = getCustomSafTreeUri()
                if (treeUri != null) {
                    val savedUri = runCatching {
                        val treeDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return@runCatching null
                        treeDoc.findFile(displayName)?.delete()
                        val newDoc = treeDoc.createFile(mime, safeTitle) ?: return@runCatching null
                        context.contentResolver.openOutputStream(newDoc.uri)?.use { out ->
                            stagedFile.inputStream().use { inp -> inp.copyTo(out) }
                        } ?: return@runCatching null
                        newDoc.uri.toString()
                    }.getOrNull()
                    if (savedUri != null) {
                        runCatching { stagedFile.delete() }
                        return Pair(savedUri, sizeBytes)
                    }
                }
            }
            STORAGE_PUBLIC_MUSIC -> {
                val savedPathOrUri = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val cv = ContentValues().apply {
                            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                            put(MediaStore.Audio.Media.MIME_TYPE, mime)
                            put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/VoUy")
                            put(MediaStore.Audio.Media.IS_PENDING, 1)
                        }
                        val resolver = context.contentResolver
                        val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv) ?: return@runCatching null
                        resolver.openOutputStream(uri)?.use { out ->
                            stagedFile.inputStream().use { inp -> inp.copyTo(out) }
                        } ?: run {
                            resolver.delete(uri, null, null)
                            return@runCatching null
                        }
                        cv.clear()
                        cv.put(MediaStore.Audio.Media.IS_PENDING, 0)
                        resolver.update(uri, cv, null, null)
                        uri.toString()
                    } else {
                        val outDir = File(
                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                            "VoUy"
                        ).apply { mkdirs() }
                        val dest = File(outDir, displayName)
                        if (!VouySecurityPolicy.isChildInsideDirectory(outDir, dest)) return@runCatching null
                        stagedFile.copyTo(dest, overwrite = true)
                        dest.absolutePath
                    }
                }.getOrNull()
                if (savedPathOrUri != null) {
                    runCatching { stagedFile.delete() }
                    return Pair(savedPathOrUri, sizeBytes)
                }
            }
        }

        // Fallback an toàn vào bộ nhớ riêng ứng dụng
        val safeId = trackId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val privateDest = File(audioStorageDir, "$safeId.$ext")
        if (privateDest.exists()) privateDest.delete()
        if (!stagedFile.renameTo(privateDest)) {
            stagedFile.copyTo(privateDest, overwrite = true)
            runCatching { stagedFile.delete() }
        }
        return Pair(privateDest.absolutePath, privateDest.length())
    }

    fun updateDownloadProgress(trackId: String, status: String, progress: Int, sizeBytes: Long = -1L, localPath: String? = null) {
        db.updateProgress(trackId, status, progress, sizeBytes, localPath)
        reloadFromDb()
    }

    fun deleteTrack(trackId: String) {
        WorkManager.getInstance(context).cancelUniqueWork("vouy_dl_$trackId")
        val existing = db.getTrack(trackId)
        if (existing != null && existing.localPath.isNotBlank()) {
            if (existing.localPath.startsWith("content://")) {
                val uri = Uri.parse(existing.localPath)
                runCatching {
                    val doc = DocumentFile.fromSingleUri(context, uri)
                    if (doc != null && doc.exists()) doc.delete()
                    else context.contentResolver.delete(uri, null, null)
                }
            } else {
                runCatching { File(existing.localPath).delete() }
                runCatching { File("${existing.localPath}.part").delete() }
            }
        }
        val safeId = trackId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        runCatching { File(stagingDir, "$safeId.part").delete() }
        runCatching { File(stagingDir, "$safeId.etag").delete() }
        db.deleteTrack(trackId)
        reloadFromDb()
        reloadPlaylistsFromDb()
    }

    fun getTotalStorageBytes(): Long {
        return _tracks.value
            .filter { it.status == DownloadStatus.COMPLETED }
            .sumOf { t ->
                if (t.fileSizeBytes > 0L) t.fileSizeBytes
                else if (!t.localPath.startsWith("content://")) File(t.localPath).length()
                else 0L
            }
    }

    fun exportToDeviceMusic(track: AudioTrack): Uri? {
        if (track.localPath.isBlank()) return null
        val safeIdFallback = track.id.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "vouy_audio" }
        val safeName = VouySecurityPolicy.sanitizeFileNameSegment(track.title, fallback = safeIdFallback).take(90)
        val ext = resolveExtension(track.remoteUrl.ifBlank { track.localPath })
        val displayName = "$safeName.$ext"
        val mime = guessAudioMime(ext)

        return runCatching {
            val inputStream = if (track.localPath.startsWith("content://")) {
                context.contentResolver.openInputStream(Uri.parse(track.localPath))
            } else {
                val f = File(track.localPath)
                if (f.exists()) f.inputStream() else null
            } ?: return null

            inputStream.use { input ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val cv = ContentValues().apply {
                        put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                        put(MediaStore.Audio.Media.MIME_TYPE, mime)
                        put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/VoUy")
                        put(MediaStore.Audio.Media.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
                    resolver.openOutputStream(uri)?.use { out -> input.copyTo(out) }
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
                    if (!VouySecurityPolicy.isChildInsideDirectory(outDir, dest)) return null
                    dest.outputStream().use { out -> input.copyTo(out) }
                    Uri.fromFile(dest)
                }
            }
        }.getOrNull()
    }

    fun toWebStatesJson(): String {
        val arr = JSONArray()
        _tracks.value.forEach { arr.put(it.toStateJson()) }
        return arr.toString()
    }

    private fun resolveExtension(urlOrPath: String): String {
        return Uri.parse(urlOrPath).lastPathSegment
            ?.substringAfterLast('.', "")
            ?.lowercase()
            ?.takeIf { it in setOf("mp3", "m4a", "aac", "ogg", "wav", "flac") }
            ?: "mp3"
    }

    private fun guessAudioMime(ext: String): String = when (ext.lowercase()) {
        "m4a", "aac" -> "audio/mp4"
        "wav" -> "audio/wav"
        "ogg" -> "audio/ogg"
        "flac" -> "audio/flac"
        else -> "audio/mpeg"
    }

    companion object {
        const val PREF_STORAGE_MODE = "dl_storage_mode"
        const val PREF_SAF_URI = "dl_saf_tree_uri"
        const val PREF_SAF_LABEL = "dl_saf_tree_label"

        const val STORAGE_PUBLIC_MUSIC = "public_music"
        const val STORAGE_APP_PRIVATE = "app_private"
        const val STORAGE_CUSTOM_SAF = "custom_saf"
    }
}
