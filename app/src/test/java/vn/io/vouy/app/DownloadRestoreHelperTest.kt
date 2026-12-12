package vn.io.vouy.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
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
}
