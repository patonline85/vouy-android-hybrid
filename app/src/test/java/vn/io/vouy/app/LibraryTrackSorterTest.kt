package vn.io.vouy.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.io.vouy.app.data.AudioTrack
import vn.io.vouy.app.data.DownloadStatus
import vn.io.vouy.app.ui.LibrarySortMode
import vn.io.vouy.app.ui.LibraryTrackSorter

class LibraryTrackSorterTest {

    private fun track(
        id: String,
        title: String,
        downloadedAt: Long = 1000L,
        createdDate: String = "",
        durationMs: Long = 0L,
        durationText: String = "",
        status: String = DownloadStatus.COMPLETED
    ) = AudioTrack(
        id = id,
        title = title,
        downloadedAt = downloadedAt,
        createdDate = createdDate,
        durationMs = durationMs,
        durationText = durationText,
        status = status
    )

    @Test
    fun sortByDownloadTimeDescAndAsc() {
        val list = listOf(
            track("1", "Bài A", downloadedAt = 100L),
            track("2", "Bài B", downloadedAt = 300L),
            track("3", "Bài C", downloadedAt = 200L)
        )

        val desc = LibraryTrackSorter.sort(list, LibrarySortMode.DOWNLOADED_DESC)
        assertEquals(listOf("2", "3", "1"), desc.map { it.id })

        val asc = LibraryTrackSorter.sort(list, LibrarySortMode.DOWNLOADED_ASC)
        assertEquals(listOf("1", "3", "2"), asc.map { it.id })
    }

    @Test
    fun sortByVietnameseTitleAscAndDesc() {
        val list = listOf(
            track("1", "Đạo Phật trong đời sống"),
            track("2", "An lạc tự tâm"),
            track("3", "Bát Nhã Tâm Kinh")
        )

        val asc = LibraryTrackSorter.sort(list, LibrarySortMode.TITLE_ASC)
        assertEquals(listOf("2", "3", "1"), asc.map { it.id })

        val desc = LibraryTrackSorter.sort(list, LibrarySortMode.TITLE_DESC)
        assertEquals(listOf("1", "3", "2"), desc.map { it.id })
    }

    @Test
    fun sortByReleaseDateHandlesPocketBaseIsoAndMissingDates() {
        val list = listOf(
            track("old", "Bài cũ", createdDate = "2024-03-10 09:00:00.123Z"),
            track("none", "Bài khôi phục", createdDate = "", downloadedAt = 9999L),
            track("new", "Bài mới", createdDate = "2026-05-01T14:30:00Z"),
            track("mid", "Bài giữa", createdDate = "2025-11-20")
        )

        val desc = LibraryTrackSorter.sort(list, LibrarySortMode.RELEASE_DESC)
        assertEquals(listOf("new", "mid", "old", "none"), desc.map { it.id })

        val asc = LibraryTrackSorter.sort(list, LibrarySortMode.RELEASE_ASC)
        assertEquals(listOf("old", "mid", "new", "none"), asc.map { it.id })
    }

    @Test
    fun sortByDurationUsesMsAndTextFallback() {
        val list = listOf(
            track("long", "Dài", durationText = "1:05:00"),
            track("short", "Ngắn", durationMs = 300_000L),
            track("mid", "Trung bình", durationText = "25:00"),
            track("unknown", "Chưa rõ")
        )

        val asc = LibraryTrackSorter.sort(list, LibrarySortMode.DURATION_ASC)
        assertEquals(listOf("short", "mid", "long", "unknown"), asc.map { it.id })

        val desc = LibraryTrackSorter.sort(list, LibrarySortMode.DURATION_DESC)
        assertEquals(listOf("long", "mid", "short", "unknown"), desc.map { it.id })
    }

    @Test
    fun keepsActiveDownloadsPinnedBeforeCompleted() {
        val list = listOf(
            track("done_a", "A Hoàn tất", status = DownloadStatus.COMPLETED),
            track("dl", "Z Đang tải", status = DownloadStatus.DOWNLOADING),
            track("queued", "M Đang chờ", status = DownloadStatus.QUEUED)
        )

        val sorted = LibraryTrackSorter.sort(list, LibrarySortMode.TITLE_ASC)
        assertEquals(listOf("dl", "queued", "done_a"), sorted.map { it.id })
    }

    @Test
    fun prefKeyRoundTripAndFallback() {
        for (mode in LibrarySortMode.entries) {
            assertEquals(mode, LibrarySortMode.fromPrefKey(mode.prefKey))
        }
        assertEquals(LibrarySortMode.DEFAULT, LibrarySortMode.fromPrefKey("unknown_key"))
        assertEquals(LibrarySortMode.DEFAULT, LibrarySortMode.fromPrefKey(null))
        assertTrue(LibraryTrackSorter.parseReleaseTimestampMs("2026-04-12 08:30:00.123Z") > 0L)
    }
}
