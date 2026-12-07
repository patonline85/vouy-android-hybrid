package vn.io.vouy.app.ui

import android.content.Context
import android.content.SharedPreferences

/**
 * Bộ 10 mẫu hiệu ứng Music Visualizer phong cách Phật giáo thả từ đỉnh ứng dụng Vô Úy Android.
 * Mặc định: [LOTUS_CROWN] (Mẫu 1 — Liên Hoa Tỏa Sáng).
 */
enum class ZenVisualizerStyle(
    val id: String,
    val indexNumber: Int,
    val displayName: String,
    val shortDesc: String
) {
    LOTUS_CROWN(
        id = "lotus_crown",
        indexNumber = 1,
        displayName = "Liên Hoa Tỏa Sáng",
        shortDesc = "Đài sen đa lớp nở rủ giữa đỉnh & tơ sóng 2 bên"
    ),
    MANDALA_PETALS(
        id = "mandala_petals",
        indexNumber = 2,
        displayName = "Mưa Hoa Mạn Đà La",
        shortDesc = "Cánh sen mảnh & hạt ánh kim buông rơi tan êm"
    ),
    WIND_CHIMES(
        id = "wind_chimes",
        indexNumber = 3,
        displayName = "Phong Linh Thiền Viện",
        shortDesc = "9 ống chuông gió mái chùa & lá bồ đề khẽ rung"
    ),
    INCENSE_VEIL(
        id = "incense_veil",
        indexNumber = 4,
        displayName = "Dải Khói Trầm Hương",
        shortDesc = "4 làn khói lụa mềm bán trong suốt siêu dịu mắt"
    ),
    ROYAL_TASSELS(
        id = "royal_tassels",
        indexNumber = 5,
        displayName = "Lưu Tô Bảo Cái",
        shortDesc = "Rèm phướn lụa & tua ngọc châu rủ đối xứng"
    ),
    MALA_108(
        id = "mala_108",
        indexNumber = 6,
        displayName = "Chuỗi Tràng Hạt 108",
        shortDesc = "Chuỗi hạt 3 nhịp võng & ánh sáng lần tràng"
    ),
    POND_RIPPLES(
        id = "pond_ripples",
        indexNumber = 7,
        displayName = "Gợn Sóng Liên Trì",
        shortDesc = "Vòng nước hồ sen đồng tâm lan dịu siêu thoáng"
    ),
    DHARMA_WHEEL(
        id = "dharma_wheel",
        indexNumber = 8,
        displayName = "Luân Xa Pháp Luân",
        shortDesc = "Nửa bánh xe 8 nan xoay chậm uy nghiêm"
    ),
    ZEN_MOON(
        id = "zen_moon",
        indexNumber = 9,
        displayName = "Ánh Trăng Đêm Thiền",
        shortDesc = "Quầng trăng thanh tịnh, mây mỏng & ánh sao dịu"
    ),
    ZEN_STRINGS(
        id = "zen_strings",
        indexNumber = 10,
        displayName = "Sóng Tơ Chuông Ngân",
        shortDesc = "35 sợi ánh kim mảnh & hạt sương rơi êm hiện đại"
    );

    fun numberedLabel(): String = "$indexNumber. $displayName"

    fun pickerLabel(): String = "$indexNumber. $displayName — $shortDesc"

    companion object {
        val DEFAULT: ZenVisualizerStyle = LOTUS_CROWN

        fun fromId(raw: String?): ZenVisualizerStyle {
            if (raw.isNullOrBlank()) return DEFAULT
            return entries.firstOrNull { it.id.equals(raw.trim(), ignoreCase = true) } ?: DEFAULT
        }
    }
}

/**
 * Lưu trữ cấu hình Visualizer trong SharedPreferences ("vouy_settings")
 * và quy tắc tự làm mờ dịu trên các màn hình cần tập trung đọc/biên tập (Blog, Quản trị).
 */
object ZenVisualizerConfig {
    private const val PREFS_NAME = "vouy_settings"
    const val KEY_ENABLED = "zen_visualizer_enabled"
    const val KEY_STYLE = "zen_visualizer_style"
    const val KEY_AUTO_DIM = "zen_visualizer_auto_dim"

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun getStyle(context: Context): ZenVisualizerStyle =
        ZenVisualizerStyle.fromId(prefs(context).getString(KEY_STYLE, ZenVisualizerStyle.DEFAULT.id))

    fun setStyle(context: Context, style: ZenVisualizerStyle) {
        prefs(context).edit().putString(KEY_STYLE, style.id).apply()
    }

    fun isAutoDimEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_DIM, true)

    fun setAutoDimEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_DIM, enabled).apply()
    }

    /**
     * Trả về `true` khi cần tự làm mờ dịu (~38%) để người dùng tập trung đọc bài Blog hoặc thao tác Quản trị/Studio.
     */
    fun shouldAutoDim(
        autoDimEnabled: Boolean,
        routeMode: String,
        routeHost: String,
        selectedNavId: Int,
        navBlogId: Int,
        isLibraryVisible: Boolean
    ): Boolean {
        if (!autoDimEnabled) return false
        if (isLibraryVisible) return false
        val normalizedMode = routeMode.trim().lowercase()
        if (normalizedMode == "tool" || normalizedMode == "admin") return true
        val normalizedHost = routeHost.trim().lowercase()
        if (normalizedHost == "blog.vouy.io.vn" || normalizedHost.endsWith(".blog.vouy.io.vn")) return true
        if (selectedNavId == navBlogId) return true
        return false
    }
}
