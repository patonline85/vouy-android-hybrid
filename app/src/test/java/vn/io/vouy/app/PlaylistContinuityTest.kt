package vn.io.vouy.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.io.vouy.app.data.AudioTrack
import vn.io.vouy.app.media.PlaylistContinuityHelper

class PlaylistContinuityTest {

    private fun track(id: String, cat: String) = AudioTrack(
        id = id,
        title = "Bài $id",
        category = cat,
        categoryName = cat,
        remoteUrl = "https://cms.vouy.io.vn/api/files/playlist/$id/$id.mp3"
    )

    @Test
    fun continuationTail_skipsAlreadyPlayedLatestTracksAndStartsAtFirstTrackOfCategory() {
        // Kịch bản thực tế CMS: danh mục phap-thoai xếp +created [P1..P31],
        // trong đó P31 (#3), P30 (#7), P29 (#8), P28 (#9) đều đã nằm trong 9 bài mới nhất.
        val phapThoaiList = (1..31).map { track("P$it", "phap-thoai") }
        val latest9Ids = setOf("N23", "N22", "P31", "N21", "N20", "D6", "P30", "P29", "P28")

        val tail = PlaylistContinuityHelper.buildCategoryContinuationTail(
            lastTrackId = "P28",
            categoryTracks = phapThoaiList,
            alreadyPlayedIds = latest9Ids
        )

        assertEquals(31, tail.size)
        // Phải BỎ QUA P29/P30/P31 (không phát ngược lại danh sách 9 bài mới nhất)
        // và nhảy thẳng về bài ĐẦU TIÊN (P1) của danh mục phap-thoai!
        assertEquals("P1", tail[0].id)
        assertEquals("P2", tail[1].id)
        assertEquals("P31", tail.last().id)
    }

    @Test
    fun continuationTail_playsNextUnplayedTrackThenWrapsToFirstTrackOfCategory() {
        val nhacList = (1..10).map { track("N$it", "nhac-phat-giao") }
        val alreadyPlayed = setOf("N9") // N10 chưa phát

        val tail = PlaylistContinuityHelper.buildCategoryContinuationTail(
            lastTrackId = "N9",
            categoryTracks = nhacList,
            alreadyPlayedIds = alreadyPlayed
        )

        assertEquals(listOf("N10", "N1", "N2", "N3", "N4", "N5", "N6", "N7", "N8", "N9"), tail.map { it.id })
    }

    @Test
    fun continuationTail_whenTrack9IsAlreadyLastInCategory_startsAtFirstTrack() {
        val nhacList = (1..10).map { track("N$it", "nhac-phat-giao") }
        val tail = PlaylistContinuityHelper.buildCategoryContinuationTail(
            lastTrackId = "N10",
            categoryTracks = nhacList,
            alreadyPlayedIds = setOf("N10")
        )

        assertEquals(listOf("N1", "N2", "N3", "N4", "N5", "N6", "N7", "N8", "N9", "N10"), tail.map { it.id })
    }

    @Test
    fun priorityDownloadedPlaylistPlan_playsFullDownloadedPlaylistFirstThenContinuesCategoryOnline() {
        val nhacCategory = (1..10).map { track("N$it", "nhac-phat-giao") }
        val customPlaylist = listOf(
            track("D1", "phap-thoai"),
            track("N9", "nhac-phat-giao"),
            track("N10", "nhac-phat-giao")
        )

        // Online: ưu tiên cao nhất là phát trọn playlist đã tải [D1, N9, N10],
        // CHỈ sau khi hết N10 mới chuyển sang bài đầu tiên (N1) của danh mục Nhạc Phật Giáo!
        val onlinePlan = PlaylistContinuityHelper.buildPriorityDownloadedPlaylistPlan(
            clickedTrack = customPlaylist[0],
            downloadedPlaylist = customPlaylist,
            categoryOfLastTrack = nhacCategory
        )

        assertTrue(onlinePlan.isLatestPrefixMode)
        assertEquals(0, onlinePlan.startIndex)
        assertEquals(listOf("D1", "N9", "N10"), onlinePlan.initialTracks.map { it.id })
        assertEquals("N1", onlinePlan.continuationTail[0].id)
        assertEquals(10, onlinePlan.continuationTail.size)

        // Offline: phát trọn playlist đã tải và tự lặp vòng (không có đuôi CMS)
        val offlinePlan = PlaylistContinuityHelper.buildPriorityDownloadedPlaylistPlan(
            clickedTrack = customPlaylist[1],
            downloadedPlaylist = customPlaylist,
            categoryOfLastTrack = emptyList()
        )
        assertFalse(offlinePlan.isLatestPrefixMode)
        assertEquals(1, offlinePlan.startIndex)
        assertEquals(listOf("D1", "N9", "N10"), offlinePlan.initialTracks.map { it.id })
        assertTrue(offlinePlan.continuationTail.isEmpty())
    }

    @Test
    fun inferIsLatestMode_handlesExplicitAndMixedFallback() {
        val mixed = listOf(track("A", "phap-thoai"), track("B", "nhac-phat-giao"))
        val sameCat = listOf(track("A", "nhac-phat-giao"), track("B", "nhac-phat-giao"))

        assertTrue(PlaylistContinuityHelper.inferIsLatestMode("latest", sameCat))
        assertFalse(PlaylistContinuityHelper.inferIsLatestMode("category", mixed))
        assertTrue(PlaylistContinuityHelper.inferIsLatestMode("", mixed))
        assertFalse(PlaylistContinuityHelper.inferIsLatestMode("", sameCat))
    }

    @Test
    fun parseRecordsJson_parsesPocketBasePlaylistCleanly() {
        val json = """
            {
              "items": [
                {"id":"abc1","title":"Nhạc Thiền","category":"nhac-phat-giao","audio":"nhac.mp3","duration":"05:10","created":"2026-12-01"},
                {"id":"bad","title":"No Audio","category":"nhac-phat-giao","audio":""}
              ]
            }
        """.trimIndent()
        val parsed = PlaylistContinuityHelper.parseRecordsJson(json)
        assertEquals(1, parsed.size)
        assertEquals("abc1", parsed[0].id)
        assertEquals("Nhạc Phật Giáo", parsed[0].categoryName)
        assertEquals("https://cms.vouy.io.vn/api/files/playlist/abc1/nhac.mp3", parsed[0].remoteUrl)
    }
}
