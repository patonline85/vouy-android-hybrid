package vn.io.vouy.app.media

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import vn.io.vouy.app.data.AudioTrack
import vn.io.vouy.app.data.DownloadStatus
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class UnifiedQueuePlan(
    val initialTracks: List<AudioTrack>,
    val startIndex: Int,
    val continuationTail: List<AudioTrack>,
    val isLatestPrefixMode: Boolean
)

/**
 * Bộ điều phối danh sách phát liên tục & nối tiếp danh mục đồng bộ toàn hệ sinh thái Vô Úy:
 *  - Đồng bộ danh sách 9 bài Pháp Thoại mới nhất (Trang Chủ / Radio / Blog / Thư Viện Đã Tải Về).
 *  - Sau khi phát hết bài số 9 -> tự động nối tiếp sang bài kế tiếp của danh mục bài số 9 trên CMS.
 *  - Khi hết bài cuối của danh mục đó -> tự động quay vòng về bài đầu tiên của danh mục (phát liên tục,
 *    tách biệt hoàn toàn với tính năng Hẹn giờ tắt).
 */
object PlaylistContinuityHelper {

    const val LATEST_COUNT = 9
    private const val CMS_API_BASE = "https://cms.vouy.io.vn/api/collections/playlist/records"
    private const val CMS_FILES_BASE = "https://cms.vouy.io.vn/api/files/playlist"
    private const val CACHE_TTL_MS = 2L * 60L * 1000L

    private data class CacheEntry(val fetchedAtMs: Long, val tracks: List<AudioTrack>)

    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var latestCache: CacheEntry? = null
    private val categoryCache = ConcurrentHashMap<String, CacheEntry>()

    fun inferIsLatestMode(explicitQueueMode: String?, playlist: List<AudioTrack>): Boolean {
        val clean = explicitQueueMode?.trim()?.lowercase().orEmpty()
        if (clean == "latest") return true
        if (clean == "category" || clean == "offline") return false
        if (playlist.size in 2..LATEST_COUNT) {
            val distinctCats = playlist.map { it.category.trim() }.filter { it.isNotEmpty() }.distinct()
            if (distinctCats.size >= 2) return true
        }
        return false
    }

    /**
     * Tạo chuỗi bài nối tiếp thuộc danh mục của bài cuối cùng (`lastTrackId`):
     *  - Ví dụ danh mục có [N1..N10] và bài số 9 là N9 -> trả về [N10, N1, N2, ..., N8, N9].
     *  - Khi ExoPlayer phát tiếp từ N9 -> sang N10 -> hết N10 tự động quay về N1 -> lặp vòng liên tục.
     */
    fun buildCategoryContinuationTail(
        lastTrackId: String,
        categoryTracks: List<AudioTrack>
    ): List<AudioTrack> {
        if (categoryTracks.isEmpty()) return emptyList()
        val pos = categoryTracks.indexOfFirst { it.id == lastTrackId }
        if (pos == -1) return categoryTracks
        val after = if (pos + 1 < categoryTracks.size) {
            categoryTracks.subList(pos + 1, categoryTracks.size)
        } else {
            emptyList()
        }
        val upToAndIncluding = categoryTracks.subList(0, pos + 1)
        return after + upToAndIncluding
    }

    /**
     * Xây dựng kế hoạch hàng đợi đồng bộ khi người dùng mở 1 bài từ Thư Viện Đã Tải Về:
     *  - Nếu online & bài nằm trong 9 bài mới nhất -> phát theo 9 bài mới nhất -> nối tiếp danh mục bài số 9 -> lặp vòng.
     *  - Nếu online & bài thuộc 1 danh mục CMS khác -> phát theo danh mục CMS đó -> lặp vòng từ bài đầu tiên.
     *  - Nếu offline (không có danh sách CMS) -> phát danh sách đã tải về & lặp vòng liên tục.
     */
    fun buildUnifiedOfflineLaunchPlan(
        clickedTrack: AudioTrack,
        downloadedTracks: List<AudioTrack>,
        latest9: List<AudioTrack>,
        categoryOfLatest9Last: List<AudioTrack>,
        categoryOfClicked: List<AudioTrack>
    ): UnifiedQueuePlan {
        val idxInLatest = latest9.indexOfFirst { it.id == clickedTrack.id }
        if (idxInLatest != -1 && latest9.isNotEmpty()) {
            val tail = buildCategoryContinuationTail(latest9.last().id, categoryOfLatest9Last)
            return UnifiedQueuePlan(
                initialTracks = latest9,
                startIndex = idxInLatest,
                continuationTail = tail,
                isLatestPrefixMode = tail.isNotEmpty()
            )
        }

        val idxInCat = categoryOfClicked.indexOfFirst { it.id == clickedTrack.id }
        if (idxInCat != -1 && categoryOfClicked.isNotEmpty()) {
            return UnifiedQueuePlan(
                initialTracks = categoryOfClicked,
                startIndex = idxInCat,
                continuationTail = emptyList(),
                isLatestPrefixMode = false
            )
        }

        val fallbackList = if (downloadedTracks.any { it.id == clickedTrack.id }) {
            downloadedTracks
        } else {
            listOf(clickedTrack) + downloadedTracks
        }
        val fallbackIdx = fallbackList.indexOfFirst { it.id == clickedTrack.id }.coerceAtLeast(0)
        return UnifiedQueuePlan(
            initialTracks = fallbackList,
            startIndex = fallbackIdx,
            continuationTail = emptyList(),
            isLatestPrefixMode = false
        )
    }

