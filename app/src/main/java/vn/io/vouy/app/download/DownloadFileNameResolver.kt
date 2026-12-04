package vn.io.vouy.app.download

import java.net.URI
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Trích xuất & chuẩn hóa tên tệp tải về chuẩn RFC 5987 / RFC 6266 (hỗ trợ đầy đủ tiếng Việt UTF-8),
 * khắc phục lỗi Android `URLUtil.guessFileName()` bỏ qua `filename*=UTF-8''...` khiến mọi tệp tải từ
 * các endpoint dạng `/api/jobs/<id>/file` bị biến thành `file.mp4`, `file-1.mp4`...
 */
object DownloadFileNameResolver {

    private val RFC5987_REGEX = Regex(
        """filename\*\s*=\s*(?:"([^"]+)"|'([^']+)'|([^;\s]+))""",
        RegexOption.IGNORE_CASE
    )
    private val QUOTED_FILENAME_REGEX = Regex(
        """(?<![a-zA-Z0-9_*])filename\s*=\s*"([^"]+)"""",
        RegexOption.IGNORE_CASE
    )
    private val UNQUOTED_FILENAME_REGEX = Regex(
        """(?<![a-zA-Z0-9_*])filename\s*=\s*([^;\r\n]+)""",
        RegexOption.IGNORE_CASE
    )
    private val GENERIC_STEMS = setOf(
        "file", "download", "downloadfile", "media", "raw", "stream", "blob", "index", "get", "attachment"
    )

    fun resolve(
        url: String,
        contentDisposition: String?,
        mimeType: String?,
        downloadAttrHint: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): String {
        val cleanMime = (mimeType ?: "").substringBefore(';').trim().lowercase(Locale.ROOT)
        val fromRfc5987 = extractRfc5987Filename(contentDisposition)
        val fromHint = cleanRawCandidate(downloadAttrHint)
        val fromPlainCd = extractPlainContentDispositionFilename(contentDisposition)
        val fromUrlQuery = extractFilenameFromQuery(url)
        val fromUrlPath = extractFilenameFromUrlPath(url)

        val candidates = listOfNotNull(
            fromRfc5987,
            fromHint,
            fromPlainCd,
            fromUrlQuery,
            fromUrlPath
        )

        // Ưu tiên tên thực tế có ý nghĩa (tránh các tên chung chung như file.mp4, download.bin)
        val best = candidates.firstOrNull { !isGenericName(it) }
            ?: candidates.firstOrNull()
            ?: buildFallbackName(cleanMime, nowMillis)

        return ensureSafeWithExtension(best, cleanMime, nowMillis)
    }

    internal fun extractRfc5987Filename(contentDisposition: String?): String? {
        if (contentDisposition.isNullOrBlank()) return null
        val match = RFC5987_REGEX.find(contentDisposition) ?: return null
        val raw = (match.groupValues[1].ifBlank {
            match.groupValues[2].ifBlank { match.groupValues[3] }
        }).trim()
        if (raw.isBlank()) return null

        // Định dạng chuẩn: UTF-8''Ten%20Video.mp4 hoặc utf-8'vi'Ten%20Video.mp4
        val parts = raw.split("'", limit = 3)
        val encoded = if (parts.size == 3) parts[2] else raw
        val charsetName = if (parts.size == 3 && parts[0].isNotBlank()) parts[0].trim() else "UTF-8"
        val decoded = percentDecode(encoded, charsetName)
        return cleanRawCandidate(decoded)
    }

    internal fun extractPlainContentDispositionFilename(contentDisposition: String?): String? {
        if (contentDisposition.isNullOrBlank()) return null
        val raw = QUOTED_FILENAME_REGEX.find(contentDisposition)?.groupValues?.getOrNull(1)
            ?: UNQUOTED_FILENAME_REGEX.find(contentDisposition)?.groupValues?.getOrNull(1)
            ?: return null
        val trimmed = raw.trim().trim('"', '\'')
        if (trimmed.isBlank()) return null
        // Một số server đặt percent-encoded trực tiếp trong filename="..."
        val decoded = if (trimmed.contains('%')) percentDecode(trimmed, "UTF-8") else trimmed
        return cleanRawCandidate(decoded)
    }

