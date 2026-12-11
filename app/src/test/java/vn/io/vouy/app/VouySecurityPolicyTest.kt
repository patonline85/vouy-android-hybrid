package vn.io.vouy.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.io.vouy.app.security.VouySecurityPolicy
import java.io.File

class VouySecurityPolicyTest {

    @Test
    fun trustedVouyHttpsUrl_acceptsOnlyHttpsVouyHosts() {
        assertTrue(VouySecurityPolicy.isTrustedVouyHttpsUrl("https://vouy.io.vn/"))
        assertTrue(VouySecurityPolicy.isTrustedVouyHttpsUrl("https://radio.vouy.io.vn/?track=1"))
        assertTrue(VouySecurityPolicy.isTrustedVouyHttpsUrl("https://d.vouy.io.vn/api/jobs/1/file"))

        assertFalse(VouySecurityPolicy.isTrustedVouyHttpsUrl("http://vouy.io.vn/"))
        assertFalse(VouySecurityPolicy.isTrustedVouyHttpsUrl("https://evil-vouy.io.vn/"))
        assertFalse(VouySecurityPolicy.isTrustedVouyHttpsUrl("https://vouy.io.vn.attacker.com/"))
        assertFalse(VouySecurityPolicy.isTrustedVouyHttpsUrl("https://vouy.io.vn@attacker.com/"))
        assertFalse(VouySecurityPolicy.isTrustedVouyHttpsUrl("javascript:alert(1)"))
    }

    @Test
    fun trustedUpdateApkUrl_locksToOfficialHttpsHosts() {
        assertTrue(VouySecurityPolicy.isTrustedUpdateApkUrl("https://dl.vouy.io.vn/VoUy-Android-v2.4.23.apk"))
        assertTrue(VouySecurityPolicy.isTrustedUpdateApkUrl("https://github.com/patonline85/vouy-android-hybrid/releases/download/v2.4.23/app.apk"))
        assertTrue(VouySecurityPolicy.isTrustedUpdateApkUrl("https://objects.githubusercontent.com/file.apk"))

        assertFalse(VouySecurityPolicy.isTrustedUpdateApkUrl("http://dl.vouy.io.vn/VoUy-Android-v2.4.23.apk"))
        assertFalse(VouySecurityPolicy.isTrustedUpdateApkUrl("https://dl.vouy.io.vn.evil.com/app.apk"))
        assertFalse(VouySecurityPolicy.isTrustedUpdateApkUrl("https://evil.com/VoUy-Android-v9.9.9.apk"))
    }

    @Test
    fun socialExternalHost_usesExactOrSubdomainSuffixMatch() {
        assertTrue(VouySecurityPolicy.isSocialExternalHost("t.me"))
        assertTrue(VouySecurityPolicy.isSocialExternalHost("m.facebook.com"))
        assertTrue(VouySecurityPolicy.isSocialExternalHost("www.youtube.com"))
        assertTrue(VouySecurityPolicy.isSocialExternalHost("youtu.be"))
        assertTrue(VouySecurityPolicy.isSocialExternalHost("vm.tiktok.com"))
        assertTrue(VouySecurityPolicy.isSocialExternalHost("zalo.me"))

        assertFalse(VouySecurityPolicy.isSocialExternalHost("evil-t.me.attacker.com"))
        assertFalse(VouySecurityPolicy.isSocialExternalHost("notfacebook.com"))
        assertFalse(VouySecurityPolicy.isSocialExternalHost("facebook.com.phish.net"))
    }

    @Test
    fun classifyExternalScheme_allowsKnownAppsAndBlocksDangerousSchemes() {
        assertEquals(VouySecurityPolicy.ExternalSchemeAction.ALLOW_VIEW_INTENT, VouySecurityPolicy.classifyExternalScheme("tel"))
        assertEquals(VouySecurityPolicy.ExternalSchemeAction.ALLOW_VIEW_INTENT, VouySecurityPolicy.classifyExternalScheme("mailto"))
        assertEquals(VouySecurityPolicy.ExternalSchemeAction.ALLOW_VIEW_INTENT, VouySecurityPolicy.classifyExternalScheme("tg"))
        assertEquals(VouySecurityPolicy.ExternalSchemeAction.ALLOW_VIEW_INTENT, VouySecurityPolicy.classifyExternalScheme("zalo"))
        assertEquals(VouySecurityPolicy.ExternalSchemeAction.ALLOW_VIEW_INTENT, VouySecurityPolicy.classifyExternalScheme("fb"))
        assertEquals(VouySecurityPolicy.ExternalSchemeAction.PARSE_INTENT_SCHEME, VouySecurityPolicy.classifyExternalScheme("intent"))

        assertEquals(VouySecurityPolicy.ExternalSchemeAction.BLOCK, VouySecurityPolicy.classifyExternalScheme("file"))
        assertEquals(VouySecurityPolicy.ExternalSchemeAction.BLOCK, VouySecurityPolicy.classifyExternalScheme("content"))
        assertEquals(VouySecurityPolicy.ExternalSchemeAction.BLOCK, VouySecurityPolicy.classifyExternalScheme("javascript"))
        assertEquals(VouySecurityPolicy.ExternalSchemeAction.BLOCK, VouySecurityPolicy.classifyExternalScheme("android-app"))
        assertEquals(VouySecurityPolicy.ExternalSchemeAction.BLOCK, VouySecurityPolicy.classifyExternalScheme("unknown-custom"))
    }

