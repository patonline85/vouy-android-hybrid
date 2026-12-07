package vn.io.vouy.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import vn.io.vouy.app.media.ZenAudioSpectrum
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * View vẽ hiệu ứng Music Visualizer Phật giáo thả mềm từ đỉnh ứng dụng (10 mẫu).
 *  - Xuyên chạm 100%: không cản bất kỳ thao tác chạm hay cử chỉ vuốt nào phía dưới.
 *  - Tự thu gọn & ngủ đông hoàn toàn (0% CPU/GPU) khi tạm dừng, tắt hoặc vào nền.
 *  - Đồng bộ tự động bảng màu Giấy Dó (Sáng) / Trầm Hương (Tối) và chế độ tự mờ dịu (Blog / Quản trị).
 */
class ZenTopVisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private data class PetalParticle(
        var x: Float,
        var y: Float,
        val speed: Float,
        val sizeDp: Float,
        val phase: Float,
        val rotSpeed: Float,
        val isSpark: Boolean
    )

    private data class RippleWave(
        var active: Boolean = false,
        var x: Float = 0.5f,
        var age: Float = 0f,
        var maxAge: Float = 2.4f,
        var strength: Float = 0.7f
    )

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private val rawBands = FloatArray(ZenAudioSpectrum.BAND_COUNT)
    private val smoothed = FloatArray(ZenAudioSpectrum.BAND_COUNT)
    private val peaks = FloatArray(ZenAudioSpectrum.BAND_COUNT)
    private val malaX = FloatArray(24)
    private val malaY = FloatArray(24)
    private val malaVal = FloatArray(24)
    private val malaGlow = FloatArray(24)

    private val petals = Array(16) { idx ->
        PetalParticle(
            x = 0.06f + Random.nextFloat() * 0.88f,
            y = Random.nextFloat(),
            speed = 0.14f + Random.nextFloat() * 0.16f,
            sizeDp = 2.2f + Random.nextFloat() * 2.2f,
            phase = Random.nextFloat() * (PI * 2.0).toFloat(),
            rotSpeed = (Random.nextFloat() - 0.5f) * 1.4f,
            isSpark = idx % 3 == 0
        )
    }

    private val ripples = Array(10) { RippleWave() }
    private var rippleCursor = 0
    private var lastRippleTimeSec = 0f

    private var style: ZenVisualizerStyle = ZenVisualizerStyle.DEFAULT
    private var isDarkTheme: Boolean = false
    private var isVisualizerEnabled: Boolean = true
    private var isAudioPlaying: Boolean = false
    private var isDimmedMode: Boolean = false

    private var activeMix: Float = 0f
    private var currentDimMix: Float = 1f
    private var masterLevel: Float = 0f
    private var elapsedSec: Float = 0f
    private var lastFrameNanos: Long = 0L
    private var isLoopScheduled: Boolean = false

    // Màu chủ đạo đồng bộ 100% Giấy Dó (Sáng) & Trầm Hương (Tối)
    private var accentColor: Int = Color.parseColor("#8C4A4A")
    private var goldColor: Int = Color.parseColor("#C48B28")
    private var moonColor: Int = Color.parseColor("#B87E2A")

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val ovalRect = RectF()

    private val frameRunnable = Runnable {
        isLoopScheduled = false
        onAnimationTick()
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        applyPalette(false)
    }

    // Đảm bảo 100% xuyên chạm mọi sự kiện cảm ứng (kể cả vuốt từ đỉnh để ẩn menu)
    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    fun updateState(
        enabled: Boolean,
        isPlaying: Boolean,
        style: ZenVisualizerStyle,
        isDark: Boolean,
        isDimmed: Boolean
    ) {
        val styleChanged = this.style != style
        this.isVisualizerEnabled = enabled
        this.isAudioPlaying = isPlaying
        this.style = style
        this.isDimmedMode = isDimmed
        applyPalette(isDark)

        val shouldRun = enabled && isPlaying
        if (shouldRun) {
            if (visibility != VISIBLE) {
                visibility = VISIBLE
            }
            if (!isLoopScheduled) {
                lastFrameNanos = System.nanoTime()
                scheduleNextFrame(0L)
            } else if (styleChanged) {
                invalidate()
            }
        } else {
            if (activeMix > 0.015f && visibility == VISIBLE) {
                // Giữ vòng lặp ngắn để thu gọn mờ êm ái về 0 rồi ngủ đông
                if (!isLoopScheduled) {
                    lastFrameNanos = System.nanoTime()
                    scheduleNextFrame(0L)
                }
            } else {
                stopLoopAndHide()
            }
        }
    }

    fun pauseAnimationImmediate() {
        removeCallbacks(frameRunnable)
        isLoopScheduled = false
        if (!isVisualizerEnabled || !isAudioPlaying) {
            activeMix = 0f
            visibility = GONE
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frameRunnable)
        isLoopScheduled = false
        super.onDetachedFromWindow()
    }

    private fun applyPalette(isDark: Boolean) {
        isDarkTheme = isDark
        if (isDark) {
            accentColor = Color.parseColor("#D49090")
            goldColor = Color.parseColor("#F4C46B")
            moonColor = Color.parseColor("#FFF2D6")
        } else {
            accentColor = Color.parseColor("#8C4A4A")
            goldColor = Color.parseColor("#C48B28")
            moonColor = Color.parseColor("#B87E2A")
        }
    }

    private fun stopLoopAndHide() {
        removeCallbacks(frameRunnable)
        isLoopScheduled = false
        activeMix = 0f
        masterLevel = 0f
        smoothed.fill(0f)
        peaks.fill(0f)
        if (visibility != GONE) {
            visibility = GONE
        }
    }

    private fun scheduleNextFrame(delayMs: Long) {
        if (isLoopScheduled || !isAttachedToWindow) return
        isLoopScheduled = true
        if (delayMs <= 0L) {
            postOnAnimation(frameRunnable)
        } else {
            postOnAnimationDelayed(frameRunnable, delayMs)
        }
    }

    private fun onAnimationTick() {
        val now = System.nanoTime()
        val dt = if (lastFrameNanos == 0L) 0.032f else ((now - lastFrameNanos) / 1_000_000_000f).coerceIn(0.008f, 0.06f)
        lastFrameNanos = now
        elapsedSec += dt

        val wantActive = if (isVisualizerEnabled && isAudioPlaying) 1f else 0f
        activeMix += (wantActive - activeMix) * min(1f, dt * 6.5f)

        val wantDim = if (isDimmedMode) 0.38f else 1.0f
        currentDimMix += (wantDim - currentDimMix) * min(1f, dt * 7.5f)

        if (wantActive == 0f && activeMix <= 0.015f) {
            stopLoopAndHide()
            return
        }

        val liveMaster = if (wantActive > 0f) ZenAudioSpectrum.readSnapshot(rawBands) else 0f
        // Nhịp thở tĩnh lặng rất nhẹ (0.09..0.15) khi giảng sư ngắt câu ngắn để hiệu ứng không bị chớp tắt đột ngột
        val zenBreath = if (wantActive > 0f) (0.10f + 0.05f * sin(elapsedSec * 1.4f)) else 0f
        val targetMaster = max(liveMaster, zenBreath) * activeMix
        masterLevel += (targetMaster - masterLevel) * min(1f, dt * 9f)

        val n = ZenAudioSpectrum.BAND_COUNT
        for (i in 0 until n) {
            val ratio = i.toFloat() / (n - 1).toFloat()
            val arch = 0.35f + 0.65f * sin(ratio * PI.toFloat())
            val breathBand = zenBreath * arch * (0.7f + 0.3f * sin(elapsedSec * 1.8f + i * 0.35f))
            val tv = max(rawBands[i], breathBand) * activeMix
            val rate = if (tv > smoothed[i]) 11f else 4.8f
            smoothed[i] += (tv - smoothed[i]) * min(1f, dt * rate)
            if (smoothed[i] >= peaks[i]) {
                peaks[i] = smoothed[i]
            } else {
                peaks[i] = max(0f, peaks[i] - dt * 0.42f)
            }
        }

        // Cập nhật hạt cánh sen (Mẫu 2)
        if (style == ZenVisualizerStyle.MANDALA_PETALS) {
            for (pt in petals) {
                pt.y += dt * pt.speed * (0.55f + masterLevel * 1.45f)
                if (pt.y > 1.05f) {
                    pt.y = -0.08f
                    pt.x = 0.06f + Random.nextFloat() * 0.88f
                }
            }
        }

        // Cập nhật gợn sóng hồ sen (Mẫu 7)
        if (style == ZenVisualizerStyle.POND_RIPPLES) {
            if (activeMix > 0.25f && elapsedSec - lastRippleTimeSec > 0.52f && masterLevel > 0.26f) {
                lastRippleTimeSec = elapsedSec
                val rp = ripples[rippleCursor]
                rippleCursor = (rippleCursor + 1) % ripples.size
                rp.active = true
                rp.x = 0.16f + Random.nextFloat() * 0.68f
                rp.age = 0f
                rp.maxAge = 2.1f + Random.nextFloat() * 0.8f
                rp.strength = (0.55f + masterLevel * 0.45f).coerceIn(0.4f, 1f)
            }
            for (rp in ripples) {
                if (rp.active) {
                    rp.age += dt
                    if (rp.age >= rp.maxAge) rp.active = false
                }
            }
        }

        invalidate()
        // ~33fps siêu mượt phong cách Thiền và cực tiết kiệm pin
        scheduleNextFrame(28L)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || activeMix <= 0.015f) return

        val baseAlpha = (if (isDarkTheme) 0.88f else 0.82f) * activeMix * currentDimMix

        when (style) {
            ZenVisualizerStyle.LOTUS_CROWN -> drawLotusCrown(canvas, w, h, baseAlpha)
            ZenVisualizerStyle.MANDALA_PETALS -> drawMandalaPetals(canvas, w, h, baseAlpha)
            ZenVisualizerStyle.WIND_CHIMES -> drawWindChimes(canvas, w, h, baseAlpha)
            ZenVisualizerStyle.INCENSE_VEIL -> drawIncenseVeil(canvas, w, h, baseAlpha)
            ZenVisualizerStyle.ROYAL_TASSELS -> drawRoyalTassels(canvas, w, h, baseAlpha)
            ZenVisualizerStyle.MALA_108 -> drawMala108(canvas, w, h, baseAlpha)
            ZenVisualizerStyle.POND_RIPPLES -> drawPondRipples(canvas, w, h, baseAlpha)
            ZenVisualizerStyle.DHARMA_WHEEL -> drawDharmaWheel(canvas, w, h, baseAlpha)
            ZenVisualizerStyle.ZEN_MOON -> drawZenMoon(canvas, w, h, baseAlpha)
            ZenVisualizerStyle.ZEN_STRINGS -> drawZenStrings(canvas, w, h, baseAlpha)
        }
    }

    private fun withAlpha(color: Int, alphaFraction: Float): Int {
        val safe = if (alphaFraction.isFinite()) alphaFraction.coerceIn(0f, 1f) else 0f
        val a = (safe * 255f).toInt()
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun safeRadius(r: Float): Float = if (r.isFinite() && r > 1f) r else 1f

    private fun safeLen(v: Float, minVal: Float = 1f): Float =
        if (v.isFinite() && v > minVal) v else minVal

    // ==================== MẪU 1 (MẶC ĐỊNH): LIÊN HOA TỎA SÁNG ====================
    // Kiểu B: Đóa Hoa Sen Vàng Kim đa lớp bầu tròn rủ từ đỉnh (trong suốt dịu nhẹ) + 2 dải tơ sóng mềm 2 bên
    private fun drawLotusCrown(canvas: Canvas, w: Float, h: Float, alpha: Float) {
        val cx = w * 0.5f
        val topY = dp(1f)
        val drawH = safeLen(min(h - dp(3f), dp(45f)), dp(24f))
        val scale = drawH / 98f

        // Trích 3 vùng tần số thực từ ExoPlayer để các tầng cánh sen nở mềm mại tự nhiên
        val low = averageBandRange(0, 10)
        val mid = averageBandRange(10, 22)
        val high = averageBandRange(22, smoothed.size)

        // Độ trong suốt dịu thanh thoát (không che đặc nền phía dưới)
        val lotusAlpha = alpha * (if (isDarkTheme) 0.74f else 0.68f)

        // 1. Quầng hào quang vàng dịu phía sau đóa sen
        val auraRy = safeRadius(50f * scale * (0.9f + masterLevel * 0.22f))
        val auraScaleX = (116f * scale * (0.9f + masterLevel * 0.24f) / auraRy).coerceIn(1.5f, 3.2f)
        canvas.save()
        canvas.translate(cx, topY + drawH * 0.42f)
        canvas.scale(auraScaleX, 1f)
        fillPaint.shader = RadialGradient(
            0f, 0f, auraRy,
            intArrayOf(
                withAlpha(goldColor, (0.24f + masterLevel * 0.16f) * lotusAlpha),
                withAlpha(accentColor, 0.09f * lotusAlpha),
                withAlpha(accentColor, 0f)
            ),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(0f, 0f, auraRy, fillPaint)
        fillPaint.shader = null
        canvas.restore()

        // 2. Hai dải tơ sóng ánh kim mảnh lan mềm từ hai cánh sen ra sát mép màn hình
        val startX = 76f * scale
        val edgePad = dp(8f)
        val avail = cx - startX - edgePad
        if (avail > dp(14f)) {
            val ribbonBaseY = topY + dp(6f)
            val steps = 22
            for (side in intArrayOf(-1, 1)) {
                path.reset()
                for (s in 0..steps) {
                    val r = s.toFloat() / steps.toFloat()
                    val x = cx + side * (startX + r * avail)
                    val env = safeSineArch((1f - r) * 0.5f, 0.75f)
                    val amp = (dp(2.0f) + high * dp(8.5f)) * env
                    val y = ribbonBaseY + sin(r * 5.2f - elapsedSec * 3.0f) * amp
                    if (s == 0) path.moveTo(x, ribbonBaseY) else path.lineTo(x, y)

                    if (s == 6 || s == 13) {
                        val sparkA = (0.30f + high * 0.52f) * (1f - r * 0.55f) * lotusAlpha
                        fillPaint.color = withAlpha(goldColor, sparkA)
                        canvas.drawCircle(x, y, dp(1.1f + high * 0.75f), fillPaint)
                    }
                }
                strokePaint.shader = LinearGradient(
                    cx + side * startX, 0f, cx + side * (cx - edgePad), 0f,
                    intArrayOf(
                        withAlpha(goldColor, 0.72f * lotusAlpha),
                        withAlpha(accentColor, 0.34f * lotusAlpha),
                        withAlpha(accentColor, 0f)
                    ),
                    floatArrayOf(0f, 0.58f, 1f),
                    Shader.TileMode.CLAMP
                )
                strokePaint.strokeWidth = dp(1.25f)
                canvas.drawPath(path, strokePaint)
                strokePaint.shader = null
            }
        }

        // 3. Đóa Hoa Sen Vàng Kim rủ từ đỉnh (tọa độ chuẩn vector 200x100 lật rủ xuống)
        val goldTop = if (isDarkTheme) Color.parseColor("#FFF2A8") else Color.parseColor("#F5C443")
        val goldMid = if (isDarkTheme) Color.parseColor("#FAD15B") else Color.parseColor("#D98E1F")
        val goldRich = if (isDarkTheme) Color.parseColor("#E39A27") else Color.parseColor("#B56913")
        val goldDeep = if (isDarkTheme) Color.parseColor("#B86A0E") else Color.parseColor("#8C4A22")
        val rimHighlight = if (isDarkTheme) Color.parseColor("#FFF4BA") else Color.parseColor("#FFE89E")

        canvas.save()
        canvas.translate(cx, topY + drawH)
        canvas.scale(scale, -scale)

        val outerBloomDeg = high * 6.5f
        val midBloomDeg = mid * 4.8f
        val budBreath = 1f + low * 0.09f

        // Tầng 1 (Sau cùng): 3 chóp cánh vương miện lấp ló phía sau
        canvas.save()
        canvas.translate(0f, 62f)
        canvas.scale(1f + low * 0.04f, 1f + low * 0.10f)
        canvas.translate(0f, -62f)
        path.reset()
        path.moveTo(-21f, 42f)
        path.quadTo(-21f, 18f, -14f, 5f)
        path.quadTo(-5f, 13f, 0f, 17f)
        path.quadTo(5f, 13f, 14f, 5f)
        path.quadTo(21f, 18f, 21f, 42f)
        path.lineTo(0f, 55f)
        path.close()
        drawTranslucentGoldPetal(canvas, path, goldTop, goldMid, goldRich, goldDeep, 0.44f * lotusAlpha, rimHighlight, 0.58f * lotusAlpha, 1.4f)
        canvas.restore()

        // Tầng 2: Đài gốc sát mép đỉnh & 2 lá đài uốn rộng sang hai bên
        path.reset()
        path.moveTo(-6f, 67f)
        path.cubicTo(-9f, 77f, -17f, 86f, -27f, 94f)
        path.quadTo(0f, 82f, 27f, 94f)
        path.cubicTo(17f, 86f, 9f, 77f, 6f, 67f)
        path.close()
        drawTranslucentGoldPetal(canvas, path, goldTop, goldMid, goldRich, goldDeep, 0.58f * lotusAlpha, rimHighlight, 0.42f * lotusAlpha, 1.1f)

        for (sSign in intArrayOf(-1, 1)) {
            canvas.save()
            canvas.translate(sSign * 10f, 68f)
            canvas.rotate(sSign * outerBloomDeg * 0.45f)
            canvas.translate(-sSign * 10f, -68f)
            path.reset()
            path.moveTo(sSign * 10f, 68f)
            path.cubicTo(sSign * 31f, 75f, sSign * 56f, 86f, sSign * 86f, 73f)
            path.cubicTo(sSign * 66f, 64f, sSign * 42f, 67f, sSign * 15f, 66f)
            path.close()
            drawTranslucentGoldPetal(canvas, path, goldTop, goldMid, goldRich, goldDeep, 0.56f * lotusAlpha, rimHighlight, 0.46f * lotusAlpha, 1.15f)
            canvas.restore()
        }

        // Tầng 3: 2 cánh ngoài bầu rộng xòe ôm sang trái & phải
        for (oSign in intArrayOf(-1, 1)) {
            canvas.save()
            canvas.translate(oSign * 16f, 62f)
            canvas.rotate(oSign * outerBloomDeg)
            canvas.translate(-oSign * 16f, -62f)
            path.reset()
            path.moveTo(oSign * 16f, 62f)
            path.cubicTo(oSign * 47f, 65f, oSign * 70f, 53f, oSign * 82f, 30f)
            path.cubicTo(oSign * 62f, 37f, oSign * 43f, 39f, oSign * 27f, 52f)
            path.quadTo(oSign * 20f, 57f, oSign * 16f, 62f)
            path.close()
            drawTranslucentGoldPetal(canvas, path, goldTop, goldMid, goldRich, goldDeep, 0.62f * lotusAlpha, rimHighlight, 0.72f * lotusAlpha, 1.65f)
            canvas.restore()
        }

        // Tầng 4: 2 cánh giữa bầu cao nâng đỡ búp trung tâm
        for (mSign in intArrayOf(-1, 1)) {
            canvas.save()
            canvas.translate(mSign * 12f, 61f)
            canvas.rotate(mSign * midBloomDeg)
            canvas.translate(-mSign * 12f, -61f)
            path.reset()
            path.moveTo(mSign * 12f, 61f)
            path.cubicTo(mSign * 37f, 55f, mSign * 50f, 37f, mSign * 50f, 10f)
            path.cubicTo(mSign * 32f, 19f, mSign * 20f, 34f, mSign * 14f, 53f)
            path.close()
            drawTranslucentGoldPetal(canvas, path, goldTop, goldMid, goldRich, goldDeep, 0.66f * lotusAlpha, rimHighlight, 0.78f * lotusAlpha, 1.75f)
            canvas.restore()
        }

        // Tầng 5 (Trung tâm phía trước): Búp cánh sen bầu tròn thanh tú nhất
        canvas.save()
        canvas.translate(0f, 62f)
        canvas.scale(budBreath, budBreath)
        canvas.translate(0f, -62f)
        path.reset()
        path.moveTo(0f, 62f)
        path.cubicTo(15.5f, 54f, 19.5f, 36f, 12.5f, 22f)
        path.quadTo(6.8f, 13f, 0f, 9f)
        path.quadTo(-6.8f, 13f, -12.5f, 22f)
        path.cubicTo(-19.5f, 36f, -15.5f, 54f, 0f, 62f)
        path.close()
        drawTranslucentGoldPetal(canvas, path, goldTop, goldMid, goldRich, goldDeep, 0.74f * lotusAlpha, rimHighlight, 0.88f * lotusAlpha, 1.9f)
        canvas.restore()

        canvas.restore()
    }

    private fun averageBandRange(startInclusive: Int, endExclusive: Int): Float {
        val s = startInclusive.coerceIn(0, smoothed.lastIndex)
        val e = endExclusive.coerceIn(s + 1, smoothed.size)
        var acc = 0f
        for (i in s until e) acc += smoothed[i]
        val avg = acc / (e - s).toFloat()
        return if (avg.isFinite()) avg.coerceIn(0f, 1f) else 0f
    }

    private fun drawTranslucentGoldPetal(
        canvas: Canvas,
        petalPath: Path,
        c0: Int,
        c1: Int,
        c2: Int,
        c3: Int,
        fillAlpha: Float,
        rimColor: Int,
        rimAlpha: Float,
        rimWidthLocal: Float
    ) {
        fillPaint.shader = LinearGradient(
            -85f, 10f, 85f, 90f,
            intArrayOf(withAlpha(c0, fillAlpha), withAlpha(c1, fillAlpha), withAlpha(c2, fillAlpha), withAlpha(c3, fillAlpha)),
            floatArrayOf(0f, 0.34f, 0.68f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(petalPath, fillPaint)
        fillPaint.shader = null

        if (rimAlpha > 0.02f && rimWidthLocal > 0f) {
            strokePaint.color = withAlpha(rimColor, rimAlpha)
            strokePaint.strokeWidth = rimWidthLocal
            canvas.drawPath(petalPath, strokePaint)
        }
    }

    // ==================== MẪU 2: MƯA HOA MẠN ĐÀ LA ====================
    private fun drawMandalaPetals(canvas: Canvas, w: Float, h: Float, alpha: Float) {
        val bandH = h * 0.46f
        fillPaint.shader = LinearGradient(
            0f, 0f, 0f, bandH,
            withAlpha(goldColor, (0.18f + masterLevel * 0.22f) * alpha),
            withAlpha(goldColor, 0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, bandH, fillPaint)
        fillPaint.shader = null

        path.reset()
        val steps = 36
        for (s in 0..steps) {
            val r = s.toFloat() / steps.toFloat()
            val x = r * w
            val v = smoothed[(r * (smoothed.size - 1)).toInt().coerceIn(0, smoothed.lastIndex)]
            val y = dp(1.5f) + v * dp(6f) * sin(r * PI.toFloat())
            if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        strokePaint.color = withAlpha(goldColor, 0.52f * alpha)
        strokePaint.strokeWidth = dp(1f)
        canvas.drawPath(path, strokePaint)

        for (idx in petals.indices) {
            val pt = petals[idx]
            val py = pt.y * (h - dp(3f))
            if (py < 0f) continue
            val fadeEdge = sin(pt.y.coerceIn(0f, 1f) * PI.toFloat())
            val px = pt.x * w + sin(elapsedSec * 1.5f + pt.phase) * dp(7f)
            val localAlpha = fadeEdge * (0.42f + masterLevel * 0.58f) * alpha

            canvas.save()
            canvas.translate(px, py)
            if (pt.isSpark) {
                fillPaint.color = withAlpha(goldColor, localAlpha)
                canvas.drawCircle(0f, 0f, dp(1.25f + masterLevel * 0.9f), fillPaint)
            } else {
                canvas.rotate(((pt.phase + elapsedSec * pt.rotSpeed) * 180.0 / PI).toFloat())
                val s = dp(pt.sizeDp) * (0.85f + masterLevel * 0.3f)
                path.reset()
                path.moveTo(0f, -s)
                path.quadTo(s * 0.9f, 0f, 0f, s)
                path.quadTo(-s * 0.9f, 0f, 0f, -s)
                path.close()
                fillPaint.color = withAlpha(if (idx % 2 == 0) accentColor else goldColor, localAlpha * 0.9f)
                canvas.drawPath(path, fillPaint)
            }
            canvas.restore()
        }
    }

    // ==================== MẪU 3: PHONG LINH THIỀN VIỆN ====================
    private fun drawWindChimes(canvas: Canvas, w: Float, h: Float, alpha: Float) {
        val count = 9
        val marginX = dp(32f)
        val span = max(dp(40f), w - marginX * 2f)

        strokePaint.color = withAlpha(accentColor, 0.36f * alpha)
        strokePaint.strokeWidth = dp(1.4f)
        canvas.drawLine(marginX - dp(10f), dp(1.2f), w - marginX + dp(10f), dp(1.2f), strokePaint)

        for (i in 0 until count) {
            val r = i.toFloat() / (count - 1).toFloat()
            val x = marginX + r * span
            val sym = 0.42f + 0.58f * sin(r * PI.toFloat())
            val v = smoothed[(r * (smoothed.size - 1)).toInt().coerceIn(0, smoothed.lastIndex)]
            val sway = sin(elapsedSec * 2.1f + i * 0.8f) * dp(1.4f + v * 3.6f)
            val tubeLen = dp(6f) + h * 0.40f * sym + v * h * 0.16f
            val stringEnd = min(h - dp(4f), tubeLen + dp(6f) + v * dp(5f))

            strokePaint.shader = LinearGradient(
                x, dp(1.5f), x + sway * 0.45f, tubeLen,
                intArrayOf(withAlpha(accentColor, 0.72f * alpha), withAlpha(goldColor, 0.92f * alpha), withAlpha(accentColor, 0.60f * alpha)),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            strokePaint.strokeWidth = dp(2.4f)
            canvas.drawLine(x, dp(1.5f), x + sway * 0.45f, tubeLen, strokePaint)
            strokePaint.shader = null

            if (v > 0.35f) {
                strokePaint.color = withAlpha(goldColor, (v - 0.3f) * 0.65f * alpha)
                strokePaint.strokeWidth = dp(0.85f)
                canvas.drawCircle(x + sway * 0.45f, tubeLen * 0.65f, dp(3f + v * 5.2f), strokePaint)
            }

            strokePaint.color = withAlpha(goldColor, 0.52f * alpha)
            strokePaint.strokeWidth = dp(0.85f)
            canvas.drawLine(x + sway * 0.45f, tubeLen, x + sway, stringEnd, strokePaint)

            canvas.save()
            canvas.translate(x + sway, stringEnd)
            canvas.rotate(-sway * 1.5f)
            val lf = dp(2.5f + v * 1.4f)
            path.reset()
            path.moveTo(0f, -lf * 0.6f)
            path.quadTo(lf * 0.95f, 0f, 0f, lf * 1.15f)
            path.quadTo(-lf * 0.95f, 0f, 0f, -lf * 0.6f)
            path.close()
            fillPaint.color = withAlpha(goldColor, (0.58f + v * 0.4f) * alpha)
            canvas.drawPath(path, fillPaint)
            canvas.restore()
        }
    }

    // ==================== MẪU 4: DẢI KHÓI TRẦM HƯƠNG ====================
    private fun drawIncenseVeil(canvas: Canvas, w: Float, h: Float, alpha: Float) {
        val configs = arrayOf(
            floatArrayOf(0f, 0.22f, 1.7f, 3.1f, 0.75f, 0.96f, 0f),
            floatArrayOf(1f, 0.16f, 2.3f, 4.3f, -0.95f, 0.82f, 1.4f),
            floatArrayOf(0f, 0.24f, 1.3f, 2.6f, 1.15f, 0.66f, 2.8f),
            floatArrayOf(1f, 0.18f, 2.8f, 1.9f, -0.60f, 0.50f, 4.1f)
        )
        val steps = 44
        for (li in configs.indices) {
            val c = configs[li]
            val col = if (c[0] == 0f) accentColor else goldColor
            path.reset()
            path.moveTo(0f, 0f)
            for (s in 0..steps) {
                val r = s.toFloat() / steps.toFloat()
                val x = r * w
                val bVal = smoothed[(r * (smoothed.size - 1)).toInt().coerceIn(0, smoothed.lastIndex)]
                val env = 0.22f + 0.78f * sin(r * PI.toFloat())
                val drift = 0.55f +
                    0.28f * sin(r * PI.toFloat() * c[2] + elapsedSec * c[4] + c[6]) +
                    0.17f * cos(r * PI.toFloat() * c[3] - elapsedSec * c[4] * 0.7f)
                val y = dp(2.2f) + bVal * (h - dp(5f)) * c[5] * env * drift
                path.lineTo(x, y)
            }
            path.lineTo(w, 0f)
            path.close()

            fillPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                withAlpha(col, c[1] * alpha),
                withAlpha(col, 0.01f * alpha),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(path, fillPaint)
            fillPaint.shader = null

            if (li == 1 || li == 2) {
                strokePaint.color = withAlpha(if (li == 1) goldColor else accentColor, (if (li == 1) 0.60f else 0.44f) * alpha)
                strokePaint.strokeWidth = dp(if (li == 1) 1.1f else 0.85f)
                canvas.drawPath(path, strokePaint)
            }
        }
    }

    // ==================== MẪU 5: LƯU TÔ BẢO CÁI ====================
    private fun drawRoyalTassels(canvas: Canvas, w: Float, h: Float, alpha: Float) {
        val count = 21
        val marginX = dp(16f)
        val span = max(dp(40f), w - marginX * 2f)

        // Viền lượn đăng đối bảo cái phía trên
        path.reset()
        path.moveTo(marginX, dp(1f))
        val scallops = 6
        val dipY = dp(6f) + masterLevel * dp(3f)
        for (sc in 0 until scallops) {
            val sx1 = marginX + (sc.toFloat() / scallops) * span
            val sx2 = marginX + ((sc + 1f) / scallops) * span
            path.quadTo((sx1 + sx2) * 0.5f, dipY, sx2, dp(1f))
        }
        strokePaint.color = withAlpha(goldColor, 0.62f * alpha)
        strokePaint.strokeWidth = dp(1.1f)
        canvas.drawPath(path, strokePaint)

        val centerIdx = count / 2
        for (i in 0 until count) {
            val r = i.toFloat() / (count - 1).toFloat()
            val x = marginX + r * span
            val v = smoothed[(r * (smoothed.size - 1)).toInt().coerceIn(0, smoothed.lastIndex)]
            val arch = 0.28f + 0.72f * sin(r * PI.toFloat())
            val isCenter = i == centerIdx
            val len = dp(4f) + v * (h - dp(9f)) * arch * (if (isCenter) 1.08f else 0.92f)
            val sway = sin(elapsedSec * 1.7f + i * 0.42f) * dp(1.2f * v)

            path.reset()
            path.moveTo(x, dp(1f))
            path.quadTo(x + sway * 0.5f, len * 0.55f, x + sway, len)
            strokePaint.shader = LinearGradient(
                x, 0f, x + sway, len,
                withAlpha(accentColor, 0.55f * alpha),
                withAlpha(goldColor, 0.88f * alpha),
                Shader.TileMode.CLAMP
            )
            strokePaint.strokeWidth = dp(if (isCenter) 1.75f else 1.15f)
            canvas.drawPath(path, strokePaint)
            strokePaint.shader = null

            val beadR = dp((if (isCenter) 2.8f else 1.65f) + v * 1.3f)
            fillPaint.color = withAlpha(goldColor, (0.52f + v * 0.46f) * alpha)
            canvas.drawCircle(x + sway, len, beadR, fillPaint)
        }
    }

    // ==================== MẪU 6: CHUỖI TRÀNG HẠT 108 ====================
    private fun drawMala108(canvas: Canvas, w: Float, h: Float, alpha: Float) {
        val beads = 23
        val marginX = dp(12f)
        val span = max(dp(40f), w - marginX * 2f)
        val chantPos = (elapsedSec * 0.42f) % 1f
        val centerIdx = beads / 2

        path.reset()
        path.moveTo(0f, dp(1f))
        for (i in 0 until beads) {
            val r = i.toFloat() / (beads - 1).toFloat()
            val x = marginX + r * span
            val archMain = safeSineArch(r, 1.1f)
            val tripleDip = 0.65f + 0.35f * abs(sin(r * PI.toFloat() * 3f))
            val v = smoothed[(r * (smoothed.size - 1)).toInt().coerceIn(0, smoothed.lastIndex)]
            val y = dp(3.5f) + archMain * tripleDip * (h * 0.38f + v * h * 0.42f)
            val glowDist = min(abs(r - chantPos), 1f - abs(r - chantPos))
            malaX[i] = x
            malaY[i] = y
            malaVal[i] = v
            malaGlow[i] = max(0f, 1f - glowDist * 9f)
            path.lineTo(x, y)
        }
        path.lineTo(w, dp(1f))
        strokePaint.color = withAlpha(accentColor, 0.42f * alpha)
        strokePaint.strokeWidth = dp(1f)
        canvas.drawPath(path, strokePaint)

        for (i in 0 until beads) {
            val px = malaX[i]
            val py = malaY[i]
            val v = malaVal[i]
            val glow = malaGlow[i]
            if (i == centerIdx) {
                val haloR = safeRadius(dp(5.5f + masterLevel * 6.5f))
                fillPaint.shader = RadialGradient(
                    px, py, haloR,
                    withAlpha(goldColor, 0.65f * alpha),
                    withAlpha(goldColor, 0f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(px, py, haloR, fillPaint)
                fillPaint.shader = null

                fillPaint.color = withAlpha(goldColor, 0.95f * alpha)
                canvas.drawCircle(px, py, dp(3.5f + masterLevel * 1.2f), fillPaint)

                strokePaint.color = withAlpha(accentColor, 0.72f * alpha)
                strokePaint.strokeWidth = dp(1.4f)
                canvas.drawLine(px, py + dp(3f), px, min(h - dp(1.5f), py + dp(8f) + masterLevel * dp(4f)), strokePaint)
            } else {
                val rad = dp(2.0f + v * 1.25f + glow * 0.9f)
                fillPaint.color = withAlpha(if (glow > 0.35f) goldColor else accentColor, (0.52f + v * 0.35f + glow * 0.25f) * alpha)
                canvas.drawCircle(px, py, rad, fillPaint)

                fillPaint.color = withAlpha(Color.WHITE, 0.42f * alpha)
                canvas.drawCircle(px - rad * 0.28f, py - rad * 0.28f, rad * 0.32f, fillPaint)
            }
        }
    }

    // ==================== MẪU 7: GỢN SÓNG LIÊN TRÌ ====================
    private fun drawPondRipples(canvas: Canvas, w: Float, h: Float, alpha: Float) {
        fillPaint.shader = LinearGradient(
            0f, 0f, 0f, h * 0.5f,
            withAlpha(accentColor, (0.14f + masterLevel * 0.14f) * alpha),
            withAlpha(accentColor, 0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h * 0.5f, fillPaint)
        fillPaint.shader = null

        val cx = w * 0.5f
        for (k in 0 until 3) {
            val prog = (elapsedSec * 0.35f + k * 0.333f) % 1f
            val radY = dp(8f) + prog * (h * 0.90f) * (0.75f + masterLevel * 0.38f)
            val radX = radY * 1.9f
            val a = (1f - prog) * (0.28f + masterLevel * 0.42f) * alpha
            strokePaint.color = withAlpha(if (k % 2 == 0) goldColor else accentColor, a)
            strokePaint.strokeWidth = dp(1.15f - prog * 0.5f)
            ovalRect.set(cx - radX, -radY, cx + radX, radY)
            canvas.drawArc(ovalRect, 0f, 180f, false, strokePaint)
        }

        for (rp in ripples) {
            if (!rp.active) continue
            val pr = (rp.age / rp.maxAge).coerceIn(0f, 1f)
            val rx = rp.x * w
            val rrY = dp(5f) + pr * (h * 0.88f) * rp.strength
            val rrX = rrY * 1.55f
            val ra = (1f - pr) * (1f - pr) * 0.72f * rp.strength * alpha
            strokePaint.color = withAlpha(goldColor, ra)
            strokePaint.strokeWidth = dp(1.1f)
            ovalRect.set(rx - rrX, -rrY, rx + rrX, rrY)
            canvas.drawArc(ovalRect, 0f, 180f, false, strokePaint)
        }
    }

    // ==================== MẪU 8: LUÂN XA PHÁP LUÂN ====================
    private fun drawDharmaWheel(canvas: Canvas, w: Float, h: Float, alpha: Float) {
        val cx = w * 0.5f
        val wheelR = min(h * 0.78f, dp(34f)) * (0.88f + masterLevel * 0.16f)

        // 2 đường sóng mảnh nối ra hai mép
        for (side in intArrayOf(-1, 1)) {
            path.reset()
            val steps = 22
            val startOffset = wheelR + dp(4f)
            val span = max(dp(16f), cx - startOffset - dp(12f))
            for (s in 0..steps) {
                val r = s.toFloat() / steps.toFloat()
                val x = cx + side * (startOffset + r * span)
                val v = smoothed[(r * (smoothed.size - 1) * 0.65f).toInt().coerceIn(0, smoothed.lastIndex)]
                val y = dp(2f) + v * h * 0.28f * (1f - r) * (0.6f + 0.4f * sin(elapsedSec * 2.5f - r * 5f))
                if (s == 0) path.moveTo(x, dp(2f)) else path.lineTo(x, y)
            }
            strokePaint.shader = LinearGradient(
                cx + side * wheelR, 0f, cx + side * cx, 0f,
                withAlpha(goldColor, 0.72f * alpha),
                withAlpha(accentColor, 0f),
                Shader.TileMode.CLAMP
            )
            strokePaint.strokeWidth = dp(1.25f)
            canvas.drawPath(path, strokePaint)
            strokePaint.shader = null
        }

        // Hào quang sau bánh xe
        val wheelHaloR = safeRadius(wheelR * 1.45f)
        fillPaint.shader = RadialGradient(
            cx, 0f, wheelHaloR,
            withAlpha(goldColor, (0.28f + masterLevel * 0.25f) * alpha),
            withAlpha(goldColor, 0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, 0f, wheelHaloR, fillPaint)
        fillPaint.shader = null

        canvas.save()
        canvas.clipRect(0f, 0f, w, h)
        canvas.translate(cx, 0f)
        canvas.rotate(elapsedSec * 16f) // Xoay chậm trang nghiêm ~16 độ/giây

        strokePaint.color = withAlpha(goldColor, (0.68f + masterLevel * 0.28f) * alpha)
        strokePaint.strokeWidth = dp(1.6f)
        canvas.drawCircle(0f, 0f, wheelR, strokePaint)

        strokePaint.color = withAlpha(accentColor, 0.65f * alpha)
        strokePaint.strokeWidth = dp(1.0f)
        canvas.drawCircle(0f, 0f, wheelR * 0.78f, strokePaint)
        canvas.drawCircle(0f, 0f, wheelR * 0.26f, strokePaint)

        for (sp in 0 until 8) {
            val a = (sp.toFloat() / 8f) * (PI * 2.0).toFloat()
            val cs = cos(a)
            val sn = sin(a)
            strokePaint.color = withAlpha(goldColor, (0.58f + masterLevel * 0.35f) * alpha)
            strokePaint.strokeWidth = dp(1.3f)
            canvas.drawLine(cs * wheelR * 0.26f, sn * wheelR * 0.26f, cs * (wheelR + dp(3f)), sn * (wheelR + dp(3f)), strokePaint)

            fillPaint.color = withAlpha(goldColor, 0.90f * alpha)
            canvas.drawCircle(cs * (wheelR + dp(3.4f)), sn * (wheelR + dp(3.4f)), dp(1.55f), fillPaint)
        }
        canvas.restore()
    }

    // ==================== MẪU 9: ÁNH TRĂNG ĐÊM THIỀN ====================
    private fun drawZenMoon(canvas: Canvas, w: Float, h: Float, alpha: Float) {
        val cx = w * 0.5f
        val moonR = safeRadius(min(h * 0.52f, dp(23f)))
        val haloR = safeRadius(moonR * (1.8f + masterLevel * 1.05f))

        fillPaint.shader = RadialGradient(
            cx, 0f, haloR,
            intArrayOf(withAlpha(moonColor, (0.52f + masterLevel * 0.30f) * alpha), withAlpha(goldColor, (0.24f + masterLevel * 0.16f) * alpha), withAlpha(accentColor, 0f)),
            floatArrayOf(0.15f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, 0f, haloR, fillPaint)
        fillPaint.shader = null

        fillPaint.color = withAlpha(moonColor, (0.65f + masterLevel * 0.25f) * alpha)
        canvas.drawCircle(cx, 0f, moonR * (0.85f + masterLevel * 0.15f), fillPaint)

        for (c in 0 until 2) {
            path.reset()
            path.moveTo(0f, 0f)
            val steps = 40
            for (s in 0..steps) {
                val r = s.toFloat() / steps.toFloat()
                val x = r * w
                val bVal = smoothed[(r * (smoothed.size - 1)).toInt().coerceIn(0, smoothed.lastIndex)]
                val env = 0.25f + 0.75f * sin(r * PI.toFloat())
                val factor = if (c == 0) 0.65f else 0.42f
                val spd = if (c == 0) 0.9f else -1.2f
                val y = dp(3f) + factor * bVal * (h - dp(6f)) * env * (0.6f + 0.4f * sin(r * 7f + elapsedSec * spd))
                path.lineTo(x, y)
            }
            path.lineTo(w, 0f)
            path.close()

            val col = if (c == 0) accentColor else goldColor
            fillPaint.shader = LinearGradient(0f, 0f, 0f, h * 0.8f, withAlpha(col, 0.20f * alpha), withAlpha(col, 0f), Shader.TileMode.CLAMP)
            canvas.drawPath(path, fillPaint)
            fillPaint.shader = null
        }

        val starPos = floatArrayOf(0.10f, 0.17f, 0.24f, 0.31f, 0.69f, 0.76f, 0.83f, 0.90f)
        for (idx in starPos.indices) {
            val tw = 0.3f + 0.7f * (0.5f + 0.5f * sin(elapsedSec * (2.2f + idx * 0.4f) + idx * 1.7f))
            val sy = min(h - dp(4f), dp(5f + ((idx * 7) % 11)) + masterLevel * dp(4f))
            fillPaint.color = withAlpha(goldColor, tw * (0.45f + masterLevel * 0.50f) * alpha)
            canvas.drawCircle(starPos[idx] * w, sy, dp(1.05f + tw * 0.65f), fillPaint)
        }
    }

    // ==================== MẪU 10: SÓNG TƠ CHUÔNG NGÂN ====================
    private fun drawZenStrings(canvas: Canvas, w: Float, h: Float, alpha: Float) {
        val count = 35
        val marginX = dp(14f)
        val span = max(dp(40f), w - marginX * 2f)
        val step = span / (count - 1).toFloat()

        for (i in 0 until count) {
            val r = i.toFloat() / (count - 1).toFloat()
            val symIdx = (abs(r - 0.5f) * 2f * (smoothed.size - 1)).toInt().coerceIn(0, smoothed.lastIndex)
            val v = smoothed[symIdx]
            val pk = peaks[symIdx]
            val arch = 0.24f + 0.76f * safeSineArch(r, 0.85f)
            val len = safeLen(dp(2.5f) + v * (h - dp(7f)) * arch, dp(2.5f))
            val pkY = safeLen(dp(3.5f) + pk * (h - dp(7f)) * arch, dp(3.5f))
            val x = marginX + i * step

            strokePaint.shader = LinearGradient(
                x, 0f, x, len,
                intArrayOf(withAlpha(accentColor, 0.82f * alpha), withAlpha(goldColor, 0.74f * alpha), withAlpha(goldColor, 0.14f * alpha)),
                floatArrayOf(0f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
            strokePaint.strokeWidth = dp(1.85f)
            canvas.drawLine(x, dp(1f), x, len, strokePaint)
            strokePaint.shader = null

            if (pk > 0.08f) {
                fillPaint.color = withAlpha(goldColor, min(0.95f, pk + 0.2f) * alpha)
                canvas.drawCircle(x, max(len + dp(1.5f), pkY), dp(1.25f), fillPaint)
            }
        }
    }

    companion object {
        /**
         * Tính vòm sin(r * PI)^exponent an toàn tuyệt đối (tránh NaN khi r = 1f khiến sin(PI.toFloat()) = -8.7e-8f).
         */
        internal fun safeSineArch(r: Float, exponent: Float): Float {
            val clampedR = if (r.isFinite()) r.coerceIn(0f, 1f) else 0f
            val base = sin(clampedR * PI.toFloat()).coerceIn(0f, 1f)
            val result = base.pow(exponent)
            return if (result.isFinite()) result.coerceIn(0f, 1f) else 0f
        }
    }
}
