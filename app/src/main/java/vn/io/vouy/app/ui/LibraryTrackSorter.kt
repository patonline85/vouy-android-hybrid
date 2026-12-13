package vn.io.vouy.app.ui

import vn.io.vouy.app.data.AudioTrack
import vn.io.vouy.app.data.DownloadStatus
import java.text.Collator
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

enum class LibrarySortMode(
    val prefKey: String,
    val label: String,
    val shortLabel: String,
    val subtitle: String
) {
    DOWNLOADED_DESC(
        prefKey = "downloaded_desc",
        label = "Mới tải về gần đây",
        shortLabel = "Mới tải",
        subtitle = "Hiển thị bài vừa tải về lên đầu danh sách"
    ),
    DOWNLOADED_ASC(
        prefKey = "downloaded_asc",
        label = "Tải về cũ nhất",
        shortLabel = "Tải cũ",
        subtitle = "Hiển thị bài tải về sớm nhất trước"
    ),
    TITLE_ASC(
        prefKey = "title_asc",
        label = "Tên bài (A → Z)",
        shortLabel = "Tên A→Z",
        subtitle = "Sắp xếp theo bảng chữ cái tiếng Việt từ A đến Z"
    ),
    TITLE_DESC(
        prefKey = "title_desc",
        label = "Tên bài (Z → A)",
        shortLabel = "Tên Z→A",
        subtitle = "Sắp xếp theo bảng chữ cái tiếng Việt từ Z đến A"
    ),
    RELEASE_DESC(
        prefKey = "release_desc",
        label = "Ngày phát hành mới nhất",
        shortLabel = "Phát hành mới",
        subtitle = "Bài pháp thoại đăng tải gần đây nhất lên đầu"
    ),
    RELEASE_ASC(
        prefKey = "release_asc",
        label = "Ngày phát hành cũ nhất",
        shortLabel = "Phát hành cũ",
        subtitle = "Bài pháp thoại phát hành từ trước lên đầu"
    ),
    DURATION_ASC(
        prefKey = "duration_asc",
        label = "Thời lượng ngắn → dài",
        shortLabel = "Ngắn → Dài",
        subtitle = "Nghe nhanh các bài trích đoạn ngắn trước"
    ),
    DURATION_DESC(
        prefKey = "duration_desc",
        label = "Thời lượng dài → ngắn",
        shortLabel = "Dài → Ngắn",
        subtitle = "Ưu tiên các bài pháp thoại chuyên sâu dài hơn"
    );

    companion object {
        val DEFAULT: LibrarySortMode = DOWNLOADED_DESC

        fun fromPrefKey(raw: String?): LibrarySortMode =
            entries.firstOrNull { it.prefKey == raw } ?: DEFAULT
    }
}

object LibraryTrackSorter {

    private val viLocale = Locale("vi", "VN")

    private val datePatterns = listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSSX",
        "yyyy-MM-dd'T'HH:mm:ssX",
        "yyyy-MM-dd HH:mm:ss.SSSX",
        "yyyy-MM-dd HH:mm:ssX",
        "yyyy-MM-dd'T'HH:mm:ss.SSS",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd HH:mm:ss.SSS",
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd",
        "dd/MM/yyyy"
    )

    fun sort(tracks: List<AudioTrack>, mode: LibrarySortMode): List<AudioTrack> {
        if (tracks.size <= 1) return tracks
        val collator = Collator.getInstance(viLocale).apply {
            strength = Collator.PRIMARY
        }

        val comparator = Comparator<AudioTrack> { a, b ->
            // Giữ các bài đang tải / chờ tải / lỗi ở phía trên cùng để dễ theo dõi
            val statusCmp = statusPriority(a.status).compareTo(statusPriority(b.status))
            if (statusCmp != 0) return@Comparator statusCmp

            val primary = when (mode) {
                LibrarySortMode.DOWNLOADED_DESC -> b.downloadedAt.compareTo(a.downloadedAt)
                LibrarySortMode.DOWNLOADED_ASC -> a.downloadedAt.compareTo(b.downloadedAt)
                LibrarySortMode.TITLE_ASC -> compareTitles(a.title, b.title, collator)
                LibrarySortMode.TITLE_DESC -> compareTitles(b.title, a.title, collator)
                LibrarySortMode.RELEASE_DESC -> compareReleaseDate(a, b, descending = true)
                LibrarySortMode.RELEASE_ASC -> compareReleaseDate(a, b, descending = false)
                LibrarySortMode.DURATION_ASC -> compareDuration(a, b, descending = false)
                LibrarySortMode.DURATION_DESC -> compareDuration(a, b, descending = true)
            }
            if (primary != 0) return@Comparator primary

            val titleTie = compareTitles(a.title, b.title, collator)
            if (titleTie != 0) return@Comparator titleTie

            b.downloadedAt.compareTo(a.downloadedAt)
        }

        return tracks.sortedWith(comparator)
    }

    private fun statusPriority(status: String): Int = when (status) {
        DownloadStatus.DOWNLOADING -> 0
        DownloadStatus.QUEUED -> 1
        DownloadStatus.FAILED -> 2
        else -> 3
    }

    private fun compareTitles(a: String, b: String, collator: Collator): Int {
        val c1 = collator.compare(a.trim(), b.trim())
        if (c1 != 0) return c1
        return a.trim().compareTo(b.trim(), ignoreCase = true)
    }

    private fun compareReleaseDate(a: AudioTrack, b: AudioTrack, descending: Boolean): Int {
        val ta = parseReleaseTimestampMs(a.createdDate)
        val tb = parseReleaseTimestampMs(b.createdDate)
        val aHas = ta > 0L
        val bHas = tb > 0L
        if (aHas != bHas) {
            // Bài có ngày phát hành rõ ràng luôn đứng trước bài chưa có ngày phát hành
            return if (aHas) -1 else 1
        }
        if (!aHas && !bHas) {
            return if (descending) b.downloadedAt.compareTo(a.downloadedAt) else a.downloadedAt.compareTo(b.downloadedAt)
        }
        return if (descending) tb.compareTo(ta) else ta.compareTo(tb)
    }

    private fun compareDuration(a: AudioTrack, b: AudioTrack, descending: Boolean): Int {
        val da = resolveDurationMs(a)
        val db = resolveDurationMs(b)
        val aHas = da > 0L
        val bHas = db > 0L
        if (aHas != bHas) {
            return if (aHas) -1 else 1
        }
        return if (descending) db.compareTo(da) else da.compareTo(db)
    }

    fun parseReleaseTimestampMs(raw: String?): Long {
        val text = raw?.trim().orEmpty()
        if (text.isBlank()) return 0L
        val normalized = text.replace(Regex("(\\.\\d{3})\\d+"), "$1")
        for (pattern in datePatterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = false
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(normalized)?.time
            }.getOrNull()
            if (parsed != null && parsed > 0L) return parsed
        }
        return 0L
    }

    fun resolveDurationMs(track: AudioTrack): Long {
        if (track.durationMs > 0L) return track.durationMs
        val raw = track.durationText.trim()
        if (raw.isBlank()) return 0L
        val parts = raw.split(":").mapNotNull { it.trim().toLongOrNull() }
        return when (parts.size) {
            2 -> (parts[0] * 60L + parts[1]) * 1000L
            3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000L
            else -> 0L
        }.coerceAtLeast(0L)
    }
}
