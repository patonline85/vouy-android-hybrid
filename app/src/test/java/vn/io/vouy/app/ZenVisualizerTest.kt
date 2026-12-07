package vn.io.vouy.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.io.vouy.app.media.ZenAudioSpectrum
import vn.io.vouy.app.ui.ZenTopVisualizerView
import vn.io.vouy.app.ui.ZenVisualizerConfig
import vn.io.vouy.app.ui.ZenVisualizerStyle
import kotlin.math.PI
import kotlin.math.sin

class ZenVisualizerTest {

    @Test
    fun allTenBuddhistStylesAreUniqueAndDefaultIsLotusCrown() {
        val styles = ZenVisualizerStyle.entries
        assertEquals(10, styles.size)
        assertEquals(ZenVisualizerStyle.LOTUS_CROWN, ZenVisualizerStyle.DEFAULT)
        assertEquals("1. Liên Hoa Tỏa Sáng", ZenVisualizerStyle.DEFAULT.numberedLabel())

        val uniqueIds = styles.map { it.id }.toSet()
        assertEquals(10, uniqueIds.size)

        val uniqueNumbers = styles.map { it.indexNumber }.toSet()
        assertEquals((1..10).toSet(), uniqueNumbers)

        for (style in styles) {
            assertEquals(style, ZenVisualizerStyle.fromId(style.id))
            assertEquals(style, ZenVisualizerStyle.fromId(style.id.uppercase()))
        }
        assertEquals(ZenVisualizerStyle.LOTUS_CROWN, ZenVisualizerStyle.fromId(null))
        assertEquals(ZenVisualizerStyle.LOTUS_CROWN, ZenVisualizerStyle.fromId(""))
        assertEquals(ZenVisualizerStyle.LOTUS_CROWN, ZenVisualizerStyle.fromId("unknown_style"))
    }

    @Test
    fun autoDimAppliesOnlyOnBlogReadingAndAdminToolScreens() {
        val navBlogId = 100
        val navRadioId = 101
        val navHomeId = 102

        // Đọc Blog -> tự mờ nhẹ
        assertTrue(
            ZenVisualizerConfig.shouldAutoDim(
                autoDimEnabled = true,
                routeMode = "eco",
                routeHost = "blog.vouy.io.vn",
                selectedNavId = navBlogId,
                navBlogId = navBlogId,
                isLibraryVisible = false
            )
        )

        // Trang Quản trị / Phòng công cụ -> tự mờ nhẹ
        assertTrue(
            ZenVisualizerConfig.shouldAutoDim(
                autoDimEnabled = true,
                routeMode = "tool",
                routeHost = "vouy.io.vn",
                selectedNavId = navHomeId,
                navBlogId = navBlogId,
                isLibraryVisible = false
            )
        )

        // Radio -> hiển thị rõ 100%
        assertFalse(
            ZenVisualizerConfig.shouldAutoDim(
                autoDimEnabled = true,
                routeMode = "eco",
                routeHost = "radio.vouy.io.vn",
                selectedNavId = navRadioId,
                navBlogId = navBlogId,
                isLibraryVisible = false
            )
        )

        // Trang Chủ -> hiển thị rõ 100%
        assertFalse(
            ZenVisualizerConfig.shouldAutoDim(
                autoDimEnabled = true,
                routeMode = "home",
                routeHost = "vouy.io.vn",
                selectedNavId = navHomeId,
                navBlogId = navBlogId,
                isLibraryVisible = false
            )
        )

        // Thư Viện Ngoại Tuyến (dù trước đó đang ở Blog) -> hiển thị rõ 100%
        assertFalse(
            ZenVisualizerConfig.shouldAutoDim(
                autoDimEnabled = true,
                routeMode = "eco",
                routeHost = "blog.vouy.io.vn",
                selectedNavId = navBlogId,
                navBlogId = navBlogId,
                isLibraryVisible = true
            )
        )

        // Khi người dùng tắt tùy chọn tự mờ nhẹ -> không bao giờ mờ
        assertFalse(
            ZenVisualizerConfig.shouldAutoDim(
                autoDimEnabled = false,
                routeMode = "tool",
                routeHost = "blog.vouy.io.vn",
                selectedNavId = navBlogId,
                navBlogId = navBlogId,
                isLibraryVisible = false
            )
        )
    }

