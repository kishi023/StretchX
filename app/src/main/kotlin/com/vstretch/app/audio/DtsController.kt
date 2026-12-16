package com.vstretch.app.audio

import android.content.Context

/** Giao thức mức cao với DTS: đọc trạng thái / gửi lệnh. Không giữ state UI — AudioStudio làm việc đó. */
object DtsController {
    class StateRead(
        val result: DtsBroadcastClient.Result,
        val dts: Boolean?,
        val sdk: String?,
        val resultCode: Int?,
        val raw: String
    )

    /** "dtsState" có thể là Boolean / số / chuỗi — chuẩn hóa, không đoán nếu không hiểu. */
    fun parseState(extras: Map<String, Any?>): Boolean? = when (val v = extras["dtsState"]) {
        is Boolean -> v
        is Number -> v.toInt() != 0
        is String -> when (v.trim().lowercase()) {
            "true", "1", "on", "enabled", "y", "yes" -> true
            "false", "0", "off", "disabled", "n", "no" -> false
            else -> null
        }
        else -> null
    }

    fun describe(action: String, extras: Map<String, Any?>): String {
        val sb = StringBuilder("action = $action")
        extras.entries.sortedBy { it.key }.forEach { (k, v) ->
            sb.append("\n").append(k).append(" = ").append(v).append("  (").append(v?.javaClass?.simpleName ?: "null").append(")")
        }
        return sb.toString()
    }

    /**
     * Gửi [action] bằng kiểu requestId đã biết; nếu hết giờ thì thử kiểu còn lại đúng 1 lần.
     * Kiểu nào được DTS trả lời sẽ được nhớ lại.
     */
    fun query(ctx: Context, action: String, cb: (DtsBroadcastClient.Result) -> Unit) {
        val prefs = AudioPrefs(ctx)
        val firstStr = prefs.reqIdMode == "str"
        DtsBroadcastClient.request(ctx, action, firstStr) { r1 ->
            if (r1 is DtsBroadcastClient.Result.Reply) { cb(r1); return@request }
            if (r1 !is DtsBroadcastClient.Result.Timeout) { cb(r1); return@request }
            DtsBroadcastClient.request(ctx, action, !firstStr) { r2 ->
                if (r2 is DtsBroadcastClient.Result.Reply) prefs.reqIdMode = if (firstStr) "int" else "str"
                cb(r2)
            }
        }
    }

    fun readState(ctx: Context, cb: (StateRead) -> Unit) {
        query(ctx, DtsBroadcastClient.ACT_GET_STATE) { r -> cb(toStateRead(r)) }
    }

    fun readInfo(ctx: Context, cb: (StateRead) -> Unit) {
        query(ctx, DtsBroadcastClient.ACT_GET_INFO) { r -> cb(toStateRead(r)) }
    }

    fun send(ctx: Context, enable: Boolean, cb: (DtsBroadcastClient.Result) -> Unit) {
        query(ctx, if (enable) DtsBroadcastClient.ACT_SET_ON else DtsBroadcastClient.ACT_SET_OFF, cb)
    }

    private fun toStateRead(r: DtsBroadcastClient.Result): StateRead {
        if (r !is DtsBroadcastClient.Result.Reply) return StateRead(r, null, null, null, "")
        val ex = r.extras
        return StateRead(r, parseState(ex), ex["sdkVersion"]?.toString(), (ex["resultCode"] as? Number)?.toInt(), describe(r.action, ex))
    }

    /** Đọc độc lập qua Shizuku (UID shell): "DTS Enabled"/"DTS Bypass" trong dumpsys media.audio_flinger. Chỉ để đối chiếu. */
    class Flinger(val enabled: Boolean?, val bypass: Boolean?, val raw: String)

    fun parseFlinger(text: String): Flinger {
        fun yn(key: String): Boolean? {
            val m = Regex(key + "\\s*:\\s*([YNyn])").find(text) ?: return null
            return m.groupValues[1].equals("Y", true)
        }
        return Flinger(yn("DTS Enabled"), yn("DTS Bypass"), text.lines().filter { it.contains("dts", true) }.take(12).joinToString("\n"))
    }
}
