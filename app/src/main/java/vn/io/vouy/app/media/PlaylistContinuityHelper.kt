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
     * Tạo chuỗi bài nối tiếp thuộc danh mục của bài cuối cùng (`lastTrackId`), BỎ QUA mọi bài
     * đã có trong danh sách vừa nghe (`alreadyPlayedIds` — ví dụ 9 bài mới nhất hoặc playlist đã tải):
     *  - Do danh sách 9 bài mới nhất xếp `-created` còn danh mục CMS xếp `+created`, các bài #8/#7/#3
     *    cùng danh mục nằm ngay sau bài #9 ở cuối danh mục. Khi bỏ qua `alreadyPlayedIds`, bài số 10
     *    sẽ chuyển thẳng về **bài đầu tiên chưa phát của danh mục đó** (hoặc bài kế tiếp chưa phát nếu có),
     *    rồi lặp vòng toàn danh mục liên tục không bao giờ phát ngược lại danh sách 9 bài cũ!
     */
    fun buildCategoryContinuationTail(
        lastTrackId: String,
        categoryTracks: List<AudioTrack>,
        alreadyPlayedIds: Set<String> = emptySet()
    ): List<AudioTrack> {
        if (categoryTracks.isEmpty()) return emptyList()
        val n = categoryTracks.size
        val pos = categoryTracks.indexOfFirst { it.id == lastTrackId }
        val startOffset = if (pos != -1) (pos + 1) % n else 0

        var chosenStart = 0
        var foundUnplayed = false
        for (step in 0 until n) {
            val idx = (startOffset + step) % n
            if (categoryTracks[idx].id !in alreadyPlayedIds) {
                chosenStart = idx
                foundUnplayed = true
                break
            }
        }
        if (!foundUnplayed) {
            chosenStart = 0
        }

        val head = categoryTracks.subList(chosenStart, n)
        val wrap = if (chosenStart > 0) categoryTracks.subList(0, chosenStart) else emptyList()
        return head + wrap
    }

    /**
     * Xây dựng kế hoạch phát với ƯU TIÊN CAO NHẤT cho danh sách Pháp Thoại Đã Tải Về / Playlist riêng:
     *  1. Luôn phát trọn vẹn danh sách đã tải về / playlist riêng từ bài người dùng bấm đến bài cuối của playlist.
     *  2. CHỈ KHI NÀO ĐÃ PHÁT HẾT bài cuối cùng của playlist đã tải:
     *     - Nếu online: nối tiếp vào danh mục CMS của bài cuối cùng đó (bỏ qua bài đã phát -> bài đầu danh mục) rồi lặp vòng.
     *     - Nếu offline: giữ `continuationTail` rỗng để ExoPlayer lặp vòng liên tục ngay trong danh sách đã tải.
     */
    fun buildPriorityDownloadedPlaylistPlan(
        clickedTrack: AudioTrack,
        downloadedPlaylist: List<AudioTrack>,
        categoryOfLastTrack: List<AudioTrack>
    ): UnifiedQueuePlan {
        val baseList = if (downloadedPlaylist.any { it.id == clickedTrack.id }) {
            downloadedPlaylist
        } else {
            listOf(clickedTrack) + downloadedPlaylist
        }
        val startIdx = baseList.indexOfFirst { it.id == clickedTrack.id }.coerceAtLeast(0)
        val lastTrack = baseList.lastOrNull()
        val playedIds = baseList.map { it.id }.toSet()
        val tail = if (lastTrack != null && categoryOfLastTrack.isNotEmpty()) {
            buildCategoryContinuationTail(lastTrack.id, categoryOfLastTrack, playedIds)
        } else {
            emptyList()
        }
        return UnifiedQueuePlan(
            initialTracks = baseList,
            startIndex = startIdx,
            continuationTail = tail,
            isLatestPrefixMode = tail.isNotEmpty()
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
