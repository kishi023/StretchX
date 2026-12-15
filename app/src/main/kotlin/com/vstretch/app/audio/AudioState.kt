package com.vstretch.app.audio

/** Mức độ xác minh của từng API (Gaming Audio Studio §3.3). Không bao giờ suy diễn "đã xác minh" khi chưa có bằng chứng. */
enum class ApiStatus(val label: String) {
    VERIFIED("ĐÃ XÁC MINH"),
    PARTIAL("MỘT PHẦN"),
    BLOCKED("BỊ CHẶN"),
    UNVERIFIED("CHƯA XÁC MINH"),
    UNSUPPORTED("KHÔNG HỖ TRỢ")
}

class ApiReport(val id: String, val title: String, val status: ApiStatus, val detail: String)

/** Trạng thái kết nối tới DTS SDK (qua broadcast). */
enum class LinkKind { UNKNOWN, LOADING, CONNECTED, DISCONNECTED, UNSUPPORTED, DENIED, ERROR }

/** Khả năng điều khiển DTS từ StretchX. VERIFIED chỉ khi đã gửi lệnh VÀ đọc lại thấy đổi thật. */
enum class ControlCap { UNVERIFIED, VERIFIED, READ_ONLY, BLOCKED }

data class AudioUiState(
    val loading: Boolean = false,
    val link: LinkKind = LinkKind.UNKNOWN,
    val linkDetail: String = "Chưa kiểm tra",
    val dts: Boolean? = null,              // null = không đọc được
    val dtsAt: Long = 0L,
    val sdkVersion: String? = null,
    val lastRaw: String = "",              // các extras DTS trả về, nguyên văn
    val control: ControlCap = ControlCap.UNVERIFIED,
    val controlDetail: String = "",
    val busyControl: Boolean = false,
    val route: String? = null,
    val routeDevices: List<String> = emptyList(),
    val dtsEffectPresent: Boolean? = null,
    val eqStatus: ApiStatus = ApiStatus.UNVERIFIED,
    val eqReason: String = "Chưa chạy chẩn đoán Equalizer",
    val reports: List<ApiReport> = emptyList(),
    val reportAt: Long = 0L,
    val reportRaw: String = "",
    val diagRunning: Boolean = false,
    val diagStep: Int = 0,
    val diagTotal: Int = 0
)
