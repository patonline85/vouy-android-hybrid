package vn.io.vouy.app.webview

import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import vn.io.vouy.app.data.AudioTrack
import vn.io.vouy.app.download.ChunkedBlobExporter
import vn.io.vouy.app.security.VouySecurityPolicy

/**
 * Cầu nối @JavascriptInterface bảo mật (v2.1):
 *  - Fail-closed origin check.
 *  - Đầy đủ lệnh điều khiển Media3 2 chiều (play/toggle/pause/next/prev/stop/seek/sleep) từ Web.
 */
class VouyAndroidBridge(
    private val webViewProvider: () -> WebView?,
    private val blobExporter: ChunkedBlobExporter,
    private val callbacks: BridgeCallbacks
) {

    interface BridgeCallbacks {
        fun onBridgeReady()
        fun onThemeChanged(mode: String)
        fun onGetResolvedTheme(): String
        fun onGetThemePreference(): String
        fun onPlayAudioTrack(track: AudioTrack, playlist: List<AudioTrack>, queueMode: String = "")
        fun onToggleAudioPlayback()
        fun onPauseAudioPlayback()
        fun onNextAudioTrack()
        fun onPrevAudioTrack()
        fun onStopAudioPlayback()
        fun onSeekAudioToSeconds(seconds: Double)
        fun onSetAudioSleepMinutes(minutes: Int)
        fun onDownloadAudioTrack(track: AudioTrack)
        fun onRequestDownloadStates()
        fun onOpenDownloadsTab()
        fun onShareContent(title: String, text: String, url: String)
        fun onWorkspaceModeChanged(isStudio: Boolean, pageUrl: String)
        fun onRouteChanged(host: String, mode: String)
        fun onSidebarStateChanged(isOpen: Boolean)
        fun onAuthStateChanged(loggedIn: Boolean, email: String, role: String)
        fun onAdminReleaseTokenSynced(token: String)
        fun onSyncLunarCalendarData(rawMarkdown: String)
        fun onRequestCurrentLocation()
        fun onFileExportStarted(fileName: String)
        fun onFileSavedToast(fileName: String, locationLabel: String)
        fun onFileExportError(fileName: String)
        fun onRequestGoogleSignIn(target: String)
        fun onRequestGoogleSignOut()
        fun onGetClipboardPermissionState(): String
        fun onReadClipboardText(): String
        fun onRequestClipboardReadAsync(): String
        fun onPollClipboardReadResult(reqId: String): String
        fun onWriteClipboardText(text: String): Boolean
        fun onRememberPendingDownloadName(url: String, fileName: String)
    }

    private fun isTrustedOrigin(): Boolean {
        val currentUrl = runCatching {
            val wv = webViewProvider() ?: return false
            var url: String? = null
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                url = wv.url
            } else {
                val latch = java.util.concurrent.CountDownLatch(1)
                wv.post {
                    url = wv.url
                    latch.countDown()
                }
                if (!latch.await(1200, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    return false
                }
            }
            url
        }.getOrNull() ?: return false

        return VouySecurityPolicy.isTrustedVouyHttpsUrl(currentUrl)
    }

    @JavascriptInterface
    fun onBridgeReady() {
        if (!isTrustedOrigin()) return
        callbacks.onBridgeReady()
    }

    @JavascriptInterface
    fun onThemeChanged(mode: String) {
        if (!isTrustedOrigin()) return
        callbacks.onThemeChanged(if (mode == "dark") "dark" else "light")
    }

    @JavascriptInterface
    fun getResolvedTheme(): String {
        return callbacks.onGetResolvedTheme()
    }

    @JavascriptInterface
    fun getThemePreference(): String {
        return callbacks.onGetThemePreference()
    }

    @JavascriptInterface
    fun playAudioTrack(trackJson: String, playlistJson: String) {
        if (!isTrustedOrigin()) return
        runCatching {
            val trackObj = JSONObject(trackJson)
            val track = AudioTrack.fromWebJson(trackObj)
            val queueMode = trackObj.optString("queueMode").trim()
            val list = mutableListOf<AudioTrack>()
            val arr = JSONArray(playlistJson)
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                list.add(AudioTrack.fromWebJson(item))
            }
            if (list.isEmpty()) list.add(track)
            callbacks.onPlayAudioTrack(track, list, queueMode)
        }
    }

    @JavascriptInterface
    fun toggleAudioPlayback() {
        if (!isTrustedOrigin()) return
        callbacks.onToggleAudioPlayback()
    }

    @JavascriptInterface
    fun pauseAudioPlayback() {
        if (!isTrustedOrigin()) return
        callbacks.onPauseAudioPlayback()
    }

    @JavascriptInterface
    fun nextAudioTrack() {
        if (!isTrustedOrigin()) return
        callbacks.onNextAudioTrack()
    }

    @JavascriptInterface
    fun prevAudioTrack() {
        if (!isTrustedOrigin()) return
        callbacks.onPrevAudioTrack()
    }

    @JavascriptInterface
    fun stopAudioPlayback() {
        if (!isTrustedOrigin()) return
        callbacks.onStopAudioPlayback()
    }

    @JavascriptInterface
    fun seekAudioToSeconds(seconds: Double) {
        if (!isTrustedOrigin()) return
        callbacks.onSeekAudioToSeconds(seconds)
    }

    @JavascriptInterface
    fun setAudioSleepMinutes(minutes: Int) {
        if (!isTrustedOrigin()) return
        callbacks.onSetAudioSleepMinutes(minutes)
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
        if (!isTrustedOrigin()) return
        callbacks.onRequestDownloadStates()
    }

    @JavascriptInterface
    fun openDownloadsTab() {
        if (!isTrustedOrigin()) return
        callbacks.onOpenDownloadsTab()
    }

    @JavascriptInterface
    fun shareContent(title: String, text: String, url: String) {
        if (!isTrustedOrigin()) return
        callbacks.onShareContent(title, text, url)
    }

    @JavascriptInterface
    fun onWorkspaceModeChanged(isStudio: Boolean, pageUrl: String) {
        if (!isTrustedOrigin()) return
        callbacks.onWorkspaceModeChanged(isStudio, pageUrl)
    }

    @JavascriptInterface
    fun onRouteChanged(host: String, mode: String) {
        if (!isTrustedOrigin()) return
        callbacks.onRouteChanged(host, mode)
    }

    @JavascriptInterface
    fun onSidebarStateChanged(isOpen: Boolean) {
        if (!isTrustedOrigin()) return
        callbacks.onSidebarStateChanged(isOpen)
    }

    @JavascriptInterface
    fun onAuthStateChanged(loggedIn: Boolean, email: String, role: String) {
        if (!isTrustedOrigin()) return
        CookieManager.getInstance().flush()
        callbacks.onAuthStateChanged(loggedIn, email, role)
    }

    @JavascriptInterface
    fun syncAdminReleaseToken(token: String) {
        if (!isTrustedOrigin()) return
        callbacks.onAdminReleaseTokenSynced(token.trim())
    }

    @JavascriptInterface
    fun syncLunarCalendarData(rawMarkdown: String) {
        if (!isTrustedOrigin()) return
        callbacks.onSyncLunarCalendarData(rawMarkdown)
    }

    @JavascriptInterface
    fun requestCurrentLocation() {
        if (!isTrustedOrigin()) return
        callbacks.onRequestCurrentLocation()
    }

    @JavascriptInterface
    fun onFileExportStarted(fileName: String) {
        if (!isTrustedOrigin()) return
        callbacks.onFileExportStarted(fileName)
    }

    @JavascriptInterface
    fun onFileExportError(fileName: String) {
        if (!isTrustedOrigin()) return
        callbacks.onFileExportError(fileName)
    }

    @JavascriptInterface
    fun beginSaveFile(fileName: String, mimeType: String, totalBytes: Long): String {
        if (!isTrustedOrigin()) return ""
        return blobExporter.begin(fileName, mimeType) ?: ""
    }

    @JavascriptInterface
    fun appendFileChunk(sessionId: String, base64Chunk: String): Boolean {
        if (!isTrustedOrigin() || sessionId.isBlank()) return false
        return blobExporter.appendBase64Chunk(sessionId, base64Chunk)
    }

    @JavascriptInterface
    fun commitSaveFile(sessionId: String): Boolean {
        if (!isTrustedOrigin() || sessionId.isBlank()) return false
        val result = blobExporter.commit(sessionId) ?: return false
        callbacks.onFileSavedToast(result.fileName, result.locationLabel)
        return true
    }

    @JavascriptInterface
    fun cancelSaveFile(sessionId: String) {
        if (!isTrustedOrigin() || sessionId.isBlank()) return
        blobExporter.cancel(sessionId)
    }

    @JavascriptInterface
    fun signInWithGoogle(target: String) {
        if (!isTrustedOrigin()) return
        val safeTarget = VouySecurityPolicy.sanitizeAuthTarget(target)
        callbacks.onRequestGoogleSignIn(safeTarget)
    }

    @JavascriptInterface
    fun signOutGoogle() {
        if (!isTrustedOrigin()) return
        callbacks.onRequestGoogleSignOut()
    }

    @JavascriptInterface
    fun getClipboardPermissionState(): String {
        if (!isTrustedOrigin()) return "denied"
        return callbacks.onGetClipboardPermissionState()
    }

    @JavascriptInterface
    fun readClipboardText(): String {
        if (!isTrustedOrigin()) return ""
        return callbacks.onReadClipboardText()
    }

    @JavascriptInterface
    fun requestClipboardReadAsync(): String {
        if (!isTrustedOrigin()) return ""
        return callbacks.onRequestClipboardReadAsync()
    }

    @JavascriptInterface
    fun pollClipboardReadResult(reqId: String): String {
        if (!isTrustedOrigin() || reqId.isBlank()) return ""
        return callbacks.onPollClipboardReadResult(reqId)
    }

    @JavascriptInterface
    fun writeClipboardText(text: String): Boolean {
        if (!isTrustedOrigin()) return false
        return callbacks.onWriteClipboardText(text)
    }

    @JavascriptInterface
    fun rememberPendingDownloadName(url: String, fileName: String) {
        if (!isTrustedOrigin()) return
        if (url.isBlank() || fileName.isBlank()) return
        callbacks.onRememberPendingDownloadName(url, fileName)
    }
}
