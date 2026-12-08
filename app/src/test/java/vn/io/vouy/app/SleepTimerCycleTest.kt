package vn.io.vouy.app

import org.junit.Assert.assertEquals
import org.junit.Test
import vn.io.vouy.app.media.VouyAudioService

class SleepTimerCycleTest {

    @Test
    fun cyclesPresetsFromOffThrough60AndBackToOff() {
        val now = 1_700_000_000_000L
        assertEquals(15, VouyAudioService.nextSleepPresetMinutes(0L, now))
        assertEquals(30, VouyAudioService.nextSleepPresetMinutes(now + 15 * 60_000L, now))
        assertEquals(45, VouyAudioService.nextSleepPresetMinutes(now + 30 * 60_000L, now))
        assertEquals(60, VouyAudioService.nextSleepPresetMinutes(now + 45 * 60_000L, now))
        assertEquals(0, VouyAudioService.nextSleepPresetMinutes(now + 60 * 60_000L, now))
    }

    @Test
    fun midCountdownStepsUpToNextPresetCleanly() {
        val now = 1_700_000_000_000L
        // Còn 12 phút -> bấm thêm sẽ lên mốc 15p
        assertEquals(15, VouyAudioService.nextSleepPresetMinutes(now + 12 * 60_000L, now))
        // Còn 22 phút -> bấm thêm sẽ lên mốc 30p
        assertEquals(30, VouyAudioService.nextSleepPresetMinutes(now + 22 * 60_000L, now))
        // Đã hết hạn -> quay lại bắt đầu từ 15p
        assertEquals(15, VouyAudioService.nextSleepPresetMinutes(now - 5_000L, now))
    }
}
