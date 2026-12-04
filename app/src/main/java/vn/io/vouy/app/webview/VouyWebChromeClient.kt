package vn.io.vouy.app.webview

import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Message
import android.view.ViewGroup
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import vn.io.vouy.app.R

class VouyWebChromeClient(
    private val onProgressChangedCb: (Int) -> Unit,
    private val onFileChooserRequested: (ValueCallback<Array<Uri>>, FileChooserParams) -> Unit,
    private val onGeolocationRequested: (String, GeolocationPermissions.Callback) -> Unit,
    private val onPopupUrlRequested: (Uri) -> Boolean,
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
        val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
        val ctx = view?.context ?: return false

        // B19 + A5: Popup cho phép giữ cửa sổ xem trước/in (about:blank) và bắt link tải CMS / auth.html chính xác
        var popupDialog: Dialog? = null
        val popupWebView = WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    v: WebView?,
                    request: android.webkit.WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    if (onPopupUrlRequested(uri)) {
                        popupDialog?.dismiss()
                        v?.destroy()
                        return true
                    }
                    return false
                }

                override fun onPageFinished(v: WebView?, url: String?) {
                    super.onPageFinished(v, url)
                    if (url != null && url != "about:blank" && popupDialog == null) {
                        val uri = Uri.parse(url)
                        if (onPopupUrlRequested(uri)) {
                            v?.destroy()
                            return
                        }
                    }
                    if (popupDialog == null && url == "about:blank") {
                        popupDialog = showPopupDialog(ctx, this@apply)
                    }
                }
            }
        }

        transport.webView = popupWebView
        resultMsg.sendToTarget()
        return true
    }

    private fun showPopupDialog(ctx: android.content.Context, popupWebView: WebView): Dialog {
        val dialog = Dialog(ctx, android.R.style.Theme_Material_Light_NoActionBar)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(Color.WHITE)
        }
        val topBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(24, 24, 16, 20)
            setBackgroundColor(Color.parseColor("#8C4A4A"))
        }
        val title = TextView(ctx).apply {
            text = "Cửa sổ xem trước — Vô Úy"
            setTextColor(Color.WHITE)
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                dialog.dismiss()
                popupWebView.destroy()
            }
        }
        topBar.addView(title)
        topBar.addView(closeBtn)
        root.addView(topBar)
        root.addView(popupWebView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        dialog.setContentView(root)
        dialog.setOnDismissListener { runCatching { popupWebView.destroy() } }
        dialog.show()
        return dialog
    }

    companion object {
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