    fun parseRecordsJson(rawJson: String, fallbackCategory: String = ""): List<AudioTrack> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(rawJson)
            val items = root.optJSONArray("items") ?: return emptyList()
            val list = mutableListOf<AudioTrack>()
            for (i in 0 until items.length()) {
                val obj = items.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val audio = obj.optString("audio").trim()
                if (id.isEmpty() || audio.isEmpty()) continue
                val cat = obj.optString("category").trim().ifEmpty { fallbackCategory }
                val catName = when (cat) {
                    "phat-phap-trong-doi-song" -> "Phật Pháp trong Đời Sống"
                    "phap-thoai" -> "Trích Đoạn Pháp Thoại"
                    "nhac-phat-giao" -> "Nhạc Phật Giáo"
                    else -> "Pháp Thoại"
                }
                val encodedId = URLEncoder.encode(id, "UTF-8").replace("+", "%20")
                val encodedAudio = URLEncoder.encode(audio, "UTF-8").replace("+", "%20")
                list.add(
                    AudioTrack(
                        id = id,
                        title = obj.optString("title").trim().ifEmpty { "Bài Pháp Thoại" },
                        category = cat,
                        categoryName = catName,
                        durationText = obj.optString("duration").trim(),
                        createdDate = obj.optString("created").trim(),
                        remoteUrl = "$CMS_FILES_BASE/$encodedId/$encodedAudio",
                        status = DownloadStatus.QUEUED,
                        progress = 0
                    )
                )
            }
            list
        }.getOrDefault(emptyList())
    }

    fun fetchLatestNineTracks(forceRefresh: Boolean = false): List<AudioTrack> {
        val now = System.currentTimeMillis()
        val cached = latestCache
        if (!forceRefresh && cached != null && (now - cached.fetchedAtMs < CACHE_TTL_MS) && cached.tracks.isNotEmpty()) {
            return cached.tracks
        }
        val url = "$CMS_API_BASE?perPage=$LATEST_COUNT&sort=-created"
        val parsed = runCatching {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) emptyList()
                else parseRecordsJson(resp.body?.string().orEmpty()).take(LATEST_COUNT)
            }
        }.getOrDefault(emptyList())
        if (parsed.isNotEmpty()) {
            latestCache = CacheEntry(now, parsed)
        }
        return if (parsed.isNotEmpty()) parsed else cached?.tracks.orEmpty()
    }

    fun fetchCategoryTracks(categoryId: String, forceRefresh: Boolean = false): List<AudioTrack> {
        val cleanCat = categoryId.trim()
        if (cleanCat.isBlank() || !cleanCat.matches(Regex("^[a-zA-Z0-9_-]+$"))) return emptyList()
        val now = System.currentTimeMillis()
        val cached = categoryCache[cleanCat]
        if (!forceRefresh && cached != null && (now - cached.fetchedAtMs < CACHE_TTL_MS) && cached.tracks.isNotEmpty()) {
            return cached.tracks
        }
        val filterEncoded = URLEncoder.encode("(category='$cleanCat')", "UTF-8")
        val url = "$CMS_API_BASE?filter=$filterEncoded&sort=+created&perPage=200"
        val parsed = runCatching {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) emptyList()
                else parseRecordsJson(resp.body?.string().orEmpty(), fallbackCategory = cleanCat)
            }
        }.getOrDefault(emptyList())
        if (parsed.isNotEmpty()) {
            categoryCache[cleanCat] = CacheEntry(now, parsed)
        }
        return if (parsed.isNotEmpty()) parsed else cached?.tracks.orEmpty()
    }
}
