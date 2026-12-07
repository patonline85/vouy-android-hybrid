package vn.io.vouy.app.media

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Bộ phân tích phổ âm thanh siêu nhẹ chạy nội bộ trực tiếp từ luồng PCM của Media3 ExoPlayer:
 *  - KHÔNG cần quyền Micro (RECORD_AUDIO) — an toàn riêng tư & chuẩn Google Play Store.
 *  - Chỉ tính toán khi màn hình đang bật và Visualizer đang hiển thị ([isAnalysisActive] = true).
 *  - Dùng mảng cố định (zero allocation mỗi khung âm thanh) để mượt trên máy cấu hình yếu.
 */
object ZenAudioSpectrum {

    const val BAND_COUNT = 36

    // Tần số tâm (Hz) trải theo thang cảm nhận thính giác phù hợp giọng Pháp Thoại (110Hz..4200Hz) & Chuông Thiền
    private val BAND_FREQS_HZ = FloatArray(BAND_COUNT) { idx ->
        val ratio = idx.toFloat() / (BAND_COUNT - 1).toFloat()
        // Phân bố logarit tự nhiên từ 110Hz đến 4200Hz
        (110.0 * Math.pow(38.18, ratio.toDouble())).toFloat()
    }

    @Volatile
    var isAnalysisActive: Boolean = false

    private val lock = Any()
    private val latestBands = FloatArray(BAND_COUNT)
    private val scratchMono = FloatArray(256)
    private val scratchOut = FloatArray(BAND_COUNT)
    private var latestMaster: Float = 0f
    private var lastUpdateNanos: Long = 0L

    private const val MIN_ANALYSIS_INTERVAL_NANOS = 28_000_000L // ~35Hz tối đa

    fun clear() {
        synchronized(lock) {
            latestBands.fill(0f)
            latestMaster = 0f
            lastUpdateNanos = 0L
        }
    }

    /**
     * Đọc nhanh bản sao phổ âm thanh hiện tại trên UI thread (0 cấp phát bộ nhớ).
     * Trả về mức năng lượng tổng [0f..1f]. Nếu âm thanh đã ngừng > 220ms sẽ tự suy giảm mượt về 0.
     */
    fun readSnapshot(destBands: FloatArray): Float {
        val now = System.nanoTime()
        synchronized(lock) {
            val ageMs = if (lastUpdateNanos == 0L) Long.MAX_VALUE else (now - lastUpdateNanos) / 1_000_000L
            val decay = when {
                ageMs <= 140L -> 1f
                ageMs >= 520L -> 0f
                else -> 1f - ((ageMs - 140L).toFloat() / 380f)
            }
            val n = min(destBands.size, BAND_COUNT)
            for (i in 0 until n) {
                destBands[i] = (latestBands[i] * decay).coerceIn(0f, 1f)
            }
            return (latestMaster * decay).coerceIn(0f, 1f)
        }
    }

    /**
     * Nạp gói PCM 16-bit (Little Endian) từ ExoPlayer AudioProcessor.
     * KHÔNG thay đổi position/limit của buffer gốc (sử dụng duplicate đọc an toàn).
     */
    fun submitPcm16(buffer: ByteBuffer, channelCount: Int, sampleRate: Int) {
        if (!isAnalysisActive || channelCount <= 0 || sampleRate <= 0) return
        val now = System.nanoTime()
        if (now - lastUpdateNanos < MIN_ANALYSIS_INTERVAL_NANOS) return

        val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val totalShorts = dup.remaining() / 2
        val totalFrames = totalShorts / channelCount
        if (totalFrames < 32) return

        val sampleCount = min(scratchMono.size, totalFrames)
        val frameStep = (totalFrames / sampleCount).coerceAtLeast(1)
        val bytesPerFrame = channelCount * 2
        val startPos = dup.position()

        var filled = 0
        var frameIdx = 0
        while (filled < sampleCount && frameIdx < totalFrames) {
            val bytePos = startPos + frameIdx * bytesPerFrame
            if (bytePos + 2 > dup.limit()) break
            var acc = dup.getShort(bytePos).toFloat()
            if (channelCount >= 2 && bytePos + 4 <= dup.limit()) {
                acc = (acc + dup.getShort(bytePos + 2).toFloat()) * 0.5f
            }
            scratchMono[filled] = acc / 32768f
            filled++
            frameIdx += frameStep
        }

        val effectiveRate = (sampleRate / frameStep).coerceAtLeast(4000)
        analyzeMonoAndStore(scratchMono, filled, effectiveRate, now)
    }

    /**
     * Nạp gói PCM Float 32-bit từ ExoPlayer AudioProcessor.
     */
    fun submitPcmFloat(buffer: ByteBuffer, channelCount: Int, sampleRate: Int) {
        if (!isAnalysisActive || channelCount <= 0 || sampleRate <= 0) return
        val now = System.nanoTime()
        if (now - lastUpdateNanos < MIN_ANALYSIS_INTERVAL_NANOS) return

        val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val totalFloats = dup.remaining() / 4
        val totalFrames = totalFloats / channelCount
        if (totalFrames < 32) return

        val sampleCount = min(scratchMono.size, totalFrames)
        val frameStep = (totalFrames / sampleCount).coerceAtLeast(1)
        val bytesPerFrame = channelCount * 4
        val startPos = dup.position()

        var filled = 0
        var frameIdx = 0
        while (filled < sampleCount && frameIdx < totalFrames) {
            val bytePos = startPos + frameIdx * bytesPerFrame
            if (bytePos + 4 > dup.limit()) break
            var acc = dup.getFloat(bytePos)
            if (channelCount >= 2 && bytePos + 8 <= dup.limit()) {
                acc = (acc + dup.getFloat(bytePos + 4)) * 0.5f
            }
            scratchMono[filled] = acc.coerceIn(-1f, 1f)
            filled++
            frameIdx += frameStep
        }

        val effectiveRate = (sampleRate / frameStep).coerceAtLeast(4000)
        analyzeMonoAndStore(scratchMono, filled, effectiveRate, now)
    }

