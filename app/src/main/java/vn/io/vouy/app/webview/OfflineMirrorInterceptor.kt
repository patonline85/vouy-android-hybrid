package vn.io.vouy.app.webview

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import vn.io.vouy.app.data.OfflineSnapshotStore
import vn.io.vouy.app.security.VouySecurityPolicy
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.text.Normalizer

/**
 * Bộ đánh chặn thông minh (v2.1):
 *  - Khi Online: tải live từ máy chủ & tự cập nhật snapshot nền cho Trang Chủ + 3 ứng dụng Tu Học
 *    (Lịch Âm, Niệm Kinh, Kinh Văn + các bài kinh kv-html).
 *  - Khi Offline: phục vụ trọn bộ Trang Chủ & 3 ứng dụng Tu Học cùng thư viện CDN (Tailwind, FontAwesome,
 *    Lunar.js, Firebase SDK v11.6.1, dữ liệu lịch LPĐSHV) từ Snapshot -> APK Bundle (0ms).
 */
class OfflineMirrorInterceptor(
    private val context: Context,
    private val snapshotStore: OfflineSnapshotStore
) {

    fun isNetworkAvailable(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        if (!request.method.equals("GET", ignoreCase = true)) return null
        val uri = request.url ?: return null
        val host = (uri.host ?: "").lowercase()
        val path = uri.path ?: "/"
        val online = isNetworkAvailable()

        // 1. Thư viện CDN tĩnh (Lunar.js, FontAwesome luôn 0ms; Tailwind, Firebase SDK & Gist phục vụ cục bộ khi offline)
        val cdnResponse = resolveCdnMirror(host, path, online)
        if (cdnResponse != null) return cdnResponse

        // 2. Khi ONLINE -> để WebView tải bản mới nhất từ server & đồng bộ nền cho kho Offline
        if (online) {
            if (host == "vouy.io.vn" && (path == "/" || path == "/index.html")) {
                snapshotStore.refreshHomeSnapshotsInBackground()
            } else if (host in PRACTICE_HOSTS && (path == "/" || path == "/index.html")) {
                snapshotStore.refreshPracticeSubappsInBackground()
            }
            return null
        }

        // 3. Khi OFFLINE -> phục vụ đầy đủ Trang Chủ từ Snapshot / APK Bundle
        if (host == "vouy.io.vn") {
            if (path == "/zen-visualizer.js") {
                return buildResponse("application/javascript", ByteArrayInputStream(ByteArray(0)))
            }
            val mappedFile = when (path) {
                "/", "/index.html" -> "index.html"
                "/vouy-theme.css" -> "vouy-theme.css"
                "/vouy-theme.js" -> "vouy-theme.js"
                "/android-bridge.js" -> "android-bridge.js"
                "/manifest.json" -> "manifest.json"
                "/logo.png" -> "logo.png"
                "/facebook.svg" -> "facebook.svg"
                "/tiktok.svg" -> "tiktok.svg"
                "/youtube.svg" -> "youtube.svg"
                else -> null
            }
            if (mappedFile != null) {
                val stream = snapshotStore.openSnapshotOrAsset(mappedFile)
                if (stream != null) {
                    return buildResponse(guessMime(mappedFile), stream)
                }
            }
            if (path.startsWith("/.netlify/") || path.startsWith("/api/")) {
                return null
            }
        }

        // 4. Khi OFFLINE -> phục vụ đầy đủ 3 ứng dụng Tu Học (Lịch Âm, Niệm Kinh, Kinh Văn)
        val practiceResponse = resolveOfflinePracticeSubapp(host, path)
        if (practiceResponse != null) return practiceResponse

        // 5. Khi OFFLINE -> bỏ qua script thống kê / Google Fonts ngoài để không kẹt tải trang
        if (host.contains("googletagmanager.com") ||
            host.contains("cloudflareinsights.com") ||
            host.contains("fonts.googleapis.com") ||
            host.contains("fonts.gstatic.com")
        ) {
            val mime = if (host.contains("fonts.googleapis")) "text/css" else "application/javascript"
            return buildResponse(mime, ByteArrayInputStream(ByteArray(0)))
        }

        if (request.isForMainFrame && host.endsWith(".vouy.io.vn")) {
            return buildResponse("text/html", ByteArrayInputStream(buildOfflineSubpageHtml(uri).toByteArray(Charsets.UTF_8)))
        }

        return null
    }

    private fun resolveOfflinePracticeSubapp(host: String, path: String): WebResourceResponse? {
        return when (host) {
            "lich.vouy.io.vn" -> when (path) {
                "/", "/index.html" -> snapshotStore.openRelativeSnapshotOrAsset("lich/index.html")
                    ?.let { buildResponse("text/html", it) }
                "/logo.png" -> (snapshotStore.openRelativeSnapshotOrAsset("lich/logo.png")
                    ?: snapshotStore.openSnapshotOrAsset("logo.png"))
                    ?.let { buildResponse("image/png", it) }
                else -> null
            }
            "niemkinh.vouy.io.vn" -> when (path) {
                "/", "/index.html" -> snapshotStore.openRelativeSnapshotOrAsset("niemkinh/index.html")
                    ?.let { buildResponse("text/html", it) }
                "/logo.png" -> snapshotStore.openSnapshotOrAsset("logo.png")
                    ?.let { buildResponse("image/png", it) }
                else -> null
            }
            "k.vouy.io.vn" -> when {
                path == "/" || path == "/index.html" -> snapshotStore.openRelativeSnapshotOrAsset("kinhvan/index.html")
                    ?.let { buildResponse("text/html", it) }
                path == "/logo.png" -> snapshotStore.openSnapshotOrAsset("logo.png")
                    ?.let { buildResponse("image/png", it) }
                path.startsWith("/kv-html/") -> {
                    val decodedSubPath = Normalizer.normalize(
                        Uri.decode(path).removePrefix("/"),
                        Normalizer.Form.NFC
                    )
                    snapshotStore.openRelativeSnapshotOrAsset("kinhvan/$decodedSubPath")
                        ?.let { buildResponse("text/html", it) }
                }
                else -> null
            }
            else -> null
        }
    }

    private fun resolveCdnMirror(host: String, path: String, online: Boolean): WebResourceResponse? {
        if (host == "cdn.tailwindcss.com" && !online) {
            val stream = snapshotStore.openAsset("cdn/tailwindcss.js") ?: return null
            return buildResponse("application/javascript", stream, cors = true)
        }
        if (host == "unpkg.com" && path.contains("lunar")) {
            val stream = snapshotStore.openAsset("cdn/lunar.js") ?: return null
            return buildResponse("application/javascript", stream, cors = true)
        }
        if (host == "cdnjs.cloudflare.com" && path.contains("font-awesome")) {
            val localRel = when {
                path.endsWith("all.min.css") -> "cdn/fontawesome/css/all.min.css"
                path.endsWith("fa-solid-900.woff2") -> "cdn/fontawesome/webfonts/fa-solid-900.woff2"
                path.endsWith("fa-regular-400.woff2") -> "cdn/fontawesome/webfonts/fa-regular-400.woff2"
                path.endsWith("fa-brands-400.woff2") -> "cdn/fontawesome/webfonts/fa-brands-400.woff2"
                else -> null
            }
            if (localRel != null) {
                val stream = snapshotStore.openAsset(localRel) ?: return null
                return buildResponse(guessMime(localRel), stream, cors = true)
            }
        }
        if (host == "www.gstatic.com" && !online && path.startsWith("/firebasejs/11.6.1/")) {
            val localRel = when (path.substringAfterLast('/')) {
                "firebase-app.js" -> "cdn/firebase/firebase-app.js"
                "firebase-auth.js" -> "cdn/firebase/firebase-auth.js"
                "firebase-firestore.js" -> "cdn/firebase/firebase-firestore.js"
                else -> null
            }
            if (localRel != null) {
                val stream = snapshotStore.openAsset(localRel) ?: return null
                return buildResponse("application/javascript", stream, cors = true)
            }
        }
        if (host == "gist.githubusercontent.com" && !online && path.endsWith("/2026.txt")) {
            val raw = snapshotStore.readLunarCalendarRaw()
            if (raw.length > 30) {
                return buildResponse("text/plain", ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8)), cors = true)
            }
        }
        if (host == "placehold.co" && !online) {
            val stream = snapshotStore.openSnapshotOrAsset("logo.png") ?: return null
            return buildResponse("image/png", stream, cors = true)
        }
        return null
    }

    private fun buildResponse(mime: String, stream: InputStream, cors: Boolean = false): WebResourceResponse {
        val encoding = if (mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json") || mime.contains("svg")) "UTF-8" else null
        val headers = mutableMapOf<String, String>()
        if (cors) headers["Access-Control-Allow-Origin"] = "*"
        return WebResourceResponse(mime, encoding, 200, "OK", headers, stream)
    }

    private fun guessMime(name: String): String = when {
        name.endsWith(".html") -> "text/html"
        name.endsWith(".css") -> "text/css"
        name.endsWith(".js") -> "application/javascript"
        name.endsWith(".json") -> "application/json"
        name.endsWith(".png") -> "image/png"
        name.endsWith(".svg") -> "image/svg+xml"
        name.endsWith(".woff2") -> "font/woff2"
        else -> "application/octet-stream"
    }

    private fun buildOfflineSubpageHtml(uri: Uri): String = """
        <!DOCTYPE html>
        <html lang="vi">
        <head>
            <meta charset="UTF-8">
            <meta name="viewport" content="width=device-width, initial-scale=1.0">
            <style>
                body { margin:0; font-family:system-ui,-apple-system,sans-serif; background:#F9F7F2; color:#5D2E2E; display:flex; align-items:center; justify-content:center; min-height:100vh; padding:24px; box-sizing:border-box; }
                @media (prefers-color-scheme: dark) {
                    body { background:#1E1919; color:#E8DCC4; }
                    .card { background:#2A2424 !important; border-color:rgba(232,220,196,.18) !important; }
                }
                .card { background:#fff; border:1px solid rgba(140,74,74,.2); border-radius:24px; padding:28px 22px; max-width:360px; text-align:center; box-shadow:0 12px 28px rgba(93,46,46,.12); }
                h2 { margin:0 0 8px; font-size:19px; }
                p { margin:0 0 20px; font-size:13.5px; opacity:.78; line-height:1.55; }
                .actions { display:flex; flex-direction:column; gap:10px; }
                button { border:none; border-radius:14px; padding:12px 18px; font-weight:700; font-size:13.5px; cursor:pointer; }
                .primary { background:#8C4A4A; color:#fff; }
                .secondary { background:rgba(140,74,74,.12); color:#8C4A4A; }
            </style>
        </head>
        <body>
            <div class="card">
                <h2>Đang ở chế độ ngoại tuyến</h2>
                <p>Mục <b>${VouySecurityPolicy.escapeHtml(uri.host ?: "trực tuyến")}</b> cần kết nối Internet. Bạn vẫn có thể sử dụng Trang Chủ, mục Tu Học (Niệm Kinh, Lịch Âm, Kinh Văn) và nghe kho Pháp Thoại đã tải về.</p>
                <div class="actions">
                    <button class="primary" onclick="window.VouyNative && window.VouyNative.openDownloadsTab()">Mở Pháp Thoại Đã Tải Về</button>
                    <button class="secondary" onclick="location.reload()">Thử tải lại</button>
                </div>
            </div>
        </body>
        </html>
    """.trimIndent()

    companion object {
        private val PRACTICE_HOSTS = setOf(
            "lich.vouy.io.vn",
            "niemkinh.vouy.io.vn",
            "k.vouy.io.vn"
        )
    }
}
