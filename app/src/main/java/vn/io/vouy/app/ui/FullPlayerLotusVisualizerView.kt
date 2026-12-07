package vn.io.vouy.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import vn.io.vouy.app.media.ZenAudioSpectrum
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Vòng hào quang sóng âm đồng bộ xoay dịu quanh Logo Hoa Sen trong Full Player BottomSheet.
 * Dùng chung luồng phổ PCM nội bộ từ [ZenAudioSpectrum] (0 quyền Micro, tự dừng khi đóng bảng).
 */
class FullPlayerLotusVisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private val rawBands = FloatArray(ZenAudioSpectrum.BAND_COUNT)
    private val smoothed = FloatArray(ZenAudioSpectrum.BAND_COUNT)

    private var isEnabledEffect: Boolean = true
    private var isAudioPlaying: Boolean = false
    private var isDarkTheme: Boolean = false
    private var activeMix: Float = 0f
    private var masterLevel: Float = 0f
    private var elapsedSec: Float = 0f
    private var lastFrameNanos: Long = 0L
    private var isLoopScheduled: Boolean = false

    private var accentColor: Int = Color.parseColor("#8C4A4A")
    private var goldColor: Int = Color.parseColor("#C48B28")

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val frameRunnable = Runnable {
        isLoopScheduled = false
        onTick()
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    fun updateState(enabled: Boolean, isPlaying: Boolean, isDark: Boolean) {
        isEnabledEffect = enabled
        isAudioPlaying = isPlaying
        isDarkTheme = isDark
        if (isDark) {
            accentColor = Color.parseColor("#D49090")
            goldColor = Color.parseColor("#F4C46B")
        } else {
            accentColor = Color.parseColor("#8C4A4A")
            goldColor = Color.parseColor("#C48B28")
        }

        val shouldAnimate = enabled && isPlaying
        if (shouldAnimate) {
            if (!isLoopScheduled && isAttachedToWindow) {
                lastFrameNanos = System.nanoTime()
                scheduleNextFrame(0L)
            }
        } else if (activeMix > 0.015f) {
            if (!isLoopScheduled && isAttachedToWindow) {
                lastFrameNanos = System.nanoTime()
                scheduleNextFrame(0L)
            }
        } else {
            removeCallbacks(frameRunnable)
            isLoopScheduled = false
            activeMix = 0f
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isEnabledEffect && isAudioPlaying && !isLoopScheduled) {
            lastFrameNanos = System.nanoTime()
            scheduleNextFrame(0L)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frameRunnable)
        isLoopScheduled = false
        super.onDetachedFromWindow()
    }

    private fun scheduleNextFrame(delayMs: Long) {
        if (isLoopScheduled || !isAttachedToWindow) return
        isLoopScheduled = true
        if (delayMs <= 0L) postOnAnimation(frameRunnable)
        else postOnAnimationDelayed(frameRunnable, delayMs)
    }

    private fun onTick() {
        val now = System.nanoTime()
        val dt = if (lastFrameNanos == 0L) 0.032f else ((now - lastFrameNanos) / 1_000_000_000f).coerceIn(0.008f, 0.06f)
        lastFrameNanos = now
        elapsedSec += dt

        val want = if (isEnabledEffect && isAudioPlaying) 1f else 0f
        activeMix += (want - activeMix) * min(1f, dt * 6.5f)
        if (want == 0f && activeMix <= 0.015f) {
            activeMix = 0f
            masterLevel = 0f
            smoothed.fill(0f)
            invalidate()
            return
        }

        val liveMaster = if (want > 0f) ZenAudioSpectrum.readSnapshot(rawBands) else 0f
        val breath = if (want > 0f) (0.11f + 0.05f * sin(elapsedSec * 1.4f)) else 0f
        masterLevel += (max(liveMaster, breath) * activeMix - masterLevel) * min(1f, dt * 9f)

        for (i in smoothed.indices) {
            val tv = max(rawBands[i], breath * (0.7f + 0.3f * sin(elapsedSec * 1.9f + i * 0.4f))) * activeMix
            val rate = if (tv > smoothed[i]) 11f else 5f
            smoothed[i] += (tv - smoothed[i]) * min(1f, dt * rate)
        }

        invalidate()
        scheduleNextFrame(28L)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || activeMix <= 0.015f) return

        val cx = w * 0.5f
        val cy = h * 0.5f
        val maxRadius = min(cx, cy) - dp(4f)
        val innerRadius = min(dp(49f), maxRadius * 0.62f)
        val maxRayLen = max(dp(12f), maxRadius - innerRadius)

        // Vầng hào quang thở ấm phía sau khung Hoa Sen
        val haloR = min(maxRadius, innerRadius + maxRayLen * (0.45f + masterLevel * 0.55f))
        fillPaint.shader = RadialGradient(
            cx, cy, max(dp(24f), haloR),
            intArrayOf(
                withAlpha(goldColor, (0.28f + masterLevel * 0.30f) * activeMix),
                withAlpha(accentColor, 0.14f * activeMix),
                withAlpha(accentColor, 0f)
            ),
            floatArrayOf(0.25f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, haloR, fillPaint)
        fillPaint.shader = null

        // Vòng sáng mảnh ôm viền Hoa Sen
        strokePaint.color = withAlpha(goldColor, (0.30f + masterLevel * 0.35f) * activeMix)
        strokePaint.strokeWidth = dp(1.2f)
        canvas.drawCircle(cx, cy, innerRadius - dp(1.5f), strokePaint)

        // 36 tia sóng âm tỏa tròn xoay chậm thanh thoát
        val n = smoothed.size
        val rotOffset = elapsedSec * 0.18f
        for (i in 0 until n) {
            val ang = (i.toFloat() / n.toFloat()) * (PI * 2.0).toFloat() - (PI * 0.5).toFloat() + rotOffset
            val v = smoothed[i]
            val len = dp(3.5f) + v * (maxRayLen - dp(4f))
            val cs = cos(ang)
            val sn = sin(ang)
            val x1 = cx + cs * innerRadius
            val y1 = cy + sn * innerRadius
            val x2 = cx + cs * (innerRadius + len)
            val y2 = cy + sn * (innerRadius + len)

            strokePaint.color = withAlpha(if (i % 2 == 0) goldColor else accentColor, (0.30f + v * 0.66f) * activeMix)
            strokePaint.strokeWidth = dp(2.1f)
            canvas.drawLine(x1, y1, x2, y2, strokePaint)

            if (v > 0.24f) {
                fillPaint.color = withAlpha(goldColor, min(0.95f, v + 0.15f) * activeMix)
                canvas.drawCircle(x2, y2, dp(1.4f), fillPaint)
            }
        }
    }

    private fun withAlpha(color: Int, alphaFraction: Float): Int {
        val a = (alphaFraction.coerceIn(0f, 1f) * 255f).toInt()
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }
}
