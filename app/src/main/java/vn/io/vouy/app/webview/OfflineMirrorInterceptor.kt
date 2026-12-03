package vn.io.vouy.app.webview

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import vn.io.vouy.app.data.OfflineSnapshotStore
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * Bộ đánh chặn thông minh đảm bảo:
 *  1. index.html luôn mở được kể cả khi mất mạng hoàn toàn (không bao giờ màn hình trắng hay vỡ CSS/Icon).
 *  2. Các thư viện giao diện lõi (Tailwind, FontAwesome, Lunar.js) luôn có bản dự phòng 0ms trong APK.
 *  3. Các trang công cụ bảo mật (protect-tools.js) KHÔNG được lưu trong APK -> giữ nguyên bảo mật 4 lớp.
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

        // 1. Luôn phục vụ bản nội bộ siêu nhanh cho thư viện tĩnh CDN khi mất mạng (hoặc cho Lunar/FontAwesome)
        val cdnResponse = resolveCdnMirror(host, path, online)
        if (cdnResponse != null) return cdnResponse

        // 2. android-bridge.js: luôn ưu tiên bản cục bộ đã đồng bộ mới nhất để cầu nối không bao giờ lỗi
        if (host == "vouy.io.vn" && path == "/android-bridge.js") {
            val stream = snapshotStore.openAsset("android-bridge.js") ?: snapshotStore.openSnapshotOrAsset("android-bridge.js")
            if (stream != null) {
                return buildResponse("application/javascript", stream)
            }
        }

        // 3. Khi ĐANG CÓ MẠNG -> cho tải trực tiếp từ server vouy.io.vn (giữ nguyên bảo mật & dữ liệu thời gian thực)
        if (online) {
            if (host == "vouy.io.vn" && (path == "/" || path == "/index.html")) {
                snapshotStore.refreshHomeSnapshotsInBackground()
            }
            return null
        }

        // 4. Khi MẤT MẠNG -> phục vụ đầy đủ giao diện index.html & tài nguyên tĩnh từ Snapshot / APK Bundle
        if (host == "vouy.io.vn") {
            val mappedFile = when (path) {
                "/", "/index.html" -> "index.html"
                "/vouy-theme.css" -> "vouy-theme.css"
                "/vouy-theme.js" -> "vouy-theme.js"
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
            // Chặn request GTM/Analytics/API khi offline bằng phản hồi rỗng gọn nhẹ
            if (path.startsWith("/.netlify/") || path.startsWith("/api/")) {
                return null
            }
        }

        // 5. Khi mất mạng mà iframe gọi các trang ngoài (Fonts/GTM/Firebase) -> trả rỗng tránh treo loading
        if (host.contains("googletagmanager.com") || host.contains("fonts.googleapis.com") || host.contains("fonts.gstatic.com")) {
            val mime = if (host.contains("googleapis")) "text/css" else "application/javascript"
            return buildResponse(mime, ByteArrayInputStream(ByteArray(0)))
        }

        // 6. Nếu mở iframe 1 subdomain trực tuyến khi đang mất mạng -> hiển thị thẻ thông báo gọn đẹp chuẩn Vô Úy
        if (request.isForMainFrame && host.endsWith(".vouy.io.vn")) {
            return buildResponse("text/html", ByteArrayInputStream(buildOfflineSubpageHtml(uri).toByteArray(Charsets.UTF_8)))
        }

        return null
    }

    private fun resolveCdnMirror(host: String, path: String, online: Boolean): WebResourceResponse? {
        // Tailwind CDN -> khi offline phục vụ bản cục bộ 0ms
        if (host == "cdn.tailwindcss.com" && !online) {
            val stream = snapshotStore.openAsset("cdn/tailwindcss.js") ?: return null
            return buildResponse("application/javascript", stream, cors = true)
        }
        // Lunar.js -> phục vụ cục bộ luôn để tính Lịch Âm tức thì (0ms, kể cả online hay offline)
        if (host == "unpkg.com" && path.contains("lunar")) {
            val stream = snapshotStore.openAsset("cdn/lunar.js") ?: return null
            return buildResponse("application/javascript", stream, cors = true)
        }
        // FontAwesome CSS & Webfonts -> khi offline (hoặc tải nhanh) dùng bản trong APK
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
        return null
    }

    private fun buildResponse(mime: String, stream: InputStream, cors: Boolean = false): WebResourceResponse {
        val encoding = if (mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json") || mime.contains("svg")) "UTF-8" else null
        val headers = mutableMapOf<String, String>()
        if (cors) {
            headers["Access-Control-Allow-Origin"] = "*"
        }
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
                <p>Mục <b>${uri.host ?: "trực tuyến"}</b> cần kết nối Internet. Bạn vẫn có thể xem Trang Chủ, Lịch Âm và nghe kho Pháp Thoại đã tải về.</p>
                <div class="actions">
                    <button class="primary" onclick="window.VouyNative && window.VouyNative.openDownloadsTab()">Mở Pháp Thoại Đã Tải Về</button>
                    <button class="secondary" onclick="location.reload()">Thử tải lại</button>
                </div>
            </div>
        </body>
        </html>
    """.trimIndent()
}
