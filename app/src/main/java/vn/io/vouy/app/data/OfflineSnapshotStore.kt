package vn.io.vouy.app.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import vn.io.vouy.app.security.VouySecurityPolicy
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

class OfflineSnapshotStore(private val context: Context) {

    private val snapshotDir = File(context.filesDir, "offline_snapshots").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var lastRefreshMs = 0L

    fun openSnapshotOrAsset(fileName: String): InputStream? {
        if (!VouySecurityPolicy.isSafeSnapshotFileName(fileName)) return null
        val cached = File(snapshotDir, fileName)
        if (VouySecurityPolicy.isChildInsideDirectory(snapshotDir, cached) &&
            cached.exists() && cached.length() > 64
        ) {
            return runCatching { cached.inputStream() }.getOrNull()
        }
        return runCatching { context.assets.open("offline_bundle/$fileName") }.getOrNull()
    }

    fun readIndexHtmlString(): String? {
        return openSnapshotOrAsset("index.html")?.use {
            it.bufferedReader(Charsets.UTF_8).readText()
        }
    }

    fun openAsset(assetRelativePath: String): InputStream? {
        return runCatching { context.assets.open("offline_bundle/$assetRelativePath") }.getOrNull()
    }

    fun saveLunarCalendarRaw(rawInput: String) {
        if (rawInput.length < 30) return
        // B2: Bóc tách an toàn nếu web truyền JSON { ts, text } thay vì Markdown thuần
        var cleanText = rawInput.trim()
        if (cleanText.startsWith("{")) {
            runCatching {
                val obj = JSONObject(cleanText)
                val inner = obj.optString("text", "")
                if (inner.length > 30) cleanText = inner
            }
        }
        if (cleanText.length < 30) return
        runCatching {
            File(snapshotDir, "lpdshv_calendar.txt").writeText(cleanText, Charsets.UTF_8)
        }
    }

    fun readLunarCalendarRaw(): String {
        val file = File(snapshotDir, "lpdshv_calendar.txt")
        if (file.exists()) {
            val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
            if (raw.trim().startsWith("{")) {
                return runCatching { JSONObject(raw).optString("text", raw) }.getOrDefault(raw)
            }
            if (raw.length > 30) return raw
        }
        // Fallback từ bản lịch 2026 đóng sẵn trong APK để Nhắc Lịch Âm hoạt động ngay từ ngày đầu
        return openAsset("lpdshv_2026.txt")?.use {
            it.bufferedReader(Charsets.UTF_8).readText()
        }.orEmpty()
    }

    fun refreshHomeSnapshotsInBackground() {
        val now = System.currentTimeMillis()
        if (now - lastRefreshMs < 15 * 60 * 1000L) return
        lastRefreshMs = now

        val targets = mapOf(
            "index.html" to "https://vouy.io.vn/index.html",
            "vouy-theme.css" to "https://vouy.io.vn/vouy-theme.css",
            "vouy-theme.js" to "https://vouy.io.vn/vouy-theme.js",
            "android-bridge.js" to "https://vouy.io.vn/android-bridge.js"
        )

        scope.launch {
            targets.forEach { (name, url) ->
                runCatching {
                    val req = Request.Builder().url(url).build()
                    httpClient.newCall(req).execute().use { resp ->
                        val contentType = resp.header("Content-Type")
                        if (resp.isSuccessful &&
                            VouySecurityPolicy.isSafeSnapshotFileName(name) &&
                            VouySecurityPolicy.isExpectedSnapshotContentType(name, contentType)
                        ) {
                            val bytes = resp.body?.bytes()
                            if (bytes != null && bytes.size > 100) {
                                val tmp = File(snapshotDir, "$name.tmp")
                                val targetFile = File(snapshotDir, name)
                                if (VouySecurityPolicy.isChildInsideDirectory(snapshotDir, tmp) &&
                                    VouySecurityPolicy.isChildInsideDirectory(snapshotDir, targetFile)
                                ) {
                                    tmp.writeBytes(bytes)
                                    tmp.renameTo(targetFile)
                                }
                            }
                        }
                    }
                }
            }
            // Dự phòng tự tải lịch LPĐSHV nếu chưa có cache
            if (readLunarCalendarRaw().length < 50) {
                runCatching {
                    val req = Request.Builder()
                        .url("https://gist.githubusercontent.com/kieunhi050595-star/673b962e36c25feaf4cb6e0b45887233/raw/2026.txt")
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val txt = resp.body?.string().orEmpty()
                            if (txt.length > 50) saveLunarCalendarRaw(txt)
                        }
                    }
                }
            }
        }
    }
}
