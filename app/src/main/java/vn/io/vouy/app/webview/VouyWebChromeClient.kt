package vn.io.vouy.app.webview

import android.content.Intent
import android.net.Uri
import android.os.Message
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView

class VouyWebChromeClient(
    private val onProgressChangedCb: (Int) -> Unit,
    private val onFileChooserRequested: (ValueCallback<Array<Uri>>, FileChooserParams) -> Unit,
    private val onGeolocationRequested: (String, GeolocationPermissions.Callback) -> Unit,
    private val onPopupUrlRequested: (Uri) -> Unit,
    private val onMediaPermissionRequested: (PermissionRequest) -> Unit
) : WebChromeClient() {

    override fun onProgressChanged(view: WebView?, newProgress: Int) {
        super.onProgressChanged(view, newProgress)
        onProgressChangedCb(newProgress)
    }

    override fun onShowFileChooser(
        webView: WebView?,
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: FileChooserParams?
    ): Boolean {
        if (filePathCallback == null || fileChooserParams == null) return false
        onFileChooserRequested(filePathCallback, fileChooserParams)
        return true
    }

    override fun onGeolocationPermissionsShowPrompt(
        origin: String?,
        callback: GeolocationPermissions.Callback?
    ) {
        if (origin != null && callback != null) {
            onGeolocationRequested(origin, callback)
        }
    }

    override fun onPermissionRequest(request: PermissionRequest?) {
        if (request != null) {
            onMediaPermissionRequested(request)
        }
    }

    override fun onCreateWindow(
        view: WebView?,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message?
    ): Boolean {
        // Bắt window.open('/auth.html', ...) hoặc target="_blank" để mở bằng Chrome Custom Tabs
        val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
        val ctx = view?.context ?: return false
        val tempWebView = WebView(ctx)
        tempWebView.webViewClient = object : android.webkit.WebViewClient() {
            override fun shouldOverrideUrlLoading(
                v: WebView?,
                request: android.webkit.WebResourceRequest?
            ): Boolean {
                val uri = request?.url
                if (uri != null) {
                    onPopupUrlRequested(uri)
                }
                v?.destroy()
                return true
            }
        }
        transport.webView = tempWebView
        resultMsg.sendToTarget()
        return true
    }

    companion object {
        /**
         * Xây dựng Intent chọn file tương thích mọi công cụ Media Studio (bao gồm .srt, .vtt, .mkv, .flac, .pdf, đa tệp).
         */
        fun buildFileChooserIntent(params: FileChooserParams): Intent {
            val allowMultiple = params.mode == FileChooserParams.MODE_OPEN_MULTIPLE
            val rawTypes = params.acceptTypes
                ?.flatMap { it.split(",") }
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()

            val mimeTypes = mutableSetOf<String>()
            var needsWildcard = false

            for (t in rawTypes) {
                when {
                    t.startsWith(".") -> {
                        when (t.lowercase()) {
                            ".mp3", ".wav", ".m4a", ".aac", ".ogg", ".flac" -> mimeTypes.add("audio/*")
                            ".mp4", ".mov", ".webm", ".mkv" -> mimeTypes.add("video/*")
                            ".png", ".jpg", ".jpeg", ".webp" -> mimeTypes.add("image/*")
                            ".pdf" -> mimeTypes.add("application/pdf")
                            // Android không có MIME chuẩn cho .srt/.vtt -> cần wildcard */*
                            ".srt", ".vtt" -> {
                                mimeTypes.add("text/plain")
                                needsWildcard = true
                            }
                            else -> needsWildcard = true
                        }
                    }
                    t.contains("/") -> mimeTypes.add(t)
                    else -> needsWildcard = true
                }
            }

            return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
                if (needsWildcard || mimeTypes.isEmpty()) {
                    type = "*/*"
                } else if (mimeTypes.size == 1) {
                    type = mimeTypes.first()
                } else {
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
                }
            }
        }
    }
}
