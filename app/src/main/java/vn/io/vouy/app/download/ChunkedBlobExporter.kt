package vn.io.vouy.app.download

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import androidx.core.app.NotificationCompat
import vn.io.vouy.app.R
import vn.io.vouy.app.VouyApplication
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Ghi file xuất ra từ các công cụ Media Studio (blob: URL) theo từng mảnh 512KB
 * trực tiếp vào MediaStore (Downloads/VoUy, Music/VoUy, Movies/VoUy, Pictures/VoUy).
 * Tuyệt đối tránh lỗi TransactionTooLargeException (>1MB Binder IPC) kể cả khi xuất video/MP3 > 100MB.
 */
class ChunkedBlobExporter(private val context: Context) {

    private data class ExportSession(
        val id: String,
        val fileName: String,
        val mimeType: String,
        val outputStream: OutputStream,
        val mediaUri: Uri?,
        val legacyFile: File?,
        var bytesWritten: Long = 0L
    )

    private val sessions = ConcurrentHashMap<String, ExportSession>()

    fun begin(rawFileName: String, rawMimeType: String): String? {
        val safeName = sanitizeFileName(rawFileName, rawMimeType)
        val mime = rawMimeType.ifBlank { guessMimeFromName(safeName) }
        val sessionId = UUID.randomUUID().toString()

        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val (collection, relPath) = resolveMediaStoreTarget(mime)
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(collection, cv) ?: return null
                val os = resolver.openOutputStream(uri) ?: run {
                    resolver.delete(uri, null, null)
                    return null
                }
                sessions[sessionId] = ExportSession(sessionId, safeName, mime, os, uri, null)
                sessionId
            } else {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "VoUy"
                ).apply { mkdirs() }
                val outFile = File(dir, safeName)
                val os = FileOutputStream(outFile)
                sessions[sessionId] = ExportSession(sessionId, safeName, mime, os, Uri.fromFile(outFile), outFile)
                sessionId
            }
        }.getOrNull()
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

    fun commit(sessionId: String): Pair<String, Uri?>? {
        val session = sessions.remove(sessionId) ?: return null
        return runCatching {
            session.outputStream.flush()
            session.outputStream.close()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && session.mediaUri != null) {
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                context.contentResolver.update(session.mediaUri, cv, null, null)
            }
            notifyExportSuccess(session.fileName, session.mimeType, session.mediaUri)
            Pair(session.fileName, session.mediaUri)
        }.getOrNull()
    }

    fun cancel(sessionId: String) {
        val session = sessions.remove(sessionId) ?: return
        runCatching { session.outputStream.close() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && session.mediaUri != null) {
            runCatching { context.contentResolver.delete(session.mediaUri, null, null) }
        } else {
            runCatching { session.legacyFile?.delete() }
        }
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

    private fun notifyExportSuccess(fileName: String, mime: String, uri: Uri?) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val openIntent = uri?.let {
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
            .setContentTitle("Đã lưu tệp Vô Úy")
            .setContentText(fileName)
            .setAutoCancel(true)
            .apply { if (pi != null) setContentIntent(pi) }
            .build()
        runCatching { nm.notify(fileName.hashCode(), notif) }
    }

    private fun sanitizeFileName(raw: String, mime: String): String {
        val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        val base = cleaned.ifEmpty { "vouy_file_${System.currentTimeMillis()}" }
        if (base.contains(".")) return base
        val ext = when {
            mime.contains("mpeg") || mime.contains("mp3") -> ".mp3"
            mime.contains("wav") -> ".wav"
            mime.contains("mp4") -> ".mp4"
            mime.contains("webm") -> ".webm"
            mime.contains("png") -> ".png"
            mime.contains("jpeg") || mime.contains("jpg") -> ".jpg"
            mime.contains("webp") -> ".webp"
            mime.contains("pdf") -> ".pdf"
            mime.contains("zip") -> ".zip"
            mime.contains("subrip") || mime.contains("srt") -> ".srt"
            else -> ".bin"
        }
        return "$base$ext"
    }

    private fun guessMimeFromName(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "m4a", "aac" -> "audio/mp4"
        "ogg" -> "audio/ogg"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "pdf" -> "application/pdf"
        "zip" -> "application/zip"
        "srt", "vtt", "txt" -> "text/plain"
        else -> "application/octet-stream"
    }
}
