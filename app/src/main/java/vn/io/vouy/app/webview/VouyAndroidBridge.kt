package vn.io.vouy.app.webview

import android.net.Uri
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import vn.io.vouy.app.data.AudioTrack
import vn.io.vouy.app.download.ChunkedBlobExporter

/**
 * Cầu nối @JavascriptInterface bảo mật giữa Web (vouy.io.vn) và Android Native.
 * Mọi lệnh nhạy cảm đều kiểm tra whitelist tên miền (*.vouy.io.vn).
 */
class VouyAndroidBridge(
    private val webViewProvider: () -> WebView?,
    private val blobExporter: ChunkedBlobExporter,
    private val callbacks: BridgeCallbacks
) {

    interface BridgeCallbacks {
        fun onThemeChanged(mode: String)
        fun onPlayAudioTrack(track: AudioTrack, playlist: List<AudioTrack>)
        fun onToggleAudioPlayback()
        fun onDownloadAudioTrack(track: AudioTrack)
        fun onRequestDownloadStates()
        fun onOpenDownloadsTab()
        fun onShareContent(title: String, text: String, url: String)
        fun onWorkspaceModeChanged(isStudio: Boolean, pageUrl: String)
        fun onAuthStateChanged(loggedIn: Boolean, email: String, role: String)
        fun onSyncLunarCalendarData(rawMarkdown: String)
        fun onFileSavedToast(fileName: String)
    }

    private fun isTrustedOrigin(): Boolean {
        val currentUrl = runCatching {
            var url: String? = null
            val wv = webViewProvider() ?: return false
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                url = wv.url
            } else {
                val latch = java.util.concurrent.CountDownLatch(1)
                wv.post {
                    url = wv.url
                    latch.countDown()
                }
                latch.await(300, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            url
        }.getOrNull() ?: return true

        val host = Uri.parse(currentUrl).host?.lowercase() ?: return false
        return host == "vouy.io.vn" || host.endsWith(".vouy.io.vn")
    }

    @JavascriptInterface
    fun onThemeChanged(mode: String) {
        callbacks.onThemeChanged(if (mode == "dark") "dark" else "light")
    }

    @JavascriptInterface
    fun playAudioTrack(trackJson: String, playlistJson: String) {
        if (!isTrustedOrigin()) return
        runCatching {
            val track = AudioTrack.fromWebJson(JSONObject(trackJson))
            val list = mutableListOf<AudioTrack>()
            val arr = JSONArray(playlistJson)
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                list.add(AudioTrack.fromWebJson(item))
            }
            if (list.isEmpty()) list.add(track)
            callbacks.onPlayAudioTrack(track, list)
        }
    }

    @JavascriptInterface
    fun toggleAudioPlayback() {
        if (!isTrustedOrigin()) return
        callbacks.onToggleAudioPlayback()
    }

    @JavascriptInterface
    fun downloadAudioTrack(trackJson: String) {
        if (!isTrustedOrigin()) return
        runCatching {
            val track = AudioTrack.fromWebJson(JSONObject(trackJson))
            if (track.remoteUrl.isNotBlank()) {
                callbacks.onDownloadAudioTrack(track)
            }
        }
    }

    @JavascriptInterface
    fun requestDownloadStates() {
        callbacks.onRequestDownloadStates()
    }

    @JavascriptInterface
    fun openDownloadsTab() {
        callbacks.onOpenDownloadsTab()
    }

    @JavascriptInterface
    fun shareContent(title: String, text: String, url: String) {
        if (!isTrustedOrigin()) return
        callbacks.onShareContent(title, text, url)
    }

    @JavascriptInterface
    fun onWorkspaceModeChanged(isStudio: Boolean, pageUrl: String) {
        callbacks.onWorkspaceModeChanged(isStudio, pageUrl)
    }

    @JavascriptInterface
    fun onAuthStateChanged(loggedIn: Boolean, email: String, role: String) {
        CookieManager.getInstance().flush()
        callbacks.onAuthStateChanged(loggedIn, email, role)
    }

    @JavascriptInterface
    fun syncLunarCalendarData(rawMarkdown: String) {
        if (!isTrustedOrigin()) return
        callbacks.onSyncLunarCalendarData(rawMarkdown)
    }

    @JavascriptInterface
    fun beginSaveFile(fileName: String, mimeType: String, totalBytes: Long): String {
        if (!isTrustedOrigin()) return ""
        return blobExporter.begin(fileName, mimeType) ?: ""
    }

    @JavascriptInterface
    fun appendFileChunk(sessionId: String, base64Chunk: String): Boolean {
        if (!isTrustedOrigin()) return false
        return blobExporter.appendBase64Chunk(sessionId, base64Chunk)
    }

    @JavascriptInterface
    fun commitSaveFile(sessionId: String): Boolean {
        if (!isTrustedOrigin()) return false
        val result = blobExporter.commit(sessionId) ?: return false
        callbacks.onFileSavedToast(result.first)
        return true
    }

    @JavascriptInterface
    fun cancelSaveFile(sessionId: String) {
        blobExporter.cancel(sessionId)
    }
}
