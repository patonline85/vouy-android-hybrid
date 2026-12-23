package vn.io.vouy.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * Bông Hoa Sen xoay tròn kèm vòng tiến trình tròn và huy hiệu Phát/Tạm dừng nhỏ ở góc dưới phải,
 * đồng bộ 1:1 với trình phát thu gọn `#lotus-mini-player` trên hệ sinh thái Web/Radio Vô Úy.
 */
class LotusMiniOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private var isPlayingState: Boolean = false
    private var progressFraction: Float = 0f
    private var isDarkTheme: Boolean = false
    private var showStateBadge: Boolean = false

    private var rotationDeg: Float = 0f
    private var lastFrameNanos: Long = 0L
    private var isLoopScheduled: Boolean = false

    private var surfaceColor: Int = Color.parseColor("#FFFFFF")
    private var lotusColor: Int = Color.parseColor("#8C4A4A")
    private var trackColor: Int = Color.parseColor("#248C4A4A")
    private val badgeFillColor: Int = Color.parseColor("#8C4A4A")

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val petalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val coreBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = badgeFillColor
    }
    private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val badgeIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    private val progressRect = RectF()
    private val diagonalPetalPath = Path()
    private val cardinalPetalPath = Path()
    private val playTrianglePath = Path()

    private val frameRunnable = Runnable {
        isLoopScheduled = false
        onTick()
    }

    init {
        buildLotusPaths()
        applyColors()
    }

    private fun buildLotusPaths() {
        // Cánh chéo (opacity 0.46) khớp tọa độ viewBox 0..64 của #lotus-mini-player
        diagonalPetalPath.reset()
        // Top
        diagonalPetalPath.moveTo(32f, 7f)
        diagonalPetalPath.cubicTo(36.5f, 14f, 36.5f, 23f, 32f, 30f)
        diagonalPetalPath.cubicTo(27.5f, 23f, 27.5f, 14f, 32f, 7f)
        diagonalPetalPath.close()
        // Bottom
        diagonalPetalPath.moveTo(32f, 57f)
        diagonalPetalPath.cubicTo(36.5f, 50f, 36.5f, 41f, 32f, 34f)
        diagonalPetalPath.cubicTo(27.5f, 41f, 27.5f, 50f, 32f, 57f)
        diagonalPetalPath.close()
        // Left
        diagonalPetalPath.moveTo(7f, 32f)
        diagonalPetalPath.cubicTo(14f, 36.5f, 23f, 36.5f, 30f, 32f)
        diagonalPetalPath.cubicTo(23f, 27.5f, 14f, 27.5f, 7f, 32f)
        diagonalPetalPath.close()
        // Right
        diagonalPetalPath.moveTo(57f, 32f)
        diagonalPetalPath.cubicTo(50f, 36.5f, 41f, 36.5f, 34f, 32f)
        diagonalPetalPath.cubicTo(41f, 27.5f, 50f, 27.5f, 57f, 32f)
        diagonalPetalPath.close()

        // Cánh chính (opacity 1.0) khớp tọa độ viewBox 0..64 của #lotus-mini-player
        cardinalPetalPath.reset()
        // Top
        cardinalPetalPath.moveTo(32f, 5f)
        cardinalPetalPath.cubicTo(37f, 13f, 37f, 23f, 32f, 31f)
        cardinalPetalPath.cubicTo(27f, 23f, 27f, 13f, 32f, 5f)
        cardinalPetalPath.close()
        // Bottom
        cardinalPetalPath.moveTo(32f, 59f)
        cardinalPetalPath.cubicTo(37f, 51f, 37f, 41f, 32f, 33f)
        cardinalPetalPath.cubicTo(27f, 41f, 27f, 51f, 32f, 59f)
        cardinalPetalPath.close()
        // Left
        cardinalPetalPath.moveTo(5f, 32f)
        cardinalPetalPath.cubicTo(13f, 37f, 23f, 37f, 31f, 32f)
        cardinalPetalPath.cubicTo(23f, 27f, 13f, 27f, 5f, 32f)
        cardinalPetalPath.close()
        // Right
        cardinalPetalPath.moveTo(59f, 32f)
        cardinalPetalPath.cubicTo(51f, 37f, 41f, 37f, 33f, 32f)
        cardinalPetalPath.cubicTo(41f, 27f, 51f, 27f, 59f, 32f)
        cardinalPetalPath.close()
    }

    private fun applyColors() {
        if (isDarkTheme) {
            surfaceColor = Color.parseColor("#2A2424")
            lotusColor = Color.parseColor("#D49090")
            trackColor = Color.parseColor("#24E8DCC4")
        } else {
            surfaceColor = Color.parseColor("#FFFFFF")
            lotusColor = Color.parseColor("#8C4A4A")
            trackColor = Color.parseColor("#248C4A4A")
        }
        trackPaint.color = trackColor
        progressPaint.color = lotusColor
        coreBgPaint.color = surfaceColor
        badgeBorderPaint.color = surfaceColor
    }

    fun setDarkTheme(isDark: Boolean) {
        if (isDarkTheme == isDark) return
        isDarkTheme = isDark
        applyColors()
        invalidate()
    }

    fun setShowStateBadge(show: Boolean) {
        if (showStateBadge == show) return
        showStateBadge = show
        invalidate()
    }

    fun updatePlayback(isPlaying: Boolean, progress: Float) {
        val clamped = progress.coerceIn(0f, 1f)
        val changed = isPlayingState != isPlaying || kotlin.math.abs(progressFraction - clamped) > 0.0005f
        isPlayingState = isPlaying
        progressFraction = clamped
        syncAnimationLoop()
        if (changed) invalidate()
    }

    fun syncRotationFrom(other: LotusMiniOrbView) {
        rotationDeg = other.rotationDeg
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnimationLoop()
    }

    override fun onDetachedFromWindow() {
        stopAnimationLoop()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncAnimationLoop()
    }

    private fun syncAnimationLoop() {
        val shouldSpin = isPlayingState && isAttachedToWindow && isShown
        if (shouldSpin) {
            if (!isLoopScheduled) {
                lastFrameNanos = System.nanoTime()
                isLoopScheduled = true
                postOnAnimation(frameRunnable)
            }
        } else {
            stopAnimationLoop()
        }
    }

    private fun stopAnimationLoop() {
        if (isLoopScheduled) {
            removeCallbacks(frameRunnable)
            isLoopScheduled = false
        }
        lastFrameNanos = 0L
    }

    private fun onTick() {
        if (!isPlayingState || !isAttachedToWindow || !isShown) {
            lastFrameNanos = 0L
            return
        }
        val now = System.nanoTime()
        val dtSec = if (lastFrameNanos == 0L) 0.016f else ((now - lastFrameNanos) / 1_000_000_000f).coerceIn(0.004f, 0.08f)
        lastFrameNanos = now
        // Tốc độ xoay 1 vòng / 14 giây (giống hệt @keyframes lotusSpin 14s linear infinite)
        rotationDeg = (rotationDeg + dtSec * (360f / 14f)) % 360f
        invalidate()
        isLoopScheduled = true
        postOnAnimation(frameRunnable)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val size = min(w, h)
        val cx = w * 0.5f
        val cy = h * 0.5f

        // 1. Vòng tiến trình tròn bao quanh biên orb (giống lotus-progress-svg)
        val strokeW = dp(2.2f)
        trackPaint.strokeWidth = strokeW
        progressPaint.strokeWidth = strokeW
        val ringInset = strokeW * 0.5f + dp(1.5f)
        val ringRadius = (size * 0.5f - ringInset).coerceAtLeast(1f)
        progressRect.set(cx - ringRadius, cy - ringRadius, cx + ringRadius, cy + ringRadius)

        canvas.drawCircle(cx, cy, ringRadius, trackPaint)
        if (progressFraction > 0.002f) {
            canvas.drawArc(progressRect, -90f, 360f * progressFraction, false, progressPaint)
        }

        // 2. Bông Hoa Sen 8 cánh xoay tròn ở trung tâm
        val lotusSize = size * 0.56f
        val scale = lotusSize / 64f
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(rotationDeg)
        canvas.scale(scale, scale)
        canvas.translate(-32f, -32f)

        // 4 cánh chéo (xoay 45 độ, độ mờ 0.46)
        canvas.save()
        canvas.rotate(45f, 32f, 32f)
        petalPaint.color = lotusColor
        petalPaint.alpha = 117
        canvas.drawPath(diagonalPetalPath, petalPaint)
        canvas.restore()

        // 4 cánh chính (độ mờ 1.0)
        petalPaint.color = lotusColor
        petalPaint.alpha = 255
        canvas.drawPath(cardinalPetalPath, petalPaint)

        // Nhụy sen trung tâm
        canvas.drawCircle(32f, 32f, 5f, coreBgPaint)
        canvas.drawCircle(32f, 32f, 2.6f, petalPaint)
        canvas.restore()

        // 3. Huy hiệu trạng thái Phát / Tạm dừng nhỏ ở góc dưới phải (chỉ hiện khi đang thu gọn)
        if (showStateBadge) {
            val badgeR = dp(6.8f)
            val borderW = dp(1.4f)
            badgeBorderPaint.strokeWidth = borderW
            val bx = w - badgeR - dp(1.8f)
            val by = h - badgeR - dp(1.8f)

            canvas.drawCircle(bx, by, badgeR, badgeBgPaint)
            canvas.drawCircle(bx, by, badgeR, badgeBorderPaint)

            if (isPlayingState) {
                // Biểu tượng Pause mảnh gọn
                val barW = dp(1.55f)
                val barH = dp(5.2f)
                val gap = dp(1.5f)
                val top = by - barH * 0.5f
                val bottom = by + barH * 0.5f
                canvas.drawRoundRect(bx - gap * 0.5f - barW, top, bx - gap * 0.5f, bottom, dp(0.6f), dp(0.6f), badgeIconPaint)
                canvas.drawRoundRect(bx + gap * 0.5f, top, bx + gap * 0.5f + barW, bottom, dp(0.6f), dp(0.6f), badgeIconPaint)
            } else {
                // Biểu tượng Play tam giác nhỏ gọn
                val triH = dp(5.6f)
                val triW = dp(4.8f)
                val offsetX = dp(0.55f)
                playTrianglePath.reset()
                playTrianglePath.moveTo(bx - triW * 0.5f + offsetX, by - triH * 0.5f)
                playTrianglePath.lineTo(bx + triW * 0.5f + offsetX, by)
                playTrianglePath.lineTo(bx - triW * 0.5f + offsetX, by + triH * 0.5f)
                playTrianglePath.close()
                canvas.drawPath(playTrianglePath, badgeIconPaint)
            }
        }
    }
}
