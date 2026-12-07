package vn.io.vouy.app.media

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Bộ phân tích phổ âm thanh siêu nhẹ chạy nội bộ trực tiếp từ luồng PCM của Media3 ExoPlayer:
 *  - KHÔNG cần quyền Micro (RECORD_AUDIO) — an toàn riêng tư & chuẩn Google Play Store.
 *  - Chỉ tính toán khi màn hình đang bật và Visualizer đang hiển thị ([isAnalysisActive] = true).
 *  - Dùng mảng cố định (zero allocation mỗi khung âm thanh) để mượt trên máy cấu hình yếu.
 */
object ZenAudioSpectrum {

    const val BAND_COUNT = 36

    // Tần số tâm (Hz) tập trung vào dải giàu năng lượng nhất của giọng Pháp Thoại & Chuông Thiền (95Hz..2600Hz)
    private val BAND_FREQS_HZ = FloatArray(BAND_COUNT) { idx ->
        val ratio = idx.toFloat() / (BAND_COUNT - 1).toFloat()
        (95.0 * Math.pow(27.37, ratio.toDouble())).toFloat()
    }

    @Volatile
    var isAnalysisActive: Boolean = false

    private val lock = Any()
    private val latestBands = FloatArray(BAND_COUNT)
    private val scratchMono = FloatArray(256)
    private val scratchOut = FloatArray(BAND_COUNT)
    private var latestMaster: Float = 0f
    private var adaptiveRmsPeak: Float = 0.14f
    private var lastUpdateNanos: Long = 0L

    private const val MIN_ANALYSIS_INTERVAL_NANOS = 28_000_000L // ~35Hz tối đa

    fun clear() {
        synchronized(lock) {
            latestBands.fill(0f)
            latestMaster = 0f
            adaptiveRmsPeak = 0.14f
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
        // Tự động thích nghi ngưỡng đỉnh theo âm lượng bản thu (bài giảng thu nhỏ hay to đều nhảy nhịp rõ nét)
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = mono[i].toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / count.toDouble()).toFloat()
        if (rms.isFinite() && rms > 0.002f) {
            adaptiveRmsPeak = max(rms, adaptiveRmsPeak * 0.982f).coerceIn(0.055f, 0.58f)
        } else {
            adaptiveRmsPeak = (adaptiveRmsPeak * 0.992f).coerceAtLeast(0.055f)
        }

        val master = computeBandsFromNormalizedMono(mono, count, effectiveRate, scratchOut, referencePeak = adaptiveRmsPeak)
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
        outBands: FloatArray,
        referencePeak: Float = 0.24f
    ): Float {
        if (count < 16) {
            outBands.fill(0f)
            return 0f
        }

        // 1. Tính năng lượng RMS tổng có độ tương phản cao giữa khoảng lặng và nhấn giọng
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
        val ref = referencePeak.coerceAtLeast(0.05f)
        val rawNorm = (rms / ref).coerceIn(0f, 1.15f)
        // Đường cong tương phản động: ngắt câu hạ rõ xuống thấp, nhấn giọng bật mạnh lên đỉnh
        val masterNorm = rawNorm.coerceIn(0f, 1f).pow(1.22f).coerceIn(0f, 1f)

        // 2. Bộ lọc Goertzel 12 điểm gốc (rất nhanh) rồi nội suy mượt ra 36 dải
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
                val pos = i * invN
                val win = if (pos < 0.5f) pos * 2f else (1f - pos) * 2f
                s0 = mono[i] * win + coeff * s1 - s2
                s2 = s1
                s1 = s0
            }
            val power = (s1 * s1 + s2 * s2 - coeff * s1 * s2).coerceAtLeast(0f)
            val mag = sqrt(power.toDouble()).toFloat() * (2.8f * invN)
            // Bù dải trung-cao cho giọng nói & chuông ngân, chia theo ngưỡng đỉnh thích nghi để sóng nhảy sinh động
            val tiltBoost = 1.0f + (a.toFloat() / anchorCount.toFloat()) * 1.85f
            val bandRatio = ((mag * tiltBoost * 2.15f) / ref).coerceIn(0f, 1.25f)
            val dynamicBand = bandRatio.coerceIn(0f, 1f).pow(1.18f)
            anchors[a] = (dynamicBand * 0.84f + masterNorm * 0.16f).coerceIn(0f, 1f)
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
