package com.vstretch.app.audio

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.vstretch.app.SessionService
import com.vstretch.app.Shizu

/**
 * Nhận diện package đang ở foreground cho Gaming EQ. Dùng lại đúng cơ chế của SessionService (lệnh shell qua Shizuku:
 * `dumpsys activity activities | grep ResumedActivity`) — không thêm Service mới.
 *  - Firmware theo dõi Settings.Global["nubia_game_mode"] bằng ContentObserver: ở đây observer chỉ để kích hoạt đọc NGAY;
 *    máy không có khóa này thì chỉ còn vòng thăm dò định kỳ.
 *  - Chỉ chạy khi trang Âm thanh đang hiển thị HOẶC đang có phiên game của StretchX (SessionService.running != null).
 *    Ngoài hai trường hợp đó dừng hẳn (không âm thầm chạy nền).
 * Chỉ dùng trên luồng chính. Tracker không biết đâu là "game": chỉ báo package; GameEqStudio quyết định.
 */
object GameEqTracker {
    private const val POLL_MS = 3000L
    private const val CMD = "dumpsys activity activities 2>/dev/null | grep ResumedActivity | head -n 4"
    private val PKG_RE = Regex("\\s([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)/")

    private val h = Handler(Looper.getMainLooper())
    private var appCtx: Context? = null
    private var pageVisible = false
    private var running = false
    private var busy = false
    private var again = false
    private var observer: ContentObserver? = null

    /** (package foreground hoặc null, lỗi hoặc null). */
    var onResult: ((String?, String?) -> Unit)? = null
    var onRunState: ((Boolean) -> Unit)? = null

    val active: Boolean get() = running

    private val tick = Runnable { poll() }

    private fun shouldRun() = pageVisible || SessionService.running != null

    fun setPageVisible(ctx: Context, on: Boolean) {
        appCtx = ctx.applicationContext
        pageVisible = on
        if (shouldRun()) start() else if (running) stop()
    }

    /** Đọc lại ngay (nút "Kiểm tra lại"). */
    fun pollNow(ctx: Context) {
        appCtx = ctx.applicationContext
        if (!running) { if (shouldRun()) start() else return }
        h.removeCallbacks(tick)
        if (busy) again = true else poll()
    }

    private fun start() {
        if (running) return
        running = true
        registerObserver()
        onRunState?.invoke(true)
        h.removeCallbacks(tick)
        h.post(tick)
    }

    private fun stop() {
        if (!running) return
        running = false
        again = false
        h.removeCallbacks(tick)
        unregisterObserver()
        onRunState?.invoke(false)
    }

    private fun poll() {
        if (!running) return
        if (!shouldRun()) { stop(); return }
        if (busy) { again = true; return }
        if (!Shizu.granted()) {
            onResult?.invoke(null, "Shizuku chưa chạy hoặc chưa cấp quyền")
            h.postDelayed(tick, POLL_MS)
            return
        }
        busy = true
        Shizu.exec(CMD) { out ->
            busy = false
            if (!running) return@exec
            if (out.startsWith("ERR")) onResult?.invoke(null, out)
            else onResult?.invoke(parse(out), null)
            if (again) { again = false; h.removeCallbacks(tick); h.post(tick) }
            else { h.removeCallbacks(tick); h.postDelayed(tick, POLL_MS) }
        }
    }

    /** Lấy package của dòng topResumedActivity nếu có, không thì dòng ResumedActivity đầu tiên. Không parse được -> null (không đoán). */
    fun parse(out: String): String? {
        val lines = out.lines().filter { it.contains("ResumedActivity") }
        val line = lines.firstOrNull { it.contains("topResumedActivity") } ?: lines.firstOrNull() ?: return null
        return PKG_RE.find(line)?.groupValues?.get(1)
    }

    private fun registerObserver() {
        val ctx = appCtx ?: return
        try {
            val obs = object : ContentObserver(h) {
                override fun onChange(selfChange: Boolean) { pollNow(ctx) }
            }
            ctx.contentResolver.registerContentObserver(Settings.Global.getUriFor("nubia_game_mode"), false, obs)
            observer = obs
        } catch (_: Throwable) { observer = null }
    }

    private fun unregisterObserver() {
        val obs = observer ?: return
        try { appCtx?.contentResolver?.unregisterContentObserver(obs) } catch (_: Throwable) {}
        observer = null
    }
}
