package com.vstretch.app.audio

/**
 * Thăm dò GEQ CHỈ ĐỌC bằng reflection: kiểm tra lớp android.media.audiofx.DtsAudio có nạp được không và có các hàm GEQ
 * đã thấy trong firmware hay không. KHÔNG khởi tạo effect, KHÔNG gọi bất kỳ hàm nào => không đổi âm thanh, không tác dụng phụ.
 * Thấy hàm tồn tại KHÔNG có nghĩa gọi được: chưa có GET/SET + đọc-lại thì GEQ vẫn chỉ là Preview.
 */
object GeqProbe {
    /** Tên hàm GEQ đã xác định từ firmware (DTS API V1). */
    val WANTED = listOf("setAllGEQGains", "setGEQGain", "getGEQGainAll", "setGEQGainAll")

    class Result(
        val classLoaded: Boolean,
        val found: List<String>,
        val missing: List<String>,
        val summary: String
    )

    fun inspect(): Result {
        val cls = try { Class.forName("android.media.audiofx.DtsAudio") } catch (e: Throwable) {
            return Result(false, emptyList(), WANTED,
                "Không nạp được android.media.audiofx.DtsAudio (${e.javaClass.simpleName}).")
        }
        val names = HashSet<String>()
        try { cls.methods.forEach { names.add(it.name) } } catch (_: Throwable) {}
        try { cls.declaredMethods.forEach { names.add(it.name) } } catch (_: Throwable) {}
        val found = WANTED.filter { it in names }
        val missing = WANTED.filter { it !in names }
        val summary = if (names.isEmpty())
            "Nạp được DtsAudio nhưng không liệt kê được hàm (có thể bị hidden-API chặn)."
        else if (found.isEmpty())
            "Nạp được DtsAudio nhưng không thấy hàm GEQ nào trong ${names.size} hàm."
        else
            "Thấy hàm GEQ: ${found.joinToString()}" + (if (missing.isNotEmpty()) " · thiếu: ${missing.joinToString()}" else "") +
                ". Chưa gọi thử nên chưa biết có dùng được từ StretchX."
        return Result(true, found, missing, summary)
    }
}
