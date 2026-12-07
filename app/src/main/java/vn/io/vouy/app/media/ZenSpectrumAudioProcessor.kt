package vn.io.vouy.app.media

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/**
 * Media3 AudioProcessor dạng pass-through (giữ nguyên âm thanh 100% nguyên bản):
 *  - Đọc mẫu PCM 16-bit hoặc Float trực tiếp bên trong pipeline ExoPlayer.
 *  - Truyền sang [ZenAudioSpectrum] khi màn hình đang bật & Visualizer được bật.
 *  - Không làm méo tiếng, không thay đổi tốc độ phát hay hiệu ứng âm thanh, không cần quyền Micro.
 */
@UnstableApi
class ZenSpectrumAudioProcessor : BaseAudioProcessor() {

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT -> inputAudioFormat
            else -> AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        // Chỉ trích xuất phổ khi UI đang hiển thị Visualizer -> tiết kiệm 100% CPU khi tắt màn hình / tạm dừng
        if (ZenAudioSpectrum.isAnalysisActive) {
            val fmt = inputAudioFormat
            when (fmt.encoding) {
                C.ENCODING_PCM_16BIT -> ZenAudioSpectrum.submitPcm16(inputBuffer, fmt.channelCount, fmt.sampleRate)
                C.ENCODING_PCM_FLOAT -> ZenAudioSpectrum.submitPcmFloat(inputBuffer, fmt.channelCount, fmt.sampleRate)
            }
        }

        // Chuyển nguyên vẹn toàn bộ byte âm thanh xuống AudioTrack
        val out = replaceOutputBuffer(remaining)
        out.put(inputBuffer)
        out.flip()
    }

    override fun onFlush() {
        ZenAudioSpectrum.clear()
    }

    override fun onReset() {
        ZenAudioSpectrum.clear()
    }
}
