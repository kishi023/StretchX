package com.vstretch.app.audio

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.vstretch.app.Games

/**
 * Gaming EQ theo từng game (cơ chế firmware REDMAGIC Nova). Nguồn trạng thái duy nhất của thẻ "Gaming EQ"; UI chỉ quan sát và gọi hàm ở đây.
 *
 * Quy tắc "không trạng thái giả":
 *  - Profile là dữ liệu của người dùng, lưu độc lập với phần cứng ("Đã lưu").
 *  - "Đã áp dụng" chỉ hiện khi có [EqBackend] thật VÀ đọc lại khớp đủ 10 băng. Hiện chưa có backend nào đạt chuẩn
 *    (xem [EqResolver]) nên luôn là Preview only / Unavailable — không dùng giá trị UI hay dữ liệu đã lưu để giả làm trạng thái DTS.
 *  - Không đụng DTS ON/OFF (AudioStudio.setDts) và không gọi GET/SET DTS nào ở đây.
 */
object GameEqStudio {
    enum class Fg { UNKNOWN, NO_GAME, GAME }
    enum class Geq { CHECKING, LIVE, PREVIEW, UNAVAILABLE }
    enum class Apply { IDLE, PREVIEW, APPLYING, APPLIED, ERROR }
    enum class Level { INFO, OK, WARN, ERR }
    class Status(val level: Level, val text: String)

    private const val THROTTLE_MS = 200L      // chu kỳ gửi khi đang kéo (firmware: debounce ~200 ms)
    private const val APPLY_TIMEOUT_MS = 2500L
    private const val MISS_MAX = 2            // 2 lần liên tiếp không thấy game (~6 s) mới coi là đã rời
    private const val ERR_MAX = 3

    private val ui = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var store: GameEqStore? = null
    private var inited = false
    private var backend: EqBackend? = null

    // ---- trạng thái hiển thị
    var fg: Fg = Fg.UNKNOWN; private set
    var fgNote: String = "Chưa đọc foreground"; private set
    var tracking: Boolean = false; private set
    var activePkg: String? = null; private set      // game đang foreground (null = không có / chưa xác định)
    var editPkg: String = ""; private set           // game đang chỉnh trên giao diện
    var gains: IntArray = IntArray(Eq.BANDS); private set
    var enabled: Boolean = true; private set
    var geq: Geq = Geq.CHECKING; private set
    var geqReason: String = "Đang thăm dò GEQ…"; private set
    var geqDetail: String = ""; private set
    var apply: Apply = Apply.IDLE; private set
    var applyMsg: String = ""; private set
    var savedAt: Long = 0L; private set

    // ---- nội bộ
    private var dragging = false
    private var dirty = false
    private var pendingNotify = false
    private var passivePending = false
    private var errCount = 0
    private var missCount = 0
    private var seq = 0
    private var baseline: IntArray? = null
    private val labels = HashMap<String, String>()

    private val passiveRun = Runnable { passiveSend() }

    // ---------------------------------------------------------------- khởi tạo / vòng đời

    fun init(ctx: Context) {
        if (inited) return
        inited = true
        val a = ctx.applicationContext
        app = a
        val st = GameEqStore(a)
        store = st
        enabled = st.enabled
        GameEqTracker.onResult = { pkg, err -> onForeground(pkg, err) }
        GameEqTracker.onRunState = { on -> tracking = on; notifyUi() }
        val games = try { Games.all(a).map { it.pkg } } catch (_: Throwable) { emptyList() }
        val start = st.editPkg.takeIf { it.isNotBlank() && (st.has(it) || it in games) } ?: games.firstOrNull() ?: ""
        if (start.isNotBlank()) selectGameInternal(start)
        Thread {
            val r = try { EqResolver.resolve() } catch (_: Throwable) { null }
            val p = try { GeqProbe.inspect() } catch (_: Throwable) { null }
            ui.post {
                backend = (r as? EqAvailability.Live)?.backend
                when {
                    backend != null -> { geq = Geq.LIVE; geqReason = "Backend GEQ đã được xác minh." }
                    p != null && !p.classLoaded -> { geq = Geq.UNAVAILABLE; geqReason = p.summary }
                    r is EqAvailability.Preview -> {
                        geq = if (r.status == ApiStatus.UNSUPPORTED) Geq.UNAVAILABLE else Geq.PREVIEW
                        geqReason = r.reason
                    }
                    else -> { geq = Geq.PREVIEW; geqReason = "Chưa xác minh được GEQ — chỉ xem trước." }
                }
                geqDetail = listOfNotNull(p?.summary, (r as? EqAvailability.Preview)?.reason).joinToString("\n")
                notifyUi()
            }
        }.start()
    }

