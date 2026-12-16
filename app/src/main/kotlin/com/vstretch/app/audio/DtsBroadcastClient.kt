package com.vstretch.app.audio

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Kênh broadcast tới DtsBroadcastManager (receiver exported của DTS Ultra).
 *  - Gửi broadcast tường minh (setComponent) kèm appPackage = package CỦA STRETCHX và requestId.
 *  - Nhận phản hồi bằng MỘT receiver đăng ký động, đếm tham chiếu (acquire/release) => không đăng ký trùng, luôn hủy đúng lúc.
 *  - Hàng đợi tuần tự, mỗi lệnh có timeout. Gửi thành công KHÔNG đồng nghĩa DTS đã trả lời: chỉ Reply mới là bằng chứng.
 * Chỉ gọi từ luồng chính.
 */
object DtsBroadcastClient {
    const val ACT_GET_STATE = "dts.dtssdk.intent.action.GET_DTS_STATE"
    const val ACT_SET_ON = "dts.dtssdk.intent.action.SET_DTS_ENABLED"
    const val ACT_SET_OFF = "dts.dtssdk.intent.action.SET_DTS_DISABLED"
    const val ACT_GET_INFO = "dts.dtssdk.intent.action.GET_INFO"

    const val RES_STATE_CHANGED = "dts.dtssdk.intent.status.DTS_STATE_CHANGED"
    const val RES_GET = "dts.dtssdk.intent.status.GET_DTS_RESULT"
    const val RES_INFO = "dts.dtssdk.intent.status.GET_SDK_INFO_RESULT"
    const val RES_SET = "dts.dtssdk.intent.status.SET_DTS_RESULT"
    const val RES_UNSUPPORTED = "dts.dtssdk.intent.status.UNSUPPORTED_INTENT"
    private val RESPONSES = listOf(RES_STATE_CHANGED, RES_GET, RES_INFO, RES_SET, RES_UNSUPPORTED)

    sealed class Result {
        class Reply(val action: String, val extras: Map<String, Any?>) : Result()
        object Timeout : Result()
        class Failed(val reason: String, val denied: Boolean = false) : Result()
    }

    private class Job(val action: String, val idAsString: Boolean, val timeoutMs: Long, val cb: (Result) -> Unit) {
        var id = 0
        var timeout: Runnable? = null
    }

    private val h = Handler(Looper.getMainLooper())
    private var appCtx: Context? = null
    private var holders = 0
    private var registered = false
    private var nextId = 1
    private var current: Job? = null
    private val queue = ArrayDeque<Job>()

    /** Nhận cả phản hồi không do mình yêu cầu (vd. DTS_STATE_CHANGED khi người dùng đổi trong app DTS). */
    var onUnsolicited: ((String, Map<String, Any?>) -> Unit)? = null

    private val rx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val act = i.action ?: return
            @Suppress("DEPRECATION")
            val ex: Map<String, Any?> = i.extras?.let { b -> b.keySet().associateWith { k -> b.get(k) } } ?: emptyMap()
            val j = current
            val rid = ex["requestId"]
            if (j != null && act != RES_STATE_CHANGED && (rid == null || rid.toString() == j.id.toString())) {
                finish(Result.Reply(act, ex))
            } else {
                onUnsolicited?.invoke(act, ex)
            }
        }
    }

    fun acquire(ctx: Context) {
        appCtx = ctx.applicationContext
        holders++
        if (!registered) register()
    }

    fun release() {
        holders = (holders - 1).coerceAtLeast(0)
        if (holders == 0 && registered) unregister()
    }

    private fun register() {
        val ctx = appCtx ?: return
        val f = IntentFilter().apply { RESPONSES.forEach { addAction(it) } }
        registered = try {
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(rx, f, Context.RECEIVER_EXPORTED)
            else ctx.registerReceiver(rx, f)
            true
        } catch (_: Throwable) { false }
    }

    private fun unregister() {
        try { appCtx?.unregisterReceiver(rx) } catch (_: Throwable) {}
        registered = false
    }

    fun request(ctx: Context, action: String, idAsString: Boolean, timeoutMs: Long = 1800L, cb: (Result) -> Unit) {
        acquire(ctx)
        queue.addLast(Job(action, idAsString, timeoutMs, cb))
        pump()
    }

    private fun pump() {
        if (current != null) return
        val j = queue.removeFirstOrNull() ?: return
        current = j
        j.id = nextId++
        val ctx = appCtx
        if (ctx == null) { finish(Result.Failed("Không có context")); return }
        val i = Intent(j.action)
            .setComponent(ComponentName(AudioSystem.DTS_PKG, AudioSystem.DTS_RECEIVER))
            .putExtra("appPackage", ctx.packageName)
        if (j.idAsString) i.putExtra("requestId", j.id.toString()) else i.putExtra("requestId", j.id)
        val t = Runnable { if (current === j) finish(Result.Timeout) }
        j.timeout = t
        h.postDelayed(t, j.timeoutMs)
        try {
            ctx.sendBroadcast(i)
        } catch (e: SecurityException) {
            finish(Result.Failed("Quyền bị từ chối: ${e.message}", denied = true))
        } catch (e: Exception) {
            finish(Result.Failed(e.message ?: e.javaClass.simpleName))
        }
    }

    private fun finish(r: Result) {
        val j = current ?: return
        j.timeout?.let { h.removeCallbacks(it) }
        current = null
        release()
        try { j.cb(r) } finally { pump() }
    }
}