    /**
     * Hàm phân tích thuần túy (dùng chung cho runtime và Unit Test):
     * Tính RMS tổng và 36 dải tần Goertzel nhẹ có cửa sổ Hann để loại bỏ nhiễu biên.
     */
    fun computeBandsFromPcm16(
        samples: ShortArray,
        sampleCount: Int,
        channelCount: Int,
        sampleRate: Int,
        outBands: FloatArray
    ): Float {
        if (sampleCount <= 0 || channelCount <= 0 || sampleRate <= 0 || outBands.isEmpty()) {
            outBands.fill(0f)
            return 0f
        }
        val frames = min(sampleCount, samples.size) / channelCount
        if (frames < 16) {
            outBands.fill(0f)
            return 0f
        }
        val n = min(256, frames)
        val step = (frames / n).coerceAtLeast(1)
        val mono = FloatArray(n)
        var filled = 0
        var f = 0
        while (filled < n && f < frames) {
            val base = f * channelCount
            var acc = samples[base].toFloat()
            if (channelCount >= 2 && base + 1 < samples.size) {
                acc = (acc + samples[base + 1].toFloat()) * 0.5f
            }
            mono[filled] = acc / 32768f
            filled++
            f += step
        }
        val effectiveRate = (sampleRate / step).coerceAtLeast(4000)
        return computeBandsFromNormalizedMono(mono, filled, effectiveRate, outBands)
    }

    private fun analyzeMonoAndStore(mono: FloatArray, count: Int, effectiveRate: Int, nowNanos: Long) {
        if (count < 16) return
        val master = computeBandsFromNormalizedMono(mono, count, effectiveRate, scratchOut)
        synchronized(lock) {
            for (i in 0 until BAND_COUNT) {
                latestBands[i] = scratchOut[i]
            }
            latestMaster = master
            lastUpdateNanos = nowNanos
        }
    }

    internal fun computeBandsFromNormalizedMono(
        mono: FloatArray,
        count: Int,
        effectiveRate: Int,
        outBands: FloatArray
    ): Float {
        if (count < 16) {
            outBands.fill(0f)
            return 0f
        }

        // 1. Tính năng lượng RMS tổng (nhạy tốt với giọng nói Pháp Thoại vốn âm lượng vừa phải)
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = mono[i].toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / count.toDouble()).toFloat()
        if (!rms.isFinite() || rms < 0.0018f) {
            outBands.fill(0f)
            return 0f
        }
        // Nén phi tuyến kiểu log nhẹ để giọng nói êm vẫn nổi sóng rõ nhưng đoạn to không bị bệt đỉnh
        val masterNorm = (sqrt((rms * 3.8f).coerceIn(0f, 1.4f))).coerceIn(0f, 1f)

        // 2. Bộ lọc Goertzel 12 điểm gốc (rất nhanh ~12*count phép nhân) rồi nội suy mượt ra 36 dải
        val anchorCount = 12
        val anchors = FloatArray(anchorCount)
        val nyquist = effectiveRate * 0.46f
        val invN = 1.0f / count.toFloat()

        for (a in 0 until anchorCount) {
            val bandIdx = ((a * (BAND_COUNT - 1)) / (anchorCount - 1)).coerceIn(0, BAND_COUNT - 1)
            val freq = min(BAND_FREQS_HZ[bandIdx], nyquist)
            val omega = (2.0 * Math.PI * freq.toDouble()) / effectiveRate.toDouble()
            val coeff = (2.0 * cos(omega)).toFloat()

            var s0 = 0f
            var s1 = 0f
            var s2 = 0f
            for (i in 0 until count) {
                // Cửa sổ tam giác nhẹ (Bartlett) để giảm nhiễu rò phổ mà không tốn hàm lượng giác
                val pos = i * invN
                val win = if (pos < 0.5f) pos * 2f else (1f - pos) * 2f
                s0 = mono[i] * win + coeff * s1 - s2
                s2 = s1
                s1 = s0
            }
            val power = (s1 * s1 + s2 * s2 - coeff * s1 * s2).coerceAtLeast(0f)
            val mag = sqrt(power.toDouble()).toFloat() * (2.6f * invN)
            // Bù nhẹ dải tần cao (giọng nói tự nhiên suy giảm ~6dB/octave ở tần số cao)
            val tiltBoost = 1.0f + (a.toFloat() / anchorCount.toFloat()) * 1.45f
            val curved = sqrt((mag * tiltBoost * 4.2f).coerceIn(0f, 1.5f)).coerceIn(0f, 1f)
            anchors[a] = (curved * 0.78f + masterNorm * 0.22f).coerceIn(0f, 1f)
        }

        // Nội suy mượt từ 12 điểm gốc ra số lượng dải yêu cầu
        val targetCount = min(outBands.size, BAND_COUNT)
        for (i in 0 until targetCount) {
            val fPos = (i.toFloat() / (targetCount - 1).coerceAtLeast(1).toFloat()) * (anchorCount - 1)
            val lo = fPos.toInt().coerceIn(0, anchorCount - 1)
            val hi = (lo + 1).coerceAtMost(anchorCount - 1)
            val frac = fPos - lo
            val v = anchors[lo] * (1f - frac) + anchors[hi] * frac
            outBands[i] = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f
        }
        return if (masterNorm.isFinite()) masterNorm else 0f
    }
}