    @Test
    fun sanitizeFileNameSegment_blocksDotAndPathTraversalWhilePreservingVietnamese() {
        assertEquals("fallback", VouySecurityPolicy.sanitizeFileNameSegment("..", "fallback"))
        assertEquals("fallback", VouySecurityPolicy.sanitizeFileNameSegment(".", "fallback"))
        assertEquals("fallback", VouySecurityPolicy.sanitizeFileNameSegment("... ", "fallback"))
        assertEquals("secret.mp4", VouySecurityPolicy.sanitizeFileNameSegment("../../secret.mp4", "fallback"))
        assertEquals("secret.mp4", VouySecurityPolicy.sanitizeFileNameSegment("..\\..\\secret.mp4", "fallback"))
        assertEquals("hidden", VouySecurityPolicy.sanitizeFileNameSegment(".hidden", "fallback"))
        assertEquals("Pháp Thoại Bình An.mp3", VouySecurityPolicy.sanitizeFileNameSegment("Pháp Thoại Bình An.mp3", "fallback"))
    }

    @Test
    fun snapshotGuards_rejectTraversalAndCaptivePortalHtmlForJsCss() {
        assertTrue(VouySecurityPolicy.isSafeSnapshotFileName("android-bridge.js"))
        assertFalse(VouySecurityPolicy.isSafeSnapshotFileName("../secret.txt"))
        assertFalse(VouySecurityPolicy.isSafeSnapshotFileName(".env"))

        assertTrue(VouySecurityPolicy.isExpectedSnapshotContentType("index.html", "text/html; charset=utf-8"))
        assertTrue(VouySecurityPolicy.isExpectedSnapshotContentType("vouy-theme.css", "text/css; charset=utf-8"))
        assertTrue(VouySecurityPolicy.isExpectedSnapshotContentType("android-bridge.js", "application/javascript; charset=utf-8"))
        assertTrue(VouySecurityPolicy.isExpectedSnapshotContentType("android-bridge.js", "text/javascript"))

        assertFalse(VouySecurityPolicy.isExpectedSnapshotContentType("android-bridge.js", "text/html; charset=utf-8"))
        assertFalse(VouySecurityPolicy.isExpectedSnapshotContentType("vouy-theme.css", "text/html"))
        assertTrue(VouySecurityPolicy.isExpectedSnapshotContentType("2026.txt", "text/plain; charset=utf-8"))
        assertFalse(VouySecurityPolicy.isExpectedSnapshotContentType("2026.txt", "text/html; charset=utf-8"))

        assertTrue(VouySecurityPolicy.isSafeSnapshotRelativePath("lich/index.html"))
        assertTrue(VouySecurityPolicy.isSafeSnapshotRelativePath("niemkinh/index.html"))
        assertTrue(VouySecurityPolicy.isSafeSnapshotRelativePath("kinhvan/kv-html/Chú Đại Bi.html"))
        assertFalse(VouySecurityPolicy.isSafeSnapshotRelativePath("/lich/index.html"))
        assertFalse(VouySecurityPolicy.isSafeSnapshotRelativePath("lich/index.html/"))
        assertFalse(VouySecurityPolicy.isSafeSnapshotRelativePath("kinhvan/../../secret.html"))
        assertFalse(VouySecurityPolicy.isSafeSnapshotRelativePath("kinhvan\\.secret"))
        assertFalse(VouySecurityPolicy.isSafeSnapshotRelativePath("kinhvan/.hidden.html"))
    }

    @Test
    fun isChildInsideDirectory_blocksParentEscape() {
        val baseDir = File(System.getProperty("java.io.tmpdir"), "vouy_sec_test_dir").apply { mkdirs() }
        val inside = File(baseDir, "video.mp4")
        val escaped = File(baseDir, "../outside.mp4")
        assertTrue(VouySecurityPolicy.isChildInsideDirectory(baseDir, inside))
        assertFalse(VouySecurityPolicy.isChildInsideDirectory(baseDir, escaped))
        baseDir.delete()
    }

    @Test
    fun authTargetAndHtmlEscaping_workAsExpected() {
        assertEquals("niemkinh", VouySecurityPolicy.sanitizeAuthTarget("  NiemKinh "))
        assertEquals("vouy", VouySecurityPolicy.sanitizeAuthTarget("vouy"))
        assertEquals("vouy", VouySecurityPolicy.sanitizeAuthTarget("attacker"))
        assertEquals("&lt;script&gt;&quot;a&quot;&#39;&amp;", VouySecurityPolicy.escapeHtml("<script>\"a\"'&"))
    }
}
