package vn.io.vouy.app.webview

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import vn.io.vouy.app.R
import vn.io.vouy.app.data.OfflineSnapshotStore
import vn.io.vouy.app.security.VouySecurityPolicy

class VouyWebViewClient(
    private val context: Context,
    private val offlineInterceptor: OfflineMirrorInterceptor,
    private val snapshotStore: OfflineSnapshotStore,
    private val onPageLoadingChanged: (Boolean) -> Unit,
    private val onFirstVisualCommit: () -> Unit,
    private val onPageFinishedCallback: (WebView, String) -> Unit,
    private val onCmsAudioDownloadRequested: (recordId: String, audioUrl: String) -> Unit,
    private val onRenderProcessCrashed: () -> Unit,
    private val onAuthUrlIntercepted: (target: String, uri: Uri) -> Boolean = { _, _ -> false }
) : WebViewClient() {

    private var offlineFallbackServedForCurrentLoad = false

    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
        if (request == null) return null
        return offlineInterceptor.intercept(request) ?: super.shouldInterceptRequest(view, request)
    }

    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        val uri = request?.url ?: return false
        return handleUrlNavigation(uri)
    }

    fun handleUrlNavigation(uri: Uri): Boolean {
        val scheme = (uri.scheme ?: "").lowercase()
        val host = (uri.host ?: "").lowercase()
        val path = uri.path ?: ""

        // 1. Giữ nguyên about:blank (iframe/popup xem trước), kiểm soát chặt các scheme ngoài http/https
        if (uri.toString().equals("about:blank", ignoreCase = true)) {
            return false
        }
        if (scheme != "http" && scheme != "https") {
            return when (VouySecurityPolicy.classifyExternalScheme(scheme)) {
                VouySecurityPolicy.ExternalSchemeAction.ALLOW_VIEW_INTENT -> {
                    openSystemIntent(uri)
                    true
                }
                VouySecurityPolicy.ExternalSchemeAction.PARSE_INTENT_SCHEME -> {
                    openSafeIntentScheme(uri)
                    true
                }
                VouySecurityPolicy.ExternalSchemeAction.BLOCK -> true
            }
        }

        // 2. A5: Bắt MỌI đường dẫn tải Pháp Thoại từ cms.vouy.io.vn (kể cả ?download=1 từ Radio target="_blank")
        extractCmsAudioRecordId(uri)?.let { recordId ->
            val cleanUrl = uri.buildUpon().clearQuery().build().toString()
            onCmsAudioDownloadRequested(recordId, cleanUrl)
            return true
        }

        // 3. Firebase Google Auth -> định tuyến qua cơ chế Hybrid 2 tầng (Credential Manager Native + Custom Tabs Deep Link)
        if (host == "vouy.io.vn" && path.startsWith("/auth.html")) {
            if (onAuthUrlIntercepted("vouy", uri)) return true
            openCustomTab(uri)
            return true
        }
        if (host == "maydem-3b669.firebaseapp.com" && path.startsWith("/__/auth/")) {
            if (onAuthUrlIntercepted("niemkinh", uri)) return true
            openCustomTab(uri)
            return true
        }
        if (host == "gemini-key-manager.firebaseapp.com" && path.startsWith("/__/auth/")) {
            if (onAuthUrlIntercepted("vouy", uri)) return true
            openCustomTab(uri)
            return true
        }
        if (host == "accounts.google.com" || host.endsWith(".firebaseapp.com")) {
            openCustomTab(uri)
            return true
        }

        // 4. Hệ sinh thái *.vouy.io.vn -> mở bên trong WebView
        if (VouySecurityPolicy.isTrustedVouyHost(host)) {
            return false
        }

        // 5. Mạng xã hội -> ưu tiên app gốc (so khớp hậu tố tên miền chính xác, tránh domain giả dạng)
        if (VouySecurityPolicy.isSocialExternalHost(host)) {
            if (openSystemIntent(uri)) return true
        }

        // 6. Link ngoài -> Chrome Custom Tabs
        openCustomTab(uri)
        return true
    }

    fun openCustomTab(uri: Uri) {
        runCatching {
            val toolbarColor = ContextCompat.getColor(context, R.color.vouy_clay)
            val colorScheme = CustomTabColorSchemeParams.Builder()
                .setToolbarColor(toolbarColor)
                .build()
            val intent = CustomTabsIntent.Builder()
                .setDefaultColorSchemeParams(colorScheme)
                .setShowTitle(true)
                .build()
            intent.launchUrl(context, uri)
        }.onFailure {
            openSystemIntent(uri)
        }
    }

    private fun openSystemIntent(uri: Uri): Boolean {
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    /**
     * Xử lý an toàn liên kết `intent://` theo chuẩn bảo mật Android:
     * chỉ cho phép ACTION_VIEW + CATEGORY_BROWSABLE, xóa component/selector để chống gọi component nội bộ.
     */
    private fun openSafeIntentScheme(uri: Uri): Boolean {
        return runCatching {
            val parsed = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
            val action = parsed.action
            if (action != null && action != Intent.ACTION_VIEW) {
                return@runCatching false
            }
            parsed.action = Intent.ACTION_VIEW
            parsed.addCategory(Intent.CATEGORY_BROWSABLE)
            parsed.component = null
            parsed.selector = null
            parsed.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            val dataScheme = parsed.data?.scheme?.lowercase()
            if (dataScheme != null && dataScheme != "http" && dataScheme != "https" &&
                VouySecurityPolicy.classifyExternalScheme(dataScheme) != VouySecurityPolicy.ExternalSchemeAction.ALLOW_VIEW_INTENT
            ) {
                return@runCatching false
            }

            try {
                context.startActivity(parsed)
                true
            } catch (_: Exception) {
                val fallbackUrl = parsed.getStringExtra("browser_fallback_url")?.trim().orEmpty()
                if (fallbackUrl.startsWith("https://", ignoreCase = true)) {
                    openCustomTab(Uri.parse(fallbackUrl))
                    true
                } else {
                    false
                }
            }
        }.getOrDefault(false)
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        offlineFallbackServedForCurrentLoad = false
        onPageLoadingChanged(true)
    }

    override fun onPageCommitVisible(view: WebView?, url: String?) {
        super.onPageCommitVisible(view, url)
        onFirstVisualCommit()
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        super.onPageFinished(view, url)
        onPageLoadingChanged(false)
        onFirstVisualCommit()
        CookieManager.getInstance().flush()
        if (view != null && url != null) {
            onPageFinishedCallback(view, url)
        }
    }

    // B8: Mạng yếu / Captive Portal / DNS lỗi -> tự động nạp Trang Chủ Offline mượt mà, KHÔNG hiện "Webpage not available"
    override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
        super.onReceivedError(view, request, error)
        if (request?.isForMainFrame == true) {
            onPageLoadingChanged(false)
            onFirstVisualCommit()
            serveOfflineHomeFallbackIfEligible(view, request.url)
        }
    }

    override fun onReceivedHttpError(
        view: WebView?,
        request: WebResourceRequest?,
        errorResponse: WebResourceResponse?
    ) {
        super.onReceivedHttpError(view, request, errorResponse)
        if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 200) >= 500) {
            serveOfflineHomeFallbackIfEligible(view, request.url)
        }
    }

    private fun serveOfflineHomeFallbackIfEligible(view: WebView?, uri: Uri?) {
        if (view == null || offlineFallbackServedForCurrentLoad) return
        val host = uri?.host?.lowercase().orEmpty()
        val path = uri?.path ?: "/"
        if (path != "/" && path != "/index.html") return

        val html: String?
        val baseUrl: String
        when (host) {
            "vouy.io.vn" -> {
                html = snapshotStore.readIndexHtmlString()
                baseUrl = "https://vouy.io.vn/"
            }
            "lich.vouy.io.vn" -> {
                html = snapshotStore.readRelativeHtmlString("lich/index.html")
                baseUrl = "https://lich.vouy.io.vn/"
            }
            "niemkinh.vouy.io.vn" -> {
                html = snapshotStore.readRelativeHtmlString("niemkinh/index.html")
                baseUrl = "https://niemkinh.vouy.io.vn/"
            }
            "k.vouy.io.vn" -> {
                html = snapshotStore.readRelativeHtmlString("kinhvan/index.html")
                baseUrl = "https://k.vouy.io.vn/"
            }
            else -> {
                html = null
                baseUrl = ""
            }
        }
        if (html != null && baseUrl.isNotEmpty()) {
            offlineFallbackServedForCurrentLoad = true
            view.loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", baseUrl)
        }
    }

    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
        onRenderProcessCrashed()
        return true
    }

    companion object {
        private val CMS_PLAYLIST_FILE_REGEX = Regex("^/api/files/playlist/([^/]+)/([^/]+)$")

        fun extractCmsAudioRecordId(uri: Uri): String? {
            val host = uri.host?.lowercase() ?: return null
            if (host != "cms.vouy.io.vn") return null
            val path = uri.path ?: return null
            val match = CMS_PLAYLIST_FILE_REGEX.find(path) ?: return null
            val recordId = match.groupValues[1]
            val fileName = match.groupValues[2].lowercase()
            val isDownloadParam = uri.getQueryParameter("download") == "1"
            val isAudioExt = fileName.endsWith(".mp3") || fileName.endsWith(".m4a") ||
                fileName.endsWith(".aac") || fileName.endsWith(".ogg") || fileName.endsWith(".wav")
            return if (isDownloadParam || isAudioExt) recordId else null
        }
    }
}
