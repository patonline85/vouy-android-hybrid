package vn.io.vouy.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.io.vouy.app.data.AudioTrack
import vn.io.vouy.app.download.DownloadRepository

class DownloadRestoreHelperTest {

    @Test
    fun isSupportedAudioFileName_acceptsValidAudioAndRejectsOthers() {
        assertTrue(DownloadRepository.isSupportedAudioFileName("Pháp Thoại.mp3"))
        assertTrue(DownloadRepository.isSupportedAudioFileName("Bai_Giang.M4A"))
        assertTrue(DownloadRepository.isSupportedAudioFileName("nhac.flac"))
        assertTrue(DownloadRepository.isSupportedAudioFileName("audio.ogg"))

        assertFalse(DownloadRepository.isSupportedAudioFileName("notes.txt"))
        assertFalse(DownloadRepository.isSupportedAudioFileName("video.mp4"))
        assertFalse(DownloadRepository.isSupportedAudioFileName("noextension"))
    }

    @Test
    fun formatDurationMs_handlesMinutesAndHours() {
        assertEquals("", DownloadRepository.formatDurationMs(0L))
        assertEquals("", DownloadRepository.formatDurationMs(-500L))
        assertEquals("03:45", DownloadRepository.formatDurationMs(225_000L))
        assertEquals("1:02:05", DownloadRepository.formatDurationMs(3_725_000L))
    }

    @Test
    fun cleanRestoredTitle_prefersReadableFileNameAndNormalizesNfc() {
        assertEquals(
            "Tránh Xa Nhân Quả Là Thượng Sách",
            DownloadRepository.cleanRestoredTitle("Tránh Xa Nhân Quả Là Thượng Sách.mp3", "12345")
        )
        assertEquals(
            "Khai Thị Mùa Hạ",
            DownloadRepository.cleanRestoredTitle("123456.mp3", "Khai Thị Mùa Hạ")
        )
        val decomposed = "Tra\u0301nh Xa.mp3"
        assertEquals("Tránh Xa", DownloadRepository.cleanRestoredTitle(decomposed, ""))
    }

    @Test
    fun dedupSignatureAndTrackId_areDeterministicAndPreventDuplicates() {
        val sigA = DownloadRepository.buildDedupSignature("Bai  Phap - 01", 1_024_100L)
        val sigB = DownloadRepository.buildDedupSignature("bai phap 01", 1_024_500L)
        assertEquals(sigA, sigB)

        val id1 = DownloadRepository.buildRestoredTrackId("content://media/external/audio/media/42")
        val id2 = DownloadRepository.buildRestoredTrackId("content://media/external/audio/media/42")
        val id3 = DownloadRepository.buildRestoredTrackId("content://media/external/audio/media/43")
        assertTrue(id1.startsWith("local_"))
        assertEquals(id1, id2)
        assertNotEquals(id1, id3)
    }

    @Test
    fun inferCategoryFromFolderName_mapsAllBuiltInCategories() {
        assertEquals(
            "nhac-phat-giao" to "Nhạc Phật Giáo",
            DownloadRepository.inferCategoryFromFolderName(
                DownloadRepository.extractSubFolderAfterVoUy("Music/VoUy/Nhac Phat Giao/")
            )
        )
        assertEquals(
            "phat-phap-trong-doi-song" to "Phật Pháp trong Đời Sống",
            DownloadRepository.inferCategoryFromFolderName("Phat Phap Doi Song")
        )
        assertEquals(
            "phap-thoai" to "Trích Đoạn Pháp Thoại",
            DownloadRepository.inferCategoryFromFolderName("Trich Doan Phap Thoai")
        )
    }

    @Test
    fun matchRestoredTrackToCms_matchesSanitizedTruncatedAndDuplicateSuffixTitles() {
        val cms = listOf(
            AudioTrack(
                id = "rec_nhac_01",
                title = "Nhạc Thiền: Tĩnh Tâm An Lạc / Buổi Tối",
                category = "nhac-phat-giao",
                categoryName = "Nhạc Phật Giáo",
                remoteUrl = "https://cms.vouy.io.vn/api/files/playlist/rec_nhac_01/nhac_thien.mp3"
            )
        )
        val restored = AudioTrack(
            id = "local_abc123",
            title = "Nhạc Thiền_ Tĩnh Tâm An Lạc _ Buổi Tối (1)",
            category = DownloadRepository.CATEGORY_RESTORED_LOCAL,
            categoryName = "Pháp Thoại Đã Tải",
            localPath = "content://media/external/audio/media/99"
        )
        val matched = DownloadRepository.matchRestoredTrackToCms(restored, cms)
        assertEquals("rec_nhac_01", matched?.id)
        assertEquals("nhac-phat-giao", matched?.category)
    }
}