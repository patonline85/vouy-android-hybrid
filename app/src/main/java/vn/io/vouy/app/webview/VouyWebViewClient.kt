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

class VouyWebViewClient(
    private val context: Context,
    private val offlineInterceptor: OfflineMirrorInterceptor,
    private val onPageLoadingChanged: (Boolean) -> Unit,
    private val onPageFinishedCallback: (WebView, String) -> Unit,
    private val onRenderProcessCrashed: () -> Unit
) : WebViewClient() {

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

        // 1. tel:, mailto:, intent:, sms: -> mở ứng dụng hệ thống
        if (scheme != "http" && scheme != "https") {
            return openSystemIntent(uri)
        }

        // 2. Trang đăng nhập Firebase Google Auth -> bắt buộc mở Chrome Custom Tabs (tránh lỗi disallowed_useragent)
        if (host == "vouy.io.vn" && path.startsWith("/auth.html")) {
            openCustomTab(uri)
            return true
        }
        if (host == "accounts.google.com" || host.endsWith(".firebaseapp.com")) {
            openCustomTab(uri)
            return true
        }

        // 3. Toàn bộ hệ sinh thái *.vouy.io.vn -> mở bên trong WebView
        if (host == "vouy.io.vn" || host.endsWith(".vouy.io.vn")) {
            return false
        }

        // 4. Liên kết mạng xã hội (Facebook, TikTok, YouTube, Zalo, Telegram) -> ưu tiên app gốc
        if (
            host.contains("facebook.com") || host.contains("fb.com") ||
            host.contains("tiktok.com") || host.contains("youtube.com") ||
            host.contains("youtu.be") || host.contains("zalo.me") ||
            host.contains("t.me")
        ) {
            if (openSystemIntent(uri)) return true
        }

        // 5. Link bên ngoài khác -> mở Chrome Custom Tabs gọn đẹp đúng màu Vô Úy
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

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        onPageLoadingChanged(true)
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        super.onPageFinished(view, url)
        onPageLoadingChanged(false)
        CookieManager.getInstance().flush()
        if (view != null && url != null) {
            onPageFinishedCallback(view, url)
        }
    }

    override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
        super.onReceivedError(view, request, error)
        if (request?.isForMainFrame == true) {
            onPageLoadingChanged(false)
            val url = request.url?.toString() ?: ""
            // Nếu trang chủ vouy.io.vn lỗi kết nối (mạng chập chờn) -> nạp lại bản index.html Offline ngay
            if (url.contains("vouy.io.vn") && !offlineInterceptor.isNetworkAvailable()) {
                view?.reload()
            }
        }
    }

    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
        onRenderProcessCrashed()
        return true
    }
}
