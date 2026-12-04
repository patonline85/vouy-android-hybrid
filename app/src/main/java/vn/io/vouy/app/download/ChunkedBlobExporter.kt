package vn.io.vouy.app.download

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import vn.io.vouy.app.R
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.security.VouySecurityPolicy
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Ghi tệp xuất ra từ tất cả ứng dụng con trong bảng menu bên (Cắt nhạc, Tạo video, Tạo ảnh,
 * Phụ đề Studio, Tạo giọng đọc, PDF, Nén ảnh...) theo từng mảnh 512KB vào đúng vị trí lưu người dùng chọn:
 *  - MODE_PUBLIC_AUTO: Tự phân loại vào bộ nhớ công khai (Music/VoUy, Movies/VoUy, Pictures/VoUy, Download/VoUy)
 *  - MODE_PUBLIC_DOWNLOADS: Gom chung toàn bộ vào Download/VoUy (1 thư mục duy nhất cực dễ tìm)
 *  - MODE_CUSTOM_SAF: Thư mục tùy chọn người dùng cấp quyền qua SAF (Bộ nhớ trong / Thẻ nhớ SD)
 *  - MODE_APP_PRIVATE: Bộ nhớ riêng của ứng dụng (chỉ dùng nếu người dùng chủ động chọn ẩn)
 *
 * Tự chuẩn hóa MIME (gỡ `;codecs=...` gây lỗi MediaStore) & tránh TransactionTooLargeException kể cả file > 100MB.
 */
class ChunkedBlobExporter(private val context: Context) {

    data class ExportResult(
        val fileName: String,
        val uri: Uri?,
        val locationLabel: String
    )

    private data class ExportSession(
        val id: String,
        val fileName: String,
        val mimeType: String,
        val outputStream: OutputStream,
        val mediaUri: Uri?,
        val legacyFile: File?,
        val isMediaStorePending: Boolean,
        val locationLabel: String,
        var bytesWritten: Long = 0L
    )

    private val prefs = context.getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
    private val sessions = ConcurrentHashMap<String, ExportSession>()

    fun getStorageMode(): String =
        prefs.getString(PREF_STUDIO_STORAGE_MODE, MODE_PUBLIC_AUTO) ?: MODE_PUBLIC_AUTO

    fun setStorageMode(mode: String) {
        prefs.edit().putString(PREF_STUDIO_STORAGE_MODE, mode).apply()
    }

    fun getCustomSafTreeUri(): Uri? {
        val raw = prefs.getString(PREF_STUDIO_SAF_URI, null) ?: return null
        return runCatching { Uri.parse(raw) }.getOrNull()
    }

    fun setCustomSafFolder(treeUri: Uri, label: String) {
        prefs.edit()
            .putString(PREF_STUDIO_STORAGE_MODE, MODE_CUSTOM_SAF)
            .putString(PREF_STUDIO_SAF_URI, treeUri.toString())
            .putString(PREF_STUDIO_SAF_LABEL, label.ifBlank { "Thư mục đã chọn" })
            .apply()
    }

    fun getStorageDisplayLabel(): String = when (getStorageMode()) {
        MODE_PUBLIC_AUTO -> "Công khai (Music / Movies / Pictures / Download)"
        MODE_PUBLIC_DOWNLOADS -> "Download/VoUy (Gom chung công khai)"
        MODE_CUSTOM_SAF -> prefs.getString(PREF_STUDIO_SAF_LABEL, "Thư mục tùy chọn") ?: "Thư mục tùy chọn"
        else -> "Bộ nhớ riêng ứng dụng"
    }

