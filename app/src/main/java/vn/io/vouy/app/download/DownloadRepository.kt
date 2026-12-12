package vn.io.vouy.app.download

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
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
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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

    private val isScanningLibrary = AtomicBoolean(false)

    @Volatile
    private var lastAutoScanMs: Long = 0L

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
        scanAndRestoreDownloadedTracks()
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
            } else if (t.status == DownloadStatus.FAILED && t.localPath.isNotBlank() && isLocalSourceReadable(t.localPath)) {
                db.updateProgress(t.id, DownloadStatus.COMPLETED, 100, t.fileSizeBytes, t.localPath)
                t.copy(status = DownloadStatus.COMPLETED, progress = 100)
            } else {
                t
            }
        }
        _tracks.value = list
    }

    /**
     * Quét lại các thư mục tải về của ứng dụng (Music/VoUy, Download/VoUy, bộ nhớ riêng và thư mục SAF đã chọn)
     * để khôi phục danh sách bài Pháp Thoại còn trên máy sau khi gỡ/cài lại app hoặc chuyển thư mục.
     */
    fun scanAndRestoreDownloadedTracks(force: Boolean = false, onComplete: ((Int) -> Unit)? = null) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastAutoScanMs) < AUTO_SCAN_COOLDOWN_MS) {
            onComplete?.invoke(0)
            return
        }
        if (!isScanningLibrary.compareAndSet(false, true)) {
            onComplete?.invoke(0)
            return
        }
        lastAutoScanMs = now

        scope.launch {
            var restoredCount = 0
            try {
                val allExisting = db.getAllTracks()
                val existingByPath = allExisting.associateBy { it.localPath.trim() }
                val completedPaths = mutableSetOf<String>()
                val completedKeys = mutableSetOf<String>()

                allExisting.forEach { t ->
                    val path = t.localPath.trim()
                    if (path.isNotBlank() && t.status == DownloadStatus.COMPLETED && isLocalSourceReadable(path)) {
                        completedPaths.add(path)
                        completedKeys.add(buildDedupSignature(t.title, t.fileSizeBytes))
                        extractDisplayNameKey(path)?.let { completedKeys.add(it) }
                    }
                }

                data class DiscoveredAudio(
                    val localPath: String,
                    val fileName: String,
                    val mediaTitle: String,
                    val durationMs: Long,
                    val sizeBytes: Long,
                    val modifiedMs: Long
                )

                val candidates = mutableListOf<DiscoveredAudio>()

                // 1. Thư mục bộ nhớ riêng của ứng dụng (phapthoai/)
                audioStorageDir.listFiles()?.forEach { file ->
                    if (file.isFile && file.length() > MIN_VALID_AUDIO_BYTES && isSupportedAudioFileName(file.name)) {
                        candidates.add(
                            DiscoveredAudio(
                                localPath = file.absolutePath,
                                fileName = file.name,
                                mediaTitle = "",
                                durationMs = 0L,
                                sizeBytes = file.length(),
                                modifiedMs = file.lastModified()
                            )
                        )
                    }
                }

                // 2. Thư mục công khai Music/VoUy & Download/VoUy qua MediaStore (Android 10+) hoặc File (Android 8-9)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    runCatching {
                        val projection = arrayOf(
                            MediaStore.Audio.Media._ID,
                            MediaStore.Audio.Media.DISPLAY_NAME,
                            MediaStore.Audio.Media.TITLE,
                            MediaStore.Audio.Media.DURATION,
                            MediaStore.Audio.Media.SIZE,
                            MediaStore.Audio.Media.DATE_ADDED,
                            MediaStore.Audio.Media.RELATIVE_PATH
                        )
                        val selection = "(${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? OR ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? OR ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?) AND ${MediaStore.Audio.Media.SIZE} > ?"
                        val selectionArgs = arrayOf(
                            "%Music/VoUy%",
                            "%Download/VoUy%",
                            "%Music/phapthoai%",
                            MIN_VALID_AUDIO_BYTES.toString()
                        )
                        context.contentResolver.query(
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                            projection,
                            selection,
                            selectionArgs,
                            "${MediaStore.Audio.Media.DATE_ADDED} DESC"
                        )?.use { cursor ->
                            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                            val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)

                            while (cursor.moveToNext()) {
                                val id = cursor.getLong(idCol)
                                val displayName = cursor.getString(nameCol).orEmpty()
                                val title = cursor.getString(titleCol).orEmpty()
                                val dur = cursor.getLong(durCol).coerceAtLeast(0L)
                                val size = cursor.getLong(sizeCol).coerceAtLeast(0L)
                                val dateSec = cursor.getLong(dateCol).coerceAtLeast(0L)
                                if (displayName.isBlank() || isSupportedAudioFileName(displayName)) {
                                    val uriStr = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id).toString()
                                    if (isLocalSourceReadable(uriStr)) {
                                        candidates.add(
                                            DiscoveredAudio(
                                                localPath = uriStr,
                                                fileName = displayName,
                                                mediaTitle = title,
                                                durationMs = dur,
                                                sizeBytes = size,
                                                modifiedMs = if (dateSec > 0L) dateSec * 1000L else System.currentTimeMillis()
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val publicRoots = listOf(
                        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "VoUy"),
                        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "VoUy")
                    )
                    publicRoots.forEach { dir ->
                        if (dir.isDirectory && dir.canRead()) {
                            dir.listFiles()?.forEach { file ->
                                if (file.isFile && file.length() > MIN_VALID_AUDIO_BYTES && isSupportedAudioFileName(file.name)) {
                                    candidates.add(
                                        DiscoveredAudio(
                                            localPath = file.absolutePath,
                                            fileName = file.name,
                                            mediaTitle = "",
                                            durationMs = 0L,
                                            sizeBytes = file.length(),
                                            modifiedMs = file.lastModified()
                                        )
                                    )
                                }
                            }
                        }
                    }
                }

                // 3. Thư mục tùy chọn SAF (nếu người dùng từng chọn / mới chọn sau khi cài lại app)
                getCustomSafTreeUri()?.let { treeUri ->
                    runCatching {
                        val treeDoc = DocumentFile.fromTreeUri(context, treeUri)
                        treeDoc?.listFiles()?.forEach { doc ->
                            val name = doc.name.orEmpty()
                            val mime = doc.type.orEmpty().lowercase(Locale.ROOT)
                            val isAudio = mime.startsWith("audio/") || isSupportedAudioFileName(name)
                            if (doc.isFile && isAudio && doc.length() > MIN_VALID_AUDIO_BYTES) {
                                val uriStr = doc.uri.toString()
                                if (isLocalSourceReadable(uriStr)) {
                                    candidates.add(
                                        DiscoveredAudio(
                                            localPath = uriStr,
                                            fileName = name,
                                            mediaTitle = "",
                                            durationMs = 0L,
                                            sizeBytes = doc.length(),
                                            modifiedMs = doc.lastModified()
                                        )
                                    )
                                }
                            }
                        }
                    }
                }

                // Nạp từng file hợp lệ vào DB (chống trùng lặp tuyệt đối)
                for (item in candidates) {
                    val path = item.localPath.trim()
                    if (path.isBlank() || path in completedPaths) continue

                    val existingFailed = existingByPath[path]
                    if (existingFailed != null && existingFailed.status == DownloadStatus.FAILED && isLocalSourceReadable(path)) {
                        db.upsertTrack(existingFailed.copy(status = DownloadStatus.COMPLETED, progress = 100))
                        completedPaths.add(path)
                        restoredCount++
                        continue
                    }

                    val displayTitle = cleanRestoredTitle(item.fileName, item.mediaTitle)
                    val titleSig = buildDedupSignature(displayTitle, item.sizeBytes)
                    val fileKey = normalizeNameKey(item.fileName.substringBeforeLast('.'))
                    if (titleSig in completedKeys || (fileKey.isNotBlank() && fileKey in completedKeys)) {
                        continue
                    }

                    var resolvedDurMs = item.durationMs
                    var resolvedTitle = displayTitle
                    if (resolvedDurMs <= 0L) {
                        val meta = readAudioMetadataSafe(path)
                        if (meta.first > 0L) resolvedDurMs = meta.first
                        if (meta.second.isNotBlank() && resolvedTitle == "Pháp Thoại Đã Tải") {
                            resolvedTitle = cleanRestoredTitle(item.fileName, meta.second)
                        }
                    }

                    val durText = if (resolvedDurMs > 0L) formatDurationMs(resolvedDurMs) else ""
                    val trackId = buildRestoredTrackId(path)
                    val track = AudioTrack(
                        id = trackId,
                        title = resolvedTitle,
                        category = CATEGORY_RESTORED_LOCAL,
                        categoryName = "Pháp Thoại Đã Tải",
                        durationText = durText,
                        createdDate = "",
                        remoteUrl = "",
                        localPath = path,
                        fileSizeBytes = item.sizeBytes,
                        downloadedAt = if (item.modifiedMs > 0L) item.modifiedMs else System.currentTimeMillis(),
                        lastPositionMs = 0L,
                        durationMs = resolvedDurMs,
                        status = DownloadStatus.COMPLETED,
                        progress = 100
                    )
                    db.upsertTrack(track)
                    completedPaths.add(path)
                    completedKeys.add(titleSig)
                    if (fileKey.isNotBlank()) completedKeys.add(fileKey)
                    restoredCount++
                }

                if (restoredCount > 0) {
                    reloadFromDb()
                }
            } finally {
                isScanningLibrary.set(false)
                onComplete?.invoke(restoredCount)
            }
        }
    }

    private fun readAudioMetadataSafe(localPath: String): Pair<Long, String> {
        val mmr = MediaMetadataRetriever()
        return try {
            if (localPath.startsWith("content://")) {
                mmr.setDataSource(context, Uri.parse(localPath))
            } else {
                mmr.setDataSource(localPath)
            }
            val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().trim()
            Pair(durMs.coerceAtLeast(0L), title)
        } catch (_e: Throwable) {
            Pair(0L, "")
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun extractDisplayNameKey(localPath: String): String? {
        if (localPath.isBlank()) return null
        val leaf = runCatching {
            if (localPath.startsWith("content://")) {
                DocumentFile.fromSingleUri(context, Uri.parse(localPath))?.name
            } else {
                File(localPath).name
            }
        }.getOrNull().orEmpty()
        val clean = normalizeNameKey(leaf.substringBeforeLast('.'))
        return clean.ifBlank { null }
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
        const val CATEGORY_RESTORED_LOCAL = "downloaded_local"

        private const val MIN_VALID_AUDIO_BYTES = 4096L
        private const val AUTO_SCAN_COOLDOWN_MS = 45_000L
        private val SUPPORTED_AUDIO_EXTS = setOf("mp3", "m4a", "aac", "ogg", "wav", "flac")

        fun isSupportedAudioFileName(fileName: String): Boolean {
            val ext = fileName.substringAfterLast('.', "").trim().lowercase(Locale.ROOT)
            return ext in SUPPORTED_AUDIO_EXTS
        }

        fun formatDurationMs(durationMs: Long): String {
            if (durationMs <= 0L) return ""
            val totalSec = durationMs / 1000L
            val h = totalSec / 3600L
            val m = (totalSec % 3600L) / 60L
            val s = totalSec % 60L
            return if (h > 0L) {
                String.format(Locale.US, "%d:%02d:%02d", h, m, s)
            } else {
                String.format(Locale.US, "%02d:%02d", m, s)
            }
        }

        fun cleanRestoredTitle(fileName: String, mediaTitle: String = ""): String {
            val fromFile = fileName.trim().substringBeforeLast('.').trim()
            val candidate = when {
                fromFile.isNotBlank() && !fromFile.matches(Regex("^\\d+$")) -> fromFile
                mediaTitle.isNotBlank() && !mediaTitle.matches(Regex("^\\d+$")) -> mediaTitle.trim()
                fromFile.isNotBlank() -> fromFile
                else -> "Pháp Thoại Đã Tải"
            }
            return Normalizer.normalize(candidate, Normalizer.Form.NFC)
        }

        fun normalizeNameKey(raw: String): String {
            return Normalizer.normalize(raw, Normalizer.Form.NFC)
                .trim()
                .lowercase(Locale.ROOT)
                .replace(Regex("[\\s_-]+"), " ")
        }

        fun buildDedupSignature(title: String, sizeBytes: Long): String {
            val approxBucket = if (sizeBytes > 0L) sizeBytes / 4096L else 0L
            return "${normalizeNameKey(title)}|$approxBucket"
        }

        fun buildRestoredTrackId(localPath: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(localPath.trim().toByteArray(Charsets.UTF_8))
            val hex = digest.take(8).joinToString("") { "%02x".format(it) }
            return "local_$hex"
        }
    }
}