    @Test
    fun spectrumAnalyzerReturnsZeroOnSilence() {
        val silence = ShortArray(1024)
        val out = FloatArray(ZenAudioSpectrum.BAND_COUNT) { 0.5f }
        val master = ZenAudioSpectrum.computeBandsFromPcm16(
            samples = silence,
            sampleCount = silence.size,
            channelCount = 2,
            sampleRate = 44100,
            outBands = out
        )
        assertEquals(0f, master, 0.0001f)
        for (v in out) {
            assertEquals(0f, v, 0.0001f)
        }
    }

    @Test
    fun spectrumAnalyzerExtractsBoundedEnergyForSpeechAndBellTones() {
        val sampleRate = 44100
        val frames = 512
        val stereo = ShortArray(frames * 2)
        for (i in 0 until frames) {
            val t = i.toDouble() / sampleRate.toDouble()
            // Hợp âm mô phỏng giọng giảng (280Hz) + âm chuông nhẹ (1280Hz)
            val s = 0.55 * sin(2.0 * PI * 280.0 * t) + 0.35 * sin(2.0 * PI * 1280.0 * t)
            val pcm = (s * 24000.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            stereo[i * 2] = pcm
            stereo[i * 2 + 1] = pcm
        }

        val out = FloatArray(ZenAudioSpectrum.BAND_COUNT)
        val master = ZenAudioSpectrum.computeBandsFromPcm16(
            samples = stereo,
            sampleCount = stereo.size,
            channelCount = 2,
            sampleRate = sampleRate,
            outBands = out
        )

        assertTrue("Master energy should be positive for audible speech tone", master > 0.2f)
        assertTrue("Master energy must stay <= 1.0", master <= 1.0f)
        var maxBand = 0f
        for (v in out) {
            assertFalse("Band value must never be NaN", v.isNaN())
            assertFalse("Band value must never be Infinite", v.isInfinite())
            assertTrue("Band value must be in [0..1]", v in 0f..1f)
            if (v > maxBand) maxBand = v
        }
        assertTrue("At least one spectrum band should respond strongly", maxBand > 0.25f)
    }

    @Test
    fun spectrumAnalyzerClampsFullScaleLoudSignalSafely() {
        val loud = ShortArray(1024) { if (it % 2 == 0) Short.MAX_VALUE else Short.MIN_VALUE }
        val out = FloatArray(ZenAudioSpectrum.BAND_COUNT)
        val master = ZenAudioSpectrum.computeBandsFromPcm16(
            samples = loud,
            sampleCount = loud.size,
            channelCount = 1,
            sampleRate = 48000,
            outBands = out
        )
        assertTrue(master in 0f..1f)
        for (v in out) {
            assertTrue(v in 0f..1f)
        }
    }

    @Test
    fun safeSineArchNeverProducesNaNAtBoundaryEndpoints() {
        val exponents = floatArrayOf(0.65f, 0.7f, 0.85f, 1.1f)
        val inputs = floatArrayOf(-0.5f, 0f, 0.25f, 0.5f, 0.75f, 1.0f, 1.5f, Float.NaN, Float.POSITIVE_INFINITY)
        for (exp in exponents) {
            for (r in inputs) {
                val res = ZenTopVisualizerView.safeSineArch(r, exp)
                assertFalse("safeSineArch($r, $exp) must never be NaN", res.isNaN())
                assertFalse("safeSineArch($r, $exp) must never be Infinite", res.isInfinite())
                assertTrue("safeSineArch($r, $exp) must be in [0..1]", res in 0f..1f)
            }
            // Kiểm chứng đặc biệt tại r = 1.0f (từng gây lỗi NaN trên mẫu 10 Sóng Tơ) và đỉnh giữa r = 0.5f
            assertEquals(0f, ZenTopVisualizerView.safeSineArch(1.0f, exp), 0.0001f)
            assertEquals(1f, ZenTopVisualizerView.safeSineArch(0.5f, exp), 0.0001f)
        }
    }
}
