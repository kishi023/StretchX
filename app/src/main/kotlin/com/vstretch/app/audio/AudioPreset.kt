package com.vstretch.app.audio

import android.content.Context
import com.vstretch.app.R

/** Preset EQ. Giá trị dưới đây là thiết kế THAM KHẢO của ứng dụng, chưa được đối chiếu với DTS. */
class AudioPreset(
    val id: String,
    val name: String,
    val desc: String,
    val icon: Int,
    val gains: IntArray,
    val builtin: Boolean
)

object Presets {
    val BUILTIN: List<AudioPreset> = listOf(
        AudioPreset("balanced", "Balanced", "Cân bằng, không nhấn tần số nào", R.drawable.ic_sliders,
            intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0), true),
        AudioPreset("fps", "FPS Gaming", "Giảm ù trầm, nâng dải trung-cao cho tiếng súng", R.drawable.ic_pr_fps,
            intArrayOf(-3, -2, -1, 0, 0, 1, 3, 4, 2, 0), true),
        AudioPreset("footstep", "Footstep Focus", "Làm rõ tiếng bước chân (2–8 kHz)", R.drawable.ic_pr_foot,
            intArrayOf(-5, -4, -2, 0, 1, 3, 5, 5, 3, 1), true),
        AudioPreset("immersive", "Immersive", "Âm trường rộng, trầm và cao nổi hơn", R.drawable.ic_pr_immersive,
            intArrayOf(3, 3, 1, 0, -1, 0, 1, 2, 3, 3), true),
        AudioPreset("movie", "Movie", "Thoại rõ, hiệu ứng mạnh", R.drawable.ic_pr_movie,
            intArrayOf(4, 3, 1, 0, 0, 0, 1, 2, 3, 2), true),
        AudioPreset("music", "Music", "Đường cong chữ V nhẹ", R.drawable.ic_pr_music,
            intArrayOf(3, 2, 1, 0, -1, -1, 0, 1, 2, 3), true)
    )

    fun all(ctx: Context): List<AudioPreset> = BUILTIN + AudioPrefs(ctx).userPresets()

    /** Preset khớp chính xác với [gains] hiện tại, hoặc null (= Custom / đang chỉnh tay). */
    fun matching(ctx: Context, gains: IntArray): AudioPreset? = all(ctx).firstOrNull { it.gains.contentEquals(gains) }
}
