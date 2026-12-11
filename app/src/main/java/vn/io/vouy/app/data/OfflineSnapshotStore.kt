package vn.io.vouy.app.data

import android.content.Context
import android.net.Uri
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
import java.text.Normalizer
import java.util.Locale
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

    @Volatile
    private var lastPracticeRefreshMs = 0L

    @Volatile
    private var lastStaticCatalogRefreshMs = 0L

    @Volatile
    private var kvAssetIndex: Map<String, String>? = null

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

    /**
     * Đọc tài nguyên từ kho snapshot cục bộ hoặc gói dự phòng trong APK theo đường dẫn tương đối
     * (ví dụ "lich/index.html", "niemkinh/index.html", "kinhvan/kv-html/Chú Đại Bi.html").
     * Hỗ trợ chuẩn hóa Unicode NFC và không phân biệt hoa/thường cho thư mục kinh văn.
     */
    fun openRelativeSnapshotOrAsset(rawRelativePath: String): InputStream? {
        val normalizedPath = Normalizer.normalize(rawRelativePath.trim().removePrefix("/"), Normalizer.Form.NFC)
        if (!VouySecurityPolicy.isSafeSnapshotRelativePath(normalizedPath)) return null

        // 1. Ưu tiên bản snapshot mới nhất đã cập nhật từ máy chủ
        val exactCached = File(snapshotDir, normalizedPath)
        if (VouySecurityPolicy.isChildInsideDirectory(snapshotDir, exactCached) &&
            exactCached.isFile && exactCached.length() > 64
        ) {
            return runCatching { exactCached.inputStream() }.getOrNull()
        }

        if (normalizedPath.startsWith("kinhvan/kv-html/")) {
            val wantedKey = normalizeLookupKey(normalizedPath.substringAfterLast('/'))
            val kvDir = File(snapshotDir, "kinhvan/kv-html")
            if (VouySecurityPolicy.isChildInsideDirectory(snapshotDir, kvDir) && kvDir.isDirectory) {
                val matched = kvDir.listFiles()?.firstOrNull { file ->
                    file.isFile && file.length() > 64 && normalizeLookupKey(file.name) == wantedKey
                }
                if (matched != null && VouySecurityPolicy.isChildInsideDirectory(snapshotDir, matched)) {
                    return runCatching { matched.inputStream() }.getOrNull()
                }
            }
        }

        // 2. Dự phòng về bản đóng gói sẵn trong APK
        val directAsset = runCatching { context.assets.open("offline_bundle/$normalizedPath") }.getOrNull()
        if (directAsset != null) return directAsset

        if (normalizedPath.startsWith("kinhvan/kv-html/")) {
            val wantedKey = normalizeLookupKey(normalizedPath.substringAfterLast('/'))
            val resolvedAssetFile = getOrBuildKvAssetIndex()[wantedKey] ?: return null
            return runCatching {
                context.assets.open("offline_bundle/kinhvan/kv-html/$resolvedAssetFile")
            }.getOrNull()
        }

        return null
    }

    private fun getOrBuildKvAssetIndex(): Map<String, String> {
        kvAssetIndex?.let { return it }
        val built = runCatching {
            context.assets.list("offline_bundle/kinhvan/kv-html")
                .orEmpty()
                .associateBy { normalizeLookupKey(it) }
        }.getOrDefault(emptyMap())
        kvAssetIndex = built
        return built
    }

    fun readIndexHtmlString(): String? {
        return openSnapshotOrAsset("index.html")?.use {
            it.bufferedReader(Charsets.UTF_8).readText()
        }
    }

    fun readRelativeHtmlString(rawRelativePath: String): String? {
        return openRelativeSnapshotOrAsset(rawRelativePath)?.use {
            it.bufferedReader(Charsets.UTF_8).readText()
        }
    }

    fun openAsset(assetRelativePath: String): InputStream? {
        val clean = Normalizer.normalize(assetRelativePath.trim().removePrefix("/"), Normalizer.Form.NFC)
        if (!VouySecurityPolicy.isSafeSnapshotRelativePath(clean)) return null
        return runCatching { context.assets.open("offline_bundle/$clean") }.getOrNull()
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
        if (now - lastRefreshMs >= HOME_REFRESH_INTERVAL_MS) {
            lastRefreshMs = now
            val targets = mapOf(
                "index.html" to "https://vouy.io.vn/index.html",
                "vouy-theme.css" to "https://vouy.io.vn/vouy-theme.css",
                "vouy-theme.js" to "https://vouy.io.vn/vouy-theme.js",
                "android-bridge.js" to "https://vouy.io.vn/android-bridge.js"
            )
            scope.launch {
                targets.forEach { (relPath, url) ->
                    downloadToSnapshot(relPath, url)
                }
            }
        }
        refreshPracticeSubappsInBackground()
    }

    /**
     * Đồng bộ nền 3 ứng dụng Tu Học (Lịch Âm, Niệm Kinh, Kinh Văn + các bài kinh kv-html & dữ liệu Gist LPĐSHV)
     * để khi người dùng mở máy ở chế độ ngoại tuyến vẫn có bản cập nhật mới nhất.
     */
    fun refreshPracticeSubappsInBackground() {
        val now = System.currentTimeMillis()
        if (now - lastPracticeRefreshMs < PRACTICE_REFRESH_INTERVAL_MS) return
        lastPracticeRefreshMs = now

        val shouldSyncHeavyCatalog = (now - lastStaticCatalogRefreshMs >= CATALOG_REFRESH_INTERVAL_MS)
        if (shouldSyncHeavyCatalog) {
            lastStaticCatalogRefreshMs = now
        }

        scope.launch {
            // 1. Luôn cập nhật 3 trang HTML chính gọn nhẹ (~68 KB mỗi trang)
            downloadToSnapshot("lich/index.html", "https://lich.vouy.io.vn/index.html")
            downloadToSnapshot("niemkinh/index.html", "https://niemkinh.vouy.io.vn/index.html")
            val kinhVanUpdated = downloadToSnapshot("kinhvan/index.html", "https://k.vouy.io.vn/index.html")

            // 2. Đồng bộ từng bài kinh trong kv-html/ (mỗi 6 giờ hoặc ngay khi danh sách trên k.vouy.io.vn có thay đổi)
            val kvIndexHtml = readRelativeHtmlString("kinhvan/index.html").orEmpty()
            val scriptureFiles = extractKinhVanFilenames(kvIndexHtml)
            scriptureFiles.forEach { fileName ->
                val safeNormName = normalizeLookupKey(fileName)
                val targetRelPath = "kinhvan/kv-html/$safeNormName"
                val cachedFile = File(snapshotDir, targetRelPath)
                if (kinhVanUpdated || shouldSyncHeavyCatalog || !cachedFile.exists() || cachedFile.length() <= 64) {
                    val encodedName = Uri.encode(fileName)
                    val ok = downloadToSnapshot(targetRelPath, "https://k.vouy.io.vn/kv-html/$encodedName")
                    if (!ok && encodedName != Uri.encode(safeNormName)) {
                        downloadToSnapshot(targetRelPath, "https://k.vouy.io.vn/kv-html/${Uri.encode(safeNormName)}")
                    }
                }
            }

            // 3. Làm mới dữ liệu lịch LPĐSHV từ Gist định kỳ (mỗi 6 giờ hoặc khi chưa có file snapshot)
            val lunarFile = File(snapshotDir, "lpdshv_calendar.txt")
            if (shouldSyncHeavyCatalog || !lunarFile.exists() || lunarFile.length() < 50) {
                runCatching {
                    val req = Request.Builder().url(LUNAR_GIST_URL).build()
                    httpClient.newCall(req).execute().use { resp ->
                        val ct = resp.header("Content-Type")
                        if (resp.isSuccessful && VouySecurityPolicy.isExpectedSnapshotContentType("2026.txt", ct)) {
                            val txt = resp.body?.string().orEmpty()
                            if (txt.length > 50) saveLunarCalendarRaw(txt)
                        }
                    }
                }
            }
        }
    }

    private fun downloadToSnapshot(rawRelPath: String, url: String): Boolean {
        val normalizedRel = Normalizer.normalize(rawRelPath.trim().removePrefix("/"), Normalizer.Form.NFC)
        if (!VouySecurityPolicy.isSafeSnapshotRelativePath(normalizedRel)) return false

        return runCatching {
            val req = Request.Builder().url(url).build()
            httpClient.newCall(req).execute().use { resp ->
                val contentType = resp.header("Content-Type")
                if (!resp.isSuccessful ||
                    !VouySecurityPolicy.isExpectedSnapshotContentType(normalizedRel, contentType)
                ) {
                    return@runCatching false
                }
                val bytes = resp.body?.bytes() ?: return@runCatching false
                if (bytes.size <= 100) return@runCatching false

                val targetFile = File(snapshotDir, normalizedRel)
                val tmpFile = File(snapshotDir, "$normalizedRel.tmp")
                targetFile.parentFile?.mkdirs()

                if (!VouySecurityPolicy.isChildInsideDirectory(snapshotDir, tmpFile) ||
                    !VouySecurityPolicy.isChildInsideDirectory(snapshotDir, targetFile)
                ) {
                    return@runCatching false
                }

                // Bỏ qua ghi đè nếu kích thước và nội dung giống hệt bản đã lưu
                if (targetFile.exists() && targetFile.length() == bytes.size.toLong()) {
                    val existing = runCatching { targetFile.readBytes() }.getOrNull()
                    if (existing != null && existing.contentEquals(bytes)) {
                        return@runCatching false
                    }
                }

                tmpFile.writeBytes(bytes)
                if (!tmpFile.renameTo(targetFile)) {
                    targetFile.writeBytes(bytes)
                    tmpFile.delete()
                }
                true
            }
        }.getOrDefault(false)
    }

    companion object {
        const val LUNAR_GIST_URL =
            "https://gist.githubusercontent.com/kieunhi050595-star/673b962e36c25feaf4cb6e0b45887233/raw/2026.txt"
        private const val HOME_REFRESH_INTERVAL_MS = 15 * 60 * 1000L
        private const val PRACTICE_REFRESH_INTERVAL_MS = 15 * 60 * 1000L
        private const val CATALOG_REFRESH_INTERVAL_MS = 6 * 60 * 60 * 1000L

        private val SCRIPTURE_FILENAME_REGEX = Regex("""filename\s*:\s*['"]([^'"]+\.html)['"]""")

        fun normalizeLookupKey(fileName: String): String {
            return Normalizer.normalize(fileName.trim(), Normalizer.Form.NFC).lowercase(Locale.ROOT)
        }

        fun extractKinhVanFilenames(indexHtml: String): List<String> {
            if (indexHtml.isBlank()) return emptyList()
            return SCRIPTURE_FILENAME_REGEX.findAll(indexHtml)
                .map { Normalizer.normalize(it.groupValues[1].trim(), Normalizer.Form.NFC) }
                .filter { it.isNotBlank() && !it.contains('/') && !it.contains('\\') && !it.contains("..") }
                .distinct()
                .toList()
        }
    }
}