    fun begin(rawFileName: String, rawMimeType: String): String? {
        val cleanMime = normalizeMimeType(rawMimeType, rawFileName)
        val safeName = sanitizeFileName(rawFileName, cleanMime)
        val finalMime = normalizeMimeType(cleanMime, safeName)
        val sessionId = UUID.randomUUID().toString()

        val mode = getStorageMode()
        val session: ExportSession? = when (mode) {
            MODE_CUSTOM_SAF -> openCustomSafSession(sessionId, safeName, finalMime)
                ?: openPublicSession(sessionId, safeName, finalMime, forceDownloads = true)
            MODE_PUBLIC_DOWNLOADS -> openPublicSession(sessionId, safeName, finalMime, forceDownloads = true)
            MODE_APP_PRIVATE -> openAppPrivateSession(sessionId, safeName, finalMime)
            else -> openPublicSession(sessionId, safeName, finalMime, forceDownloads = false)
                ?: openPublicSession(sessionId, safeName, finalMime, forceDownloads = true)
        } ?: openAppPrivateSession(sessionId, safeName, finalMime)

        if (session == null) return null
        sessions[sessionId] = session
        return sessionId
    }

    fun appendBase64Chunk(sessionId: String, base64Chunk: String): Boolean {
        val session = sessions[sessionId] ?: return false
        return runCatching {
            val bytes = Base64.decode(base64Chunk, Base64.DEFAULT)
            session.outputStream.write(bytes)
            session.bytesWritten += bytes.size
            true
        }.getOrDefault(false)
    }

    fun writeRawBytes(sessionId: String, buffer: ByteArray, length: Int): Boolean {
        val session = sessions[sessionId] ?: return false
        return runCatching {
            session.outputStream.write(buffer, 0, length)
            session.bytesWritten += length
            true
        }.getOrDefault(false)
    }