    /** Gọi từ AudioStudio.visible(); idempotent. */
    fun onVisible(ctx: Context, on: Boolean) {
        init(ctx)
        GameEqTracker.setPageVisible(ctx, on)
    }

    fun recheck(ctx: Context) { init(ctx); GameEqTracker.pollNow(ctx) }

    // ---------------------------------------------------------------- truy vấn cho UI

    fun games(): List<String> {
        val a = app ?: return emptyList()
        val fromList = try { Games.all(a).map { it.pkg } } catch (_: Throwable) { emptyList() }
        val extra = (store?.packages() ?: emptyList()) + listOfNotNull(activePkg) + listOf(editPkg)
        return (fromList + extra).filter { it.isNotBlank() }.distinct()
    }

    fun plans(): List<EqPlan> = store?.get(editPkg)?.plans ?: emptyList()
    fun currentPlan(): EqPlan? = store?.get(editPkg)?.current()
    fun gainStr(): String = GameEqCodec.getEqGainStr(gains)
    fun gameLabel(pkg: String): String {
        if (pkg.isBlank()) return "—"
        return labels.getOrPut(pkg) {
            try {
                val pm = app!!.packageManager
                pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
            } catch (_: Throwable) { pkg }
        }
    }

    fun status(): Status {
        val a = activePkg
        return when {
            !enabled -> Status(Level.INFO, "Gaming EQ đang tắt — không áp dụng gì.")
            fg == Fg.UNKNOWN && a == null -> Status(Level.WARN, "Chưa xác định được game đang chạy: $fgNote")
            a == null -> Status(Level.INFO, "Không có game ở foreground — profile chỉ được lưu, chưa áp dụng.")
            editPkg != a -> Status(Level.INFO, "Đang sửa profile của game khác (${gameLabel(a ?: "")} đang chạy) — chưa áp dụng.")
            else -> when (apply) {
                Apply.APPLYING -> Status(Level.INFO, "Đang áp dụng và đọc lại để xác nhận…")
                Apply.APPLIED -> Status(Level.OK, applyMsg)
                Apply.ERROR -> Status(Level.ERR, applyMsg)
                Apply.PREVIEW -> Status(Level.WARN, applyMsg)
                Apply.IDLE -> Status(Level.INFO, "Chưa áp dụng.")
            }
        }
    }

    // ---------------------------------------------------------------- nhận diện game

    private fun isGamePkg(pkg: String): Boolean {
        val a = app ?: return false
        if (pkg == a.packageName) return false
        if (pkg in GameEqDefaults.GUN_FIGHT_PKGS || store?.has(pkg) == true) return true
        return try { Games.all(a).any { it.pkg == pkg } } catch (_: Throwable) { false }
    }