    private fun extractFilenameFromQuery(url: String): String? {
        if (url.isBlank() || url.startsWith("blob:") || url.startsWith("data:")) return null
        val query = runCatching { URI(url).rawQuery }.getOrNull() ?: return null
        val keys = setOf("filename", "file", "download", "name", "title")
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = pair.substring(0, eq).lowercase(Locale.ROOT)
            if (k in keys) {
                val v = percentDecode(pair.substring(eq + 1), "UTF-8")
                val cleaned = cleanRawCandidate(v)
                if (cleaned != null && !isGenericName(cleaned)) return cleaned
            }
        }
        return null
    }

    private fun extractFilenameFromUrlPath(url: String): String? {
        if (url.isBlank() || url.startsWith("blob:") || url.startsWith("data:")) return null
        val rawPath = runCatching { URI(url).rawPath }.getOrNull().orEmpty()
        val lastSeg = rawPath.substringAfterLast('/').trim()
        if (lastSeg.isBlank()) return null
        val decoded = percentDecode(lastSeg, "UTF-8")
        return cleanRawCandidate(decoded)
    }

    private fun percentDecode(input: String, charsetName: String): String {
        // Không chuyển dấu '+' thành khoảng trắng (khác với form-urlencoded; '+' hợp lệ trong tên tệp)
        val safePlus = input.replace("+", "%2B")
        return runCatching {
            URLDecoder.decode(safePlus, charsetName)
        }.getOrElse {
            runCatching { URLDecoder.decode(safePlus, "UTF-8") }.getOrDefault(input)
        }
    }

    private fun cleanRawCandidate(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        // Chỉ lấy tên tệp (bỏ đường dẫn nếu server trả về dạng path/to/file.mp4)
        val baseOnly = raw.substringAfterLast('/').substringAfterLast('\\')
        val sanitized = baseOnly
            .replace(Regex("[\\p{Cntrl}]"), "")
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimStart('.')
            .trim()
        return sanitized.ifBlank { null }
    }

    private fun isGenericName(name: String): Boolean {
        val stem = name.substringBeforeLast('.', name).trim().lowercase(Locale.ROOT)
        return stem.isBlank() || stem in GENERIC_STEMS
    }

    private fun buildFallbackName(mime: String, nowMillis: Long): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMillis))
        val prefix = when {
            mime.startsWith("video/") -> "VoUy_Video"
            mime.startsWith("audio/") -> "VoUy_Audio"
            mime.startsWith("image/") -> "VoUy_Image"
            mime.contains("pdf") -> "VoUy_PDF"
            else -> "VoUy_File"
        }
        val ext = extensionForMime(mime)
        return "${prefix}_$stamp$ext"
    }

    private fun ensureSafeWithExtension(name: String, mime: String, nowMillis: Long): String {
        val safeName = cleanRawCandidate(name) ?: return buildFallbackName(mime, nowMillis)
        val dotIdx = safeName.lastIndexOf('.')
        val hasValidExt = dotIdx > 0 && dotIdx < safeName.length - 1 && (safeName.length - dotIdx - 1) in 1..6 &&
            safeName.substring(dotIdx + 1).all { it.isLetterOrDigit() }

        val ext: String
        val stem: String
        if (hasValidExt) {
            stem = safeName.substring(0, dotIdx).trim()
            ext = safeName.substring(dotIdx)
        } else {
            stem = safeName
            ext = extensionForMime(mime)
        }

        val finalStem = if (stem.isBlank() || stem.lowercase(Locale.ROOT) in GENERIC_STEMS) {
            buildFallbackName(mime, nowMillis).substringBeforeLast('.')
        } else {
            stem
        }

        // Giới hạn tối đa 120 ký tự để tránh lỗi hệ thống tệp Android nhưng luôn giữ nguyên phần đuôi mở rộng
        val maxStemLen = (120 - ext.length).coerceAtLeast(16)
        val boundedStem = if (finalStem.length > maxStemLen) {
            finalStem.substring(0, maxStemLen).trimEnd(' ', '.', '_', '-')
        } else {
            finalStem
        }.ifBlank { "VoUy_$nowMillis" }

        return "$boundedStem$ext"
    }

    private fun extensionForMime(mime: String): String = when {
        mime.contains("mpeg") || mime.contains("mp3") -> ".mp3"
        mime.contains("wav") -> ".wav"
        mime.contains("ogg") || mime.contains("opus") -> ".ogg"
        mime.contains("flac") -> ".flac"
        mime.contains("mp4") && mime.startsWith("audio/") -> ".m4a"
        mime.contains("mp4") -> ".mp4"
        mime.contains("webm") -> ".webm"
        mime.contains("matroska") || mime.contains("mkv") -> ".mkv"
        mime.contains("quicktime") -> ".mov"
        mime.contains("png") -> ".png"
        mime.contains("jpeg") || mime.contains("jpg") -> ".jpg"
        mime.contains("webp") -> ".webp"
        mime.contains("gif") -> ".gif"
        mime.contains("pdf") -> ".pdf"
        mime.contains("zip") -> ".zip"
        mime.contains("subrip") || mime.contains("srt") -> ".srt"
        mime.startsWith("text/") -> ".txt"
        else -> ".bin"
    }
}
