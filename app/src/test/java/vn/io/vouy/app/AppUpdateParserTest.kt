package vn.io.vouy.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.io.vouy.app.update.AppUpdateManager

class AppUpdateParserTest {

    @Test
    fun parseLatestApkFromCloudflareHtml_picksHighestNumericVersion() {
        val sampleHtml = """
            <!DOCTYPE html>
            <html lang="vi">
            <body>
              <h1>Danh sách file tải xuống</h1>
              <ul>
                <li>
                  <a href="/VoUy-Android-v2.2.9.apk" download>
                    <span class="name">📦 VoUy-Android-v2.2.9.apk</span>
                    <span class="size">5.08 MB</span>
                  </a>
                </li>
                <li>
                  <a href="/VoUy-Android-v2.2.10.apk" download>
                    <span class="name">📦 VoUy-Android-v2.2.10.apk</span>
                    <span class="size">5.12 MB</span>
                  </a>
                </li>
                <li>
                  <a href="/VoUy-Android-v2.3.1.apk" download>
                    <span class="name">📦 VoUy-Android-v2.3.1.apk</span>
                    <span class="size">5.25 MB</span>
                  </a>
                </li>
              </ul>
            </body>
            </html>
        """.trimIndent()

        val latest = AppUpdateManager.parseLatestApkFromHtml(sampleHtml)
        assertNotNull(latest)
        assertEquals("2.3.1", latest!!.versionName)
        assertEquals("https://dl.vouy.io.vn/VoUy-Android-v2.3.1.apk", latest.downloadUrl)
        assertEquals("VoUy-Android-v2.3.1.apk", latest.fileName)
        assertEquals("5.25 MB", latest.sizeLabel)
    }

    @Test
    fun compareVersions_handlesNumericSemVerCorrectly() {
        assertTrue(AppUpdateManager.compareVersions("2.2.10", "2.2.9") > 0)
        assertTrue(AppUpdateManager.compareVersions("2.3.0", "2.2.10") > 0)
        assertEquals(0, AppUpdateManager.compareVersions("2.3.1", "2.3.1-debug"))
        assertTrue(AppUpdateManager.compareVersions("2.2.8", "2.3.0") < 0)
    }

    @Test
    fun parseLatestApkFromHtml_ignoresUntrustedHostsAndCleartextHttp() {
        val mixedHtml = """
            <ul>
              <li><a href="https://evil.example/VoUy-Android-v9.9.9.apk">Fake</a></li>
              <li><a href="http://dl.vouy.io.vn/VoUy-Android-v8.8.8.apk">Cleartext</a></li>
              <li><a href="/VoUy-Android-v2.4.23.apk">Official</a></li>
            </ul>
        """.trimIndent()

        val latest = AppUpdateManager.parseLatestApkFromHtml(mixedHtml)
        assertNotNull(latest)
        assertEquals("2.4.23", latest!!.versionName)
        assertEquals("https://dl.vouy.io.vn/VoUy-Android-v2.4.23.apk", latest.downloadUrl)
    }

    @Test
    fun parseOptionalLatestJson_rejectsUntrustedHostAndParsesSha256() {
        val badJson = """{"version":"9.9.9","apkUrl":"https://attacker.example/fake.apk"}"""
        assertNull(AppUpdateManager.parseOptionalLatestJson(badJson))

        val validSha = "a".repeat(64)
        val goodJson = """{"version":"2.4.23","apkUrl":"/VoUy-Android-v2.4.23.apk","sha256":"$validSha"}"""
        val parsed = AppUpdateManager.parseOptionalLatestJson(goodJson)
        assertNotNull(parsed)
        assertEquals("https://dl.vouy.io.vn/VoUy-Android-v2.4.23.apk", parsed!!.downloadUrl)
        assertEquals(validSha.uppercase(), parsed.sha256)
    }

    @Test
    fun parseAdminStagingStatusJson_parsesPublicAndStagingAndRejectsUntrusted() {
        val validJson = """
            {
              "success": true,
              "publicLatest": {
                "version": "2.4.27",
                "fileName": "VoUy-Android-v2.4.27.apk",
                "apkUrl": "https://dl.vouy.io.vn/VoUy-Android-v2.4.27.apk",
                "size": "5.18 MB",
                "isStaging": false
              },
              "stagingLatest": {
                "version": "2.4.28",
                "fileName": "VoUy-Android-v2.4.28.apk",
                "apkUrl": "https://dl.vouy.io.vn/admin/staging/download/VoUy-Android-v2.4.28.apk",
                "size": "5.21 MB",
                "isStaging": true
              }
            }
        """.trimIndent()

        val status = AppUpdateManager.parseAdminStagingStatusJson(validJson)
        assertNotNull(status)
        assertEquals("2.4.27", status!!.publicLatest?.versionName)
        assertEquals(false, status.publicLatest?.isStaging)
        assertEquals("2.4.28", status.stagingLatest?.versionName)
        assertEquals(true, status.stagingLatest?.isStaging)
        assertEquals(
            "https://dl.vouy.io.vn/admin/staging/download/VoUy-Android-v2.4.28.apk",
            status.stagingLatest?.downloadUrl
        )

        val untrustedJson = """
            {
              "success": true,
              "publicLatest": null,
              "stagingLatest": {
                "version": "9.9.9",
                "fileName": "evil.apk",
                "apkUrl": "https://evil.example/evil.apk"
              }
            }
        """.trimIndent()
        val filtered = AppUpdateManager.parseAdminStagingStatusJson(untrustedJson)
        assertNotNull(filtered)
        assertNull(filtered!!.stagingLatest)

        val failedJson = """{"success": false, "error": "Unauthorized"}"""
        assertNull(AppUpdateManager.parseAdminStagingStatusJson(failedJson))
    }
}