    fun commit(sessionId: String): ExportResult? {
        val session = sessions.remove(sessionId) ?: return null
        return runCatching {
            session.outputStream.flush()
            session.outputStream.close()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && session.isMediaStorePending && session.mediaUri != null) {
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                context.contentResolver.update(session.mediaUri, cv, null, null)
            }
            if (session.legacyFile != null && session.legacyFile.exists()) {
                runCatching {
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(session.legacyFile.absolutePath),
                        arrayOf(session.mimeType),
                        null
                    )
                }
            }
            notifyExportSuccess(session.fileName, session.mimeType, session.mediaUri, session.locationLabel)
            ExportResult(session.fileName, session.mediaUri, session.locationLabel)
        }.getOrNull()
    }

    fun cancel(sessionId: String) {
        val session = sessions.remove(sessionId) ?: return
        runCatching { session.outputStream.close() }
        if (session.isMediaStorePending && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && session.mediaUri != null) {
            runCatching { context.contentResolver.delete(session.mediaUri, null, null) }
        } else if (session.mediaUri != null && session.mediaUri.scheme == "content") {
            runCatching {
                DocumentFile.fromSingleUri(context, session.mediaUri)?.delete()
            }
        } else {
            runCatching { session.legacyFile?.delete() }
        }
    }

    private fun openCustomSafSession(sessionId: String, safeName: String, mime: String): ExportSession? {
        val treeUri = getCustomSafTreeUri() ?: return null
        val label = prefs.getString(PREF_STUDIO_SAF_LABEL, "Thư mục tùy chọn") ?: "Thư mục tùy chọn"
        return runCatching {
            val treeDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return@runCatching null
            if (!treeDoc.canWrite()) return@runCatching null

            // Tránh lỗi lặp đuôi tệp (.mp3.mp3 / .jpg.jpg) trên một số máy Android SAF
            val mappedExt = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.lowercase()
            val fileExt = safeName.substringAfterLast('.', "").lowercase()
            val docCreateName = if (!mappedExt.isNullOrBlank() && mappedExt == fileExt && safeName.contains('.')) {
                safeName.substringBeforeLast('.')
            } else {
                safeName
            }

            val newDoc = treeDoc.createFile(mime, docCreateName)
                ?: treeDoc.createFile("application/octet-stream", safeName)
                ?: return@runCatching null
            val os = context.contentResolver.openOutputStream(newDoc.uri) ?: run {
                runCatching { newDoc.delete() }
                return@runCatching null
            }
            ExportSession(
                id = sessionId,
                fileName = newDoc.name ?: safeName,
                mimeType = mime,
                outputStream = os,
                mediaUri = newDoc.uri,
                legacyFile = null,
                isMediaStorePending = false,
                locationLabel = label
            )
        }.getOrNull()
    }

    private fun openPublicSession(
        sessionId: String,
        safeName: String,
        mime: String,
        forceDownloads: Boolean
    ): ExportSession? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val (collection, relPath) = if (forceDownloads) {
                    Pair(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "${Environment.DIRECTORY_DOWNLOADS}/VoUy")
                } else {
                    resolveMediaStoreTarget(mime)
                }
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(collection, cv) ?: return@runCatching null
                val os = resolver.openOutputStream(uri) ?: run {
                    resolver.delete(uri, null, null)
                    return@runCatching null
                }
                ExportSession(
                    id = sessionId,
                    fileName = safeName,
                    mimeType = mime,
                    outputStream = os,
                    mediaUri = uri,
                    legacyFile = null,
                    isMediaStorePending = true,
                    locationLabel = relPath
                )
            } else {
                val publicDirType = if (forceDownloads) {
                    Environment.DIRECTORY_DOWNLOADS
                } else {
                    resolveLegacyDirectoryType(mime)
                }
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(publicDirType),
                    "VoUy"
                ).apply { mkdirs() }
                val outFile = createUniqueFile(dir, safeName)
                val os = FileOutputStream(outFile)
                ExportSession(
                    id = sessionId,
                    fileName = outFile.name,
                    mimeType = mime,
                    outputStream = os,
                    mediaUri = Uri.fromFile(outFile),
                    legacyFile = outFile,
                    isMediaStorePending = false,
                    locationLabel = "$publicDirType/VoUy"
                )
            }
        }.getOrNull()
    }

    private fun openAppPrivateSession(sessionId: String, safeName: String, mime: String): ExportSession? {
        return runCatching {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            val dir = File(base, "VoUy").apply { mkdirs() }
            val outFile = createUniqueFile(dir, safeName)
            val os = FileOutputStream(outFile)
            ExportSession(
                id = sessionId,
                fileName = outFile.name,
                mimeType = mime,
                outputStream = os,
                mediaUri = Uri.fromFile(outFile),
                legacyFile = outFile,
                isMediaStorePending = false,
                locationLabel = "Bộ nhớ riêng ứng dụng"
            )
        }.getOrNull()
    }

    private fun createUniqueFile(dir: File, desiredName: String): File {
        val safeDesired = VouySecurityPolicy.sanitizeFileNameSegment(
            desiredName,
            fallback = "vouy_file_${System.currentTimeMillis()}"
        )
        var candidate = File(dir, safeDesired)
        if (!VouySecurityPolicy.isChildInsideDirectory(dir, candidate)) {
            candidate = File(dir, "vouy_file_${System.currentTimeMillis()}")
        }
        if (!candidate.exists()) return candidate
        val stem = safeDesired.substringBeforeLast('.', safeDesired)
        val ext = safeDesired.substringAfterLast('.', "")
        var idx = 1
        while (candidate.exists() && idx < 500) {
            val nextName = if (ext.isNotEmpty()) "${stem}_($idx).$ext" else "${stem}_($idx)"
            val nextCandidate = File(dir, nextName)
            if (VouySecurityPolicy.isChildInsideDirectory(dir, nextCandidate)) {
                candidate = nextCandidate
            }
            idx++
        }
        return candidate
    }

    private fun resolveMediaStoreTarget(mime: String): Pair<Uri, String> = when {
        mime.startsWith("audio/") -> Pair(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            "${Environment.DIRECTORY_MUSIC}/VoUy"
        )
        mime.startsWith("video/") -> Pair(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            "${Environment.DIRECTORY_MOVIES}/VoUy"
        )
        mime.startsWith("image/") -> Pair(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            "${Environment.DIRECTORY_PICTURES}/VoUy"
        )
        else -> Pair(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            "${Environment.DIRECTORY_DOWNLOADS}/VoUy"
        )
    }

    private fun resolveLegacyDirectoryType(mime: String): String = when {
        mime.startsWith("audio/") -> Environment.DIRECTORY_MUSIC
        mime.startsWith("video/") -> Environment.DIRECTORY_MOVIES
        mime.startsWith("image/") -> Environment.DIRECTORY_PICTURES
        else -> Environment.DIRECTORY_DOWNLOADS
    }

    private fun notifyExportSuccess(fileName: String, mime: String, uri: Uri?, locationLabel: String) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val openIntent = uri?.takeIf { it.scheme == "content" }?.let {
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(it, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        val pi = openIntent?.let {
            PendingIntent.getActivity(
                context,
                fileName.hashCode(),
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val notif = NotificationCompat.Builder(context, VouyApplication.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_lotus_notif)
            .setContentTitle("Đã lưu vào $locationLabel")
            .setContentText(fileName)
            .setAutoCancel(true)
            .apply { if (pi != null) setContentIntent(pi) }
            .build()
        runCatching { nm.notify(fileName.hashCode(), notif) }
    }

    private fun normalizeMimeType(rawMime: String, fileName: String): String {
        val base = rawMime.substringBefore(';').trim().lowercase()
        val normalized = when (base) {
            "audio/mp3", "audio/x-mp3", "audio/mpeg3" -> "audio/mpeg"
            "audio/x-wav", "audio/wave" -> "audio/wav"
            "audio/x-m4a", "audio/m4a" -> "audio/mp4"
            "image/jpg" -> "image/jpeg"
            "application/x-zip-compressed" -> "application/zip"
            "", "application/octet-stream", "binary/octet-stream" -> ""
            else -> base
        }
        return normalized.ifBlank { guessMimeFromName(fileName) }
    }

    private fun sanitizeFileName(raw: String, mime: String): String {
        val fallback = "vouy_file_${System.currentTimeMillis()}"
        val base = VouySecurityPolicy.sanitizeFileNameSegment(raw, fallback = fallback).take(120)
        if (base.contains(".")) return base
        val ext = when {
            mime.contains("mpeg") || mime.contains("mp3") -> ".mp3"
            mime.contains("wav") -> ".wav"
            mime.contains("ogg") -> ".ogg"
            mime.contains("mp4") && mime.startsWith("audio/") -> ".m4a"
            mime.contains("mp4") -> ".mp4"
            mime.contains("webm") -> ".webm"
            mime.contains("png") -> ".png"
            mime.contains("jpeg") || mime.contains("jpg") -> ".jpg"
            mime.contains("webp") -> ".webp"
            mime.contains("pdf") -> ".pdf"
            mime.contains("zip") -> ".zip"
            mime.contains("subrip") || mime.contains("srt") -> ".srt"
            mime.startsWith("text/") -> ".txt"
            else -> ".bin"
        }
        return "$base$ext"
    }

    private fun guessMimeFromName(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "m4a", "aac" -> "audio/mp4"
        "ogg" -> "audio/ogg"
        "flac" -> "audio/flac"
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "mkv" -> "video/x-matroska"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "svg" -> "image/svg+xml"
        "pdf" -> "application/pdf"
        "zip" -> "application/zip"
        "srt", "vtt", "txt", "md", "json", "csv" -> "text/plain"
        else -> "application/octet-stream"
    }

    companion object {
        const val PREF_STUDIO_STORAGE_MODE = "studio_storage_mode"
        const val PREF_STUDIO_SAF_URI = "studio_saf_tree_uri"
        const val PREF_STUDIO_SAF_LABEL = "studio_saf_tree_label"

        const val MODE_PUBLIC_AUTO = "public_auto"
        const val MODE_PUBLIC_DOWNLOADS = "public_downloads"
        const val MODE_CUSTOM_SAF = "custom_saf"
        const val MODE_APP_PRIVATE = "app_private"
    }
}
