package vn.io.vouy.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import vn.io.vouy.app.R
import java.io.ByteArrayOutputStream

/**
 * Tạo ảnh bìa chuẩn Vô Úy (512x512, nền Trầm Hương / Đất Nung + vầng hào quang vàng nhạt + logo Vô Úy)
 * để Android 13-15 tự động trích xuất bảng màu Vô Úy cho toàn bộ thẻ trình phát trên thanh thông báo
 * và màn hình khóa, đồng thời hoạt động 100% ngoại tuyến không cần tải qua mạng.
 */
object VouyNotificationArtwork {

    @Volatile
    private var cachedPngBytes: ByteArray? = null

    fun getArtworkBytes(context: Context): ByteArray {
        cachedPngBytes?.let { return it }
        synchronized(this) {
            cachedPngBytes?.let { return it }
            val generated = renderArtworkPng(context.applicationContext)
            cachedPngBytes = generated
            return generated
        }
    }

    private fun renderArtworkPng(context: Context): ByteArray {
        val size = 512
        val cx = size / 2f
        val cy = size / 2f
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        // 1. Nền Trầm Hương / Đất Nung ấm áp đặc trưng Vô Úy
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx,
                cy * 0.92f,
                size * 0.68f,
                intArrayOf(
                    Color.parseColor("#8C4A4A"),
                    Color.parseColor("#5D2E2E"),
                    Color.parseColor("#2A1616")
                ),
                floatArrayOf(0f, 0.56f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

        // 2. Vầng hào quang vàng dịu phía sau Hoa Sen
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx,
                cy,
                size * 0.36f,
                intArrayOf(
                    Color.parseColor("#4AF4D794"),
                    Color.parseColor("#1CE8C078"),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy, size * 0.36f, haloPaint)

        // 3. Vòng viền thiền thanh mảnh
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            color = Color.parseColor("#44F4D794")
        }
        canvas.drawCircle(cx, cy, size * 0.34f, ringPaint)

        // 4. Logo Vô Úy chính thức ở trung tâm
        val logo = runCatching {
            BitmapFactory.decodeResource(context.resources, R.drawable.ic_vouy_logo)
        }.getOrNull()
        if (logo != null) {
            val logoSize = size * 0.54f
            val left = cx - logoSize / 2f
            val top = cy - logoSize / 2f
            val dst = RectF(left, top, left + logoSize, top + logoSize)
            val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(logo, null, dst, bmpPaint)
            if (!logo.isRecycled) logo.recycle()
        }

        val out = ByteArrayOutputStream(32 * 1024)
        bmp.compress(Bitmap.CompressFormat.PNG, 92, out)
        bmp.recycle()
        return out.toByteArray()
    }
}
