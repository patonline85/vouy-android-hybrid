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
    fun continuationTail_continuesFromTrack9ToTrack10ThenLoopsBackToTrack1OfSameCategory() {
        val nhacList = (1..10).map { track("N$it", "nhac-phat-giao") }
        val tail = PlaylistContinuityHelper.buildCategoryContinuationTail("N9", nhacList)

        assertEquals(10, tail.size)
        // Ngay sau N9 là bài kế tiếp N10, và ngay sau N10 (bài cuối) tự quay lại N1 (bài đầu danh mục)
        assertEquals(listOf("N10", "N1", "N2", "N3", "N4", "N5", "N6", "N7", "N8", "N9"), tail.map { it.id })
    }

    @Test
    fun continuationTail_whenTrack9IsAlreadyLastInCategory_startsAtFirstTrack() {
        val nhacList = (1..10).map { track("N$it", "nhac-phat-giao") }
        val tail = PlaylistContinuityHelper.buildCategoryContinuationTail("N10", nhacList)

        assertEquals(listOf("N1", "N2", "N3", "N4", "N5", "N6", "N7", "N8", "N9", "N10"), tail.map { it.id })
    }

    @Test
    fun unifiedOfflineLaunchPlan_followsLatest9AndCategoryTailWhenTrackInLatest9() {
        val latest9 = listOf(
            track("L1", "phap-thoai"),
            track("L2", "nhac-phat-giao"),
            track("L3", "phat-phap-trong-doi-song"),
            track("L4", "phap-thoai"),
            track("L5", "nhac-phat-giao"),
            track("L6", "phap-thoai"),
            track("L7", "phat-phap-trong-doi-song"),
            track("L8", "phap-thoai"),
            track("N9", "nhac-phat-giao")
        )
        val nhacCategory = (1..10).map { track("N$it", "nhac-phat-giao") }
        val downloaded = listOf(track("L2", "nhac-phat-giao"), track("N9", "nhac-phat-giao"))

        val plan = PlaylistContinuityHelper.buildUnifiedOfflineLaunchPlan(
            clickedTrack = downloaded[0], // L2
            downloadedTracks = downloaded,
            latest9 = latest9,
            categoryOfLatest9Last = nhacCategory,
            categoryOfClicked = nhacCategory
        )

        assertTrue(plan.isLatestPrefixMode)
        assertEquals(1, plan.startIndex) // L2 ở vị trí 1 trong danh sách 9 bài mới nhất
        assertEquals(latest9.map { it.id }, plan.initialTracks.map { it.id })
        assertEquals("N10", plan.continuationTail[0].id)
        assertEquals("N1", plan.continuationTail[1].id)
    }

    @Test
    fun unifiedOfflineLaunchPlan_followsCategoryWhenNotInLatest9AndFallsBackOffline() {
        val latest9 = (1..9).map { track("L$it", "phap-thoai") }
        val nhacCategory = (1..5).map { track("N$it", "nhac-phat-giao") }
        val downloaded = listOf(track("N3", "nhac-phat-giao"), track("N5", "nhac-phat-giao"))

        // Online: theo danh mục Nhạc Phật Giáo
        val onlinePlan = PlaylistContinuityHelper.buildUnifiedOfflineLaunchPlan(
            clickedTrack = downloaded[0],
            downloadedTracks = downloaded,
            latest9 = latest9,
            categoryOfLatest9Last = emptyList(),
            categoryOfClicked = nhacCategory
        )
        assertFalse(onlinePlan.isLatestPrefixMode)
        assertEquals(2, onlinePlan.startIndex)
        assertEquals(listOf("N1", "N2", "N3", "N4", "N5"), onlinePlan.initialTracks.map { it.id })

        // Offline: quay về danh sách đã tải về
        val offlinePlan = PlaylistContinuityHelper.buildUnifiedOfflineLaunchPlan(
            clickedTrack = downloaded[1],
            downloadedTracks = downloaded,
            latest9 = emptyList(),
            categoryOfLatest9Last = emptyList(),
            categoryOfClicked = emptyList()
        )
        assertFalse(offlinePlan.isLatestPrefixMode)
        assertEquals(1, offlinePlan.startIndex)
        assertEquals(listOf("N3", "N5"), offlinePlan.initialTracks.map { it.id })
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