    private fun onForeground(pkg: String?, err: String?) {
        if (store == null) return
        if (err != null || pkg == null) {
            // Không lấy được package -> KHÔNG đoán, không đổi profile. Sau vài lần liền thì coi là chưa xác định.
            if (++errCount >= ERR_MAX) {
                fg = Fg.UNKNOWN
                fgNote = err ?: "không đọc được activity đang hiện"
                if (activePkg != null) exitGame()
            }
            notifyUi(); return
        }
        errCount = 0
        if (isGamePkg(pkg)) {
            missCount = 0
            fg = Fg.GAME; fgNote = pkg
            if (pkg != activePkg) enterGame(pkg)
        } else {
            fgNote = pkg
            if (activePkg != null) { if (++missCount >= MISS_MAX) { fg = Fg.NO_GAME; exitGame() } }
            else fg = Fg.NO_GAME
        }
        notifyUi()
    }

    /** Tương ứng resetEqParams() + getCurrentEqParamsFromDb() của firmware: bỏ trạng thái game cũ, nạp đúng profile game mới. */
    private fun enterGame(pkg: String) {
        cancelPending()
        activePkg = pkg
        baseline = null
        seq++
        selectGameInternal(pkg)
        applyFull()
    }

    private fun exitGame() {
        cancelPending()
        val was = activePkg
        activePkg = null
        missCount = 0
        seq++
        if (was != null && backend != null && baseline != null) liveRestore()
        apply = Apply.IDLE; applyMsg = ""
    }

    private fun selectGameInternal(pkg: String) {
        val st = store ?: return
        editPkg = pkg
        st.editPkg = pkg
        val plan = st.ensure(pkg).current()
        gains = plan.gains.copyOf()                    // gain của game trước không bao giờ ở lại
        savedAt = plan.updateTime
        dirty = false
    }

    // ---------------------------------------------------------------- thao tác của người dùng

    fun selectGame(pkg: String) {
        cancelPending(); dragging = false
        selectGameInternal(pkg)
        if (pkg == activePkg) applyFull() else { apply = Apply.IDLE; applyMsg = "" }
        notifyUi()
    }

    fun selectPlan(id: String) {
        val st = store ?: return
        cancelPending(); dragging = false
        st.select(editPkg, id)
        val p = st.get(editPkg)?.current() ?: return
        gains = p.gains.copyOf(); savedAt = p.updateTime; dirty = false
        if (editPkg == activePkg) applyFull()          // đổi profile => áp dụng đủ 10 băng
        notifyUi()
    }

    fun createPlan(name: String, template: IntArray) {
        val st = store ?: return
        cancelPending(); dragging = false
        val p = st.createPlan(editPkg, name, template)
        gains = p.gains.copyOf(); savedAt = p.updateTime; dirty = false
        if (editPkg == activePkg) applyFull()
        notifyUi()
    }

    fun renamePlan(name: String): Boolean {
        val p = currentPlan() ?: return false
        val ok = store?.rename(editPkg, p.id, name) ?: false
        notifyUi()
        return ok
    }

    fun resetPlan() {
        val st = store ?: return
        val p = currentPlan() ?: return
        cancelPending(); dragging = false
        val g = st.resetPlan(editPkg, p.id) ?: return
        gains = g; savedAt = System.currentTimeMillis(); dirty = false
        if (editPkg == activePkg) applyFull()
        notifyUi()
    }

    fun deletePlan(): Boolean {
        val st = store ?: return false
        val p = currentPlan() ?: return false
        cancelPending(); dragging = false
        val ok = st.deletePlan(editPkg, p.id)
        if (ok) {
            val cur = st.get(editPkg)?.current()
            if (cur != null) { gains = cur.gains.copyOf(); savedAt = cur.updateTime; dirty = false }
            if (editPkg == activePkg) applyFull()
        }
        notifyUi()
        return ok
    }

    fun setEnabled(on: Boolean) {
        val st = store ?: return
        cancelPending()
        enabled = on
        st.enabled = on
        if (activePkg != null) { if (on) applyFull() else { apply = Apply.IDLE; applyMsg = ""; if (backend != null) liveRestore() } }
        notifyUi()
    }

    // ---------------------------------------------------------------- kéo slider

