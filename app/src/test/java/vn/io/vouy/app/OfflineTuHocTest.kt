package vn.io.vouy.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.io.vouy.app.data.OfflineSnapshotStore
import java.io.File

class OfflineTuHocTest {

    @Test
    fun extractKinhVanFilenames_parsesScriptureListAndFiltersUnsafeEntries() {
        val sampleHtml = """
            <script>
            const scriptures = [
                { id: 'chu-dai-bi', name: 'Chú Đại Bi', filename: 'Chú Đại Bi.html' },
                { id: 'tam-kinh', name: 'Tâm Kinh', filename: 'Tâm Kinh.html' },
                { id: 'dup', name: 'Tâm Kinh', filename: 'Tâm Kinh.html' },
                { id: 'bad1', name: 'Bad', filename: '../evil.html' },
                { id: 'bad2', name: 'Bad2', filename: 'sub/test.html' }
            ];
            </script>
        """.trimIndent()

        val extracted = OfflineSnapshotStore.extractKinhVanFilenames(sampleHtml)
        assertEquals(listOf("Chú Đại Bi.html", "Tâm Kinh.html"), extracted)
    }

    @Test
    fun extractKinhVanFilenames_fromLiveAssetsIndexMatchesBundledKvHtmlFiles() {
        val assetsRoot = findOfflineBundleRoot()
        val indexFile = File(assetsRoot, "kinhvan/index.html")
        val kvDir = File(assetsRoot, "kinhvan/kv-html")
        assertTrue("kinhvan/index.html phải tồn tại trong offline_bundle", indexFile.isFile)
        assertTrue("kinhvan/kv-html phải tồn tại trong offline_bundle", kvDir.isDirectory)

        val parsed = OfflineSnapshotStore.extractKinhVanFilenames(indexFile.readText(Charsets.UTF_8))
        assertTrue("Phải phân tích được ít nhất 10 bài kinh", parsed.size >= 10)

        val bundledKeys = kvDir.listFiles().orEmpty()
            .filter { it.isFile }
            .map { OfflineSnapshotStore.normalizeLookupKey(it.name) }
            .toSet()

        parsed.forEach { declaredName ->
            val key = OfflineSnapshotStore.normalizeLookupKey(declaredName)
            assertTrue("Thiếu file kinh văn offline cho '$declaredName'", key in bundledKeys)
        }
    }

    @Test
    fun normalizeLookupKey_unifiesVietnameseCaseAndUnicodeNormalization() {
        val nfcUpper = "Chú Đại Bi.html"
        val nfdLower = "chu\u0301 \u0111a\u0323i bi.html"
        assertEquals(
            OfflineSnapshotStore.normalizeLookupKey(nfcUpper),
            OfflineSnapshotStore.normalizeLookupKey(nfdLower)
        )
    }

    private fun findOfflineBundleRoot(): File {
        val candidates = listOf(
            File("src/main/assets/offline_bundle"),
            File("app/src/main/assets/offline_bundle")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Không tìm thấy thư mục offline_bundle từ ${File(".").absolutePath}")
    }
}
