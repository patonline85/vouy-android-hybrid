package vn.io.vouy.app.security

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

/**
 * Chính sách bảo mật dùng chung (pure Kotlin/JVM — kiểm thử trực tiếp bằng JUnit):
 *  - Kiểm tra URL HTTPS tin cậy của hệ sinh thái vouy.io.vn và nguồn cập nhật APK.
 *  - Chống Path Traversal cho tên tệp tải về / snapshot cục bộ.
 *  - Phân loại URI scheme ngoài và hậu tố tên miền mạng xã hội an toàn.
 */
object VouySecurityPolicy {

    enum class ExternalSchemeAction {
        ALLOW_VIEW_INTENT,
        PARSE_INTENT_SCHEME,
        BLOCK
    }

    private val TRUSTED_UPDATE_HOSTS = setOf(
        "dl.vouy.io.vn",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )

    private val ALLOWED_AUTH_TARGETS = setOf("vouy", "niemkinh")

    private val SOCIAL_EXTERNAL_DOMAINS = setOf(
        "facebook.com",
        "fb.com",
        "tiktok.com",
        "youtube.com",
        "youtu.be",
        "zalo.me",
        "t.me"
    )

    private val ALLOWED_EXTERNAL_SCHEMES = setOf(
        "tel",
        "mailto",
        "sms",
        "smsto",
        "geo",
        "market",
        "tg",
        "fb",
        "zalo",
        "vnd.youtube",
        "tiktok",
        "snssdk1180",
        "snssdk1233"
    )

    fun isHostOrSubdomain(host: String?, domain: String): Boolean {
        val h = host?.trim()?.lowercase().orEmpty()
        val d = domain.trim().lowercase()
        if (h.isBlank() || d.isBlank()) return false
        return h == d || h.endsWith(".$d")
    }

    fun isTrustedVouyHost(host: String?): Boolean = isHostOrSubdomain(host, "vouy.io.vn")

    fun isTrustedVouyHttpsUrl(rawUrl: String?): Boolean {
        val parsed = rawUrl?.trim()?.toHttpUrlOrNull() ?: return false
        if (!parsed.isHttps) return false
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
        return isTrustedVouyHost(parsed.host)
    }

    fun isTrustedUpdateApkUrl(rawUrl: String?): Boolean {
        val parsed = rawUrl?.trim()?.toHttpUrlOrNull() ?: return false
        if (!parsed.isHttps) return false
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
        return parsed.host.lowercase() in TRUSTED_UPDATE_HOSTS
    }

    fun sanitizeAuthTarget(rawTarget: String?): String {
        val clean = rawTarget?.trim()?.lowercase().orEmpty()
        return if (clean in ALLOWED_AUTH_TARGETS) clean else "vouy"
    }

    fun isSocialExternalHost(host: String?): Boolean {
        val h = host?.trim()?.lowercase().orEmpty()
        if (h.isBlank()) return false
        return SOCIAL_EXTERNAL_DOMAINS.any { isHostOrSubdomain(h, it) }
    }

    fun classifyExternalScheme(rawScheme: String?): ExternalSchemeAction {
        val scheme = rawScheme?.trim()?.lowercase().orEmpty()
        return when {
            scheme.isBlank() -> ExternalSchemeAction.BLOCK
            scheme == "intent" -> ExternalSchemeAction.PARSE_INTENT_SCHEME
            scheme in ALLOWED_EXTERNAL_SCHEMES -> ExternalSchemeAction.ALLOW_VIEW_INTENT
            else -> ExternalSchemeAction.BLOCK
        }
    }

    fun shouldAttachVouyCookies(rawUrl: String?): Boolean = isTrustedVouyHttpsUrl(rawUrl)

    /**
     * Làm sạch tên tệp (không bao gồm đường dẫn): chặn '/', '\', ký tự điều khiển, ký tự cấm,
     * dấu '.' dẫn đầu và các tên đặc biệt '.' / '..' để chống Path Traversal.
     */
    fun sanitizeFileNameSegment(raw: String, fallback: String): String {
        val leaf = raw
            .replace('\\', '/')
            .substringAfterLast('/')
            .replace(Regex("[\\u0000-\\u001F\\u007F]"), "")
            .replace(Regex("[/:*?\"<>|]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimStart('.')
            .trim()

        if (leaf.isBlank() || leaf == "." || leaf == "..") {
            return fallback
        }
        return leaf
    }

    fun isSafeSnapshotFileName(fileName: String): Boolean {
        if (fileName.isBlank()) return false
        if (fileName.contains('/') || fileName.contains('\\') || fileName.contains("..")) return false
        if (fileName.startsWith('.')) return false
        return !fileName.any { it.code < 0x20 || it.code == 0x7F }
    }

    /**
     * Kiểm tra đường dẫn tương đối nhiều cấp trong kho snapshot/bundle offline (ví dụ "lich/index.html",
     * "kinhvan/kv-html/chú đại bi.html"): cấm tuyệt đối '/', '\' đầu/cuối, '..', segment rỗng hoặc ẩn.
     */
    fun isSafeSnapshotRelativePath(rawPath: String): Boolean {
        if (rawPath.isBlank()) return false
        if (rawPath.startsWith('/') || rawPath.endsWith('/') || rawPath.contains('\\')) return false
        if (rawPath.any { it.code < 0x20 || it.code == 0x7F }) return false
        val segments = rawPath.split('/')
        if (segments.any { it.isBlank() || it == "." || it == ".." || it.startsWith('.') }) return false
        return true
    }

    fun isExpectedSnapshotContentType(fileName: String, rawContentType: String?): Boolean {
        val mime = rawContentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (mime.isBlank()) return false
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".html") -> mime == "text/html"
            lower.endsWith(".css") -> mime == "text/css"
            lower.endsWith(".js") -> mime.contains("javascript") || mime.contains("ecmascript")
            lower.endsWith(".txt") -> mime.startsWith("text/plain") || !mime.startsWith("text/html")
            else -> !mime.startsWith("text/html")
        }
    }

    fun isChildInsideDirectory(parentDir: File, childFile: File): Boolean {
        return runCatching {
            val parentPath = parentDir.canonicalFile.path
            val childPath = childFile.canonicalFile.path
            val prefix = if (parentPath.endsWith(File.separator)) parentPath else parentPath + File.separator
            childPath.startsWith(prefix)
        }.getOrDefault(false)
    }

    fun escapeHtml(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }
}
