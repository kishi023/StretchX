package com.vstretch.app.audio

/**
 * Equalizer 10 băng: thông số đã biết từ phân tích APK (gain -12..+12, đúng 10 band).
 * Nhãn tần số dưới đây chỉ là THAM KHẢO cho giao diện — chưa xác minh với cấu hình DTS thực tế.
 */
object Eq {
    const val BANDS = 10
    const val MIN = -12
    const val MAX = 12
    val REF_LABELS = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")

    fun clamp(v: Int) = v.coerceIn(MIN, MAX)
    fun normalize(a: IntArray): IntArray = IntArray(BANDS) { clamp(a.getOrElse(it) { 0 }) }
    fun fmt(g: Int): String = when { g > 0 -> "+$g"; g < 0 -> "−${-g}"; else -> "0" }
}

/**
 * Cổng ghi EQ thật vào DTS. CHỈ được tạo khi đã xác minh class, constructor, tham số, quyền và đọc-lại.
 * Hiện CHƯA có backend nào đạt chuẩn đó nên [EqResolver] luôn trả về Preview.
 */
interface EqBackend {
    val name: String
    fun read(cb: (IntArray?, String) -> Unit)
    fun write(gains: IntArray, cb: (ok: Boolean, message: String) -> Unit)
}

sealed class EqAvailability {
    class Preview(val status: ApiStatus, val reason: String) : EqAvailability()
    class Live(val backend: EqBackend) : EqAvailability()
}

object EqResolver {
    /**
     * Thăm dò KHÔNG tác dụng phụ: chỉ kiểm tra class `android.media.audiofx.DtsAudio` có nạp được và có constructor
     * (UUID, UUID, int, int) hay không. Không khởi tạo effect, không gọi setParameter.
     * Kể cả khi nạp được, vẫn thiếu ID tham số GEQ đã xác minh => chỉ Preview.
     */
    fun resolve(): EqAvailability {
        val cls = try { Class.forName("android.media.audiofx.DtsAudio") } catch (e: Throwable) {
            return EqAvailability.Preview(ApiStatus.UNSUPPORTED,
                "Không nạp được lớp android.media.audiofx.DtsAudio (${e.javaClass.simpleName}). Chỉ xem trước EQ.")
        }
        val ctor = try {
            cls.getConstructor(java.util.UUID::class.java, java.util.UUID::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        } catch (e: Throwable) { null }
        return if (ctor == null) {
            EqAvailability.Preview(ApiStatus.BLOCKED,
                "Lớp DtsAudio có tồn tại nhưng constructor (UUID, UUID, int, int) không truy cập được từ ứng dụng — bị chặn hoặc không có. Chỉ xem trước EQ.")
        } else {
            EqAvailability.Preview(ApiStatus.UNVERIFIED,
                "Truy cập được constructor DtsAudio nhưng CHƯA có ID tham số GEQ/quyền ghi/đọc-lại được xác minh nên không ghi vào DTS. Chỉ xem trước EQ.")
        }
    }
}
