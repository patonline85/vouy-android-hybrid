package vn.io.vouy.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.io.vouy.app.download.DownloadFileNameResolver

class DownloadFileNameResolverTest {

    @Test
    fun parsesWerkzeugRfc5987VietnameseFilename() {
        val cd = "attachment; filename*=UTF-8''Tu%20Gi%E1%BB%AFa%20%C4%90%E1%BB%9Di%20Th%C6%B0%E1%BB%9Dng.mp4"
        val resolved = DownloadFileNameResolver.resolve(
            url = "https://d.vouy.io.vn/api/jobs/9a8b7c/file",
            contentDisposition = cd,
            mimeType = "video/mp4"
        )
        assertEquals("Tu Giữa Đời Thường.mp4", resolved)
    }

    @Test
    fun prefersRfc5987OverAsciiFallbackFilename() {
        val cd = "attachment; filename=\"Tu_Giua_Doi_Thuong.mp4\"; filename*=UTF-8''Tu%20Gi%E1%BB%AFa%20%C4%90%E1%BB%9Di%20Th%C6%B0%E1%BB%9Dng.mp4"
        val resolved = DownloadFileNameResolver.resolve(
            url = "https://d.vouy.io.vn/api/jobs/9a8b7c/file",
            contentDisposition = cd,
            mimeType = "video/mp4"
        )
        assertEquals("Tu Giữa Đời Thường.mp4", resolved)
    }

    @Test
    fun usesHtmlDownloadAttributeHintWhenHeaderEmpty() {
        val resolved = DownloadFileNameResolver.resolve(
            url = "https://d.vouy.io.vn/api/jobs/9a8b7c/file",
            contentDisposition = "",
            mimeType = "video/mp4",
            downloadAttrHint = "Pháp Thoại Đêm Khuya.mp4"
        )
        assertEquals("Pháp Thoại Đêm Khuya.mp4", resolved)
    }

    @Test
    fun prefersDownloadHintOverGenericFilenameInHeader() {
        val resolved = DownloadFileNameResolver.resolve(
            url = "https://d.vouy.io.vn/api/jobs/9a8b7c/file",
            contentDisposition = "attachment; filename=\"file.mp4\"",
            mimeType = "video/mp4",
            downloadAttrHint = "Bình An Giữa Đời.mp4"
        )
        assertEquals("Bình An Giữa Đời.mp4", resolved)
    }

    @Test
    fun parsesPlainQuotedContentDispositionAndSanitizesIllegalChars() {
        val resolved = DownloadFileNameResolver.resolve(
            url = "https://d.vouy.io.vn/api/jobs/1/file",
            contentDisposition = "attachment; filename=\"Phap:Thoai*2026?.mp3\"",
            mimeType = "audio/mpeg"
        )
        assertEquals("Phap_Thoai_2026_.mp3", resolved)
    }

    @Test
    fun avoidsGenericFileMp4FallbackWithTimestamp() {
        val resolved = DownloadFileNameResolver.resolve(
            url = "https://d.vouy.io.vn/api/jobs/9a8b7c/file",
            contentDisposition = "",
            mimeType = "video/mp4",
            downloadAttrHint = null,
            nowMillis = 1764830400000L
        )
        assertFalse(resolved.equals("file.mp4", ignoreCase = true))
        assertTrue(resolved.startsWith("VoUy_Video_"))
        assertTrue(resolved.endsWith(".mp4"))
    }

    @Test
    fun truncatesOverlongTitleWhilePreservingExtension() {
        val longTitle = "A".repeat(200) + ".mp4"
        val resolved = DownloadFileNameResolver.resolve(
            url = "https://d.vouy.io.vn/api/jobs/1/file",
            contentDisposition = "",
            mimeType = "video/mp4",
            downloadAttrHint = longTitle
        )
        assertTrue(resolved.length <= 120)
        assertTrue(resolved.endsWith(".mp4"))
    }

    @Test
    fun preservesPlusSignInRfc5987Filename() {
        val cd = "attachment; filename*=UTF-8''A%2BB%20C+D.mp3"
        val resolved = DownloadFileNameResolver.resolve(
            url = "https://vouy.io.vn/api/file",
            contentDisposition = cd,
            mimeType = "audio/mpeg"
        )
        assertEquals("A+B C+D.mp3", resolved)
    }
}