    /** Đang kéo: cập nhật giá trị nội bộ; nếu có backend thật thì gửi giá trị MỚI NHẤT mỗi ~200 ms. Không đụng UI (tránh dựng lại giữa lúc kéo). */
    fun onBand(i: Int, g: Int) {
        if (i !in 0 until Eq.BANDS) return
        dragging = true; dirty = true
        gains[i] = Eq.clamp(g)
        if (backend != null && enabled && editPkg == activePkg && !passivePending) {
            passivePending = true
            ui.postDelayed(passiveRun, THROTTLE_MS)
        }
    }

    private fun passiveSend() {
        passivePending = false
        val be = backend ?: return
        if (!dragging || !enabled || editPkg != activePkg) return
        be.write(gains.copyOf()) { _, _ -> }           // fire-and-forget; kết quả chính thức chỉ tính ở lần commit
    }

    /** Thả slider: gửi ngay, lưu đủ 10 băng vào profile hiện tại. */
    fun commit() {
        ui.removeCallbacks(passiveRun); passivePending = false
        dragging = false
        val st = store
        val p = currentPlan()
        val changed = dirty || pendingNotify
        if (dirty && st != null && p != null) {
            dirty = false
            st.setGains(editPkg, p.id, gains)
            savedAt = System.currentTimeMillis()
            if (editPkg == activePkg) applyFull()
        }
        pendingNotify = false
        if (changed) notifyUi(force = true)
    }

    // ---------------------------------------------------------------- áp dụng

    private fun applyFull() {
        if (activePkg == null) return
        if (!enabled) { apply = Apply.IDLE; applyMsg = ""; return }
        val be = backend
        if (be == null) {
            apply = Apply.PREVIEW
            applyMsg = if (geq == Geq.UNAVAILABLE) "Unavailable: không gọi được DTS GEQ — profile đã lưu nhưng KHÔNG áp dụng vào âm thanh."
            else "Preview only: profile đã lưu, chưa áp dụng vào DTS (GEQ chưa được xác minh trên máy)."
            return
        }
        val target = gains.copyOf()
        val my = ++seq
        apply = Apply.APPLYING; applyMsg = ""
        ui.postDelayed({
            if (seq == my && apply == Apply.APPLYING) { apply = Apply.ERROR; applyMsg = "Hết thời gian chờ DTS — chưa xác nhận được kết quả."; notifyUi() }
        }, APPLY_TIMEOUT_MS)
        fun doWrite() {
            be.write(target) { ok, msg ->
                ui.post {
                    if (seq != my) return@post
                    if (!ok) { apply = Apply.ERROR; applyMsg = "Ghi GEQ thất bại: $msg"; notifyUi(); return@post }
                    be.read { rb, m ->
                        ui.post {
                            if (seq != my) return@post
                            if (rb != null && rb.size == Eq.BANDS && rb.contentEquals(target)) {
                                apply = Apply.APPLIED; applyMsg = "Đã áp dụng (đọc lại khớp đủ 10 băng)."
                            } else {
                                apply = Apply.ERROR
                                applyMsg = "Đã gửi nhưng đọc lại không khớp${if (m.isNotBlank()) " ($m)" else ""} — không coi là thành công."
                            }
                            notifyUi()
                        }
                    }
                }
            }
        }
        if (baseline == null) be.read { b, _ -> ui.post { if (seq == my) { baseline = b; doWrite() } } } else doWrite()
    }

    /** Rời game / tắt EQ: trả về gain đã đọc được trước khi áp dụng (chỉ khi có backend thật và có baseline). */
    private fun liveRestore() {
        val be = backend ?: return
        val b = baseline ?: return
        be.write(b.copyOf()) { _, _ -> }
        baseline = null
    }

    private fun cancelPending() {
        ui.removeCallbacks(passiveRun); passivePending = false
    }

    private fun notifyUi(force: Boolean = false) {
        if (dragging && !force) { pendingNotify = true; return }
        pendingNotify = false
        AudioStudio.notifyChanged()
    }
}
