package vn.io.vouy.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
}
