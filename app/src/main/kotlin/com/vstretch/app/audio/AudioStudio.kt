package com.vstretch.app.audio

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.vstretch.app.Shizu

/**
 * Nguồn trạng thái duy nhất của Gaming Audio Studio (UI chỉ quan sát và gọi các hàm ở đây).
 * Nguyên tắc: chỉ báo THÀNH CÔNG sau khi đọc lại thấy đúng; mọi trạng thái không chắc đều giữ nguyên là "chưa xác minh".
 */
object AudioStudio {
    private val ui = Handler(Looper.getMainLooper())
    var listener: (() -> Unit)? = null
    var s: AudioUiState = AudioUiState()
        private set

    /** Giá trị EQ đang chỉnh (CHỈ xem trước — chưa phát vào DTS). */
    var eqGains: IntArray = IntArray(Eq.BANDS)
        private set
    var previewOn: Boolean = true
        private set

    private var loaded = false
    private var lastRefresh = 0L
    private var listening = false

    private fun upd(f: (AudioUiState) -> AudioUiState) { s = f(s); listener?.invoke() }

    /** Cho GameEqStudio báo UI dựng lại (một cửa duy nhất tới listener của MainActivity). */
    fun notifyChanged() { listener?.invoke() }

    fun init(ctx: Context) {
        if (loaded) return
        loaded = true
        val p = AudioPrefs(ctx)
        eqGains = Eq.normalize(p.editGains)
        previewOn = p.previewOn
        val cap = try { ControlCap.valueOf(p.controlCap) } catch (_: Exception) { ControlCap.UNVERIFIED }
        s = s.copy(control = cap, controlDetail = p.controlNote)
    }

    // ---------------------------------------------------------------- vòng đời hiển thị trang

    /** Gọi khi trang Âm thanh hiện/ẩn. Giữ receiver phản hồi DTS đúng khi trang đang hiển thị, hủy khi ẩn. */
    fun visible(ctx: Context, on: Boolean) {
        init(ctx)
        GameEqStudio.onVisible(ctx, on)   // Gaming EQ: theo dõi game foreground chỉ khi trang hiển thị hoặc có phiên game
        if (on && !listening) {
            listening = true
            DtsBroadcastClient.acquire(ctx)
            DtsBroadcastClient.onUnsolicited = { act, ex -> onUnsolicited(act, ex) }
            if (System.currentTimeMillis() - lastRefresh > 20_000L && !s.loading) refresh(ctx) {}
        } else if (!on && listening) {
            listening = false
            DtsBroadcastClient.onUnsolicited = null
            DtsBroadcastClient.release()
        }
    }

    private fun onUnsolicited(act: String, ex: Map<String, Any?>) {
        val v = DtsController.parseState(ex) ?: return
        if (act == DtsBroadcastClient.RES_STATE_CHANGED || act == DtsBroadcastClient.RES_GET) {
            upd { it.copy(dts = v, dtsAt = System.currentTimeMillis(), link = LinkKind.CONNECTED, linkDetail = "DTS báo thay đổi trạng thái") }
        }
    }

    // ---------------------------------------------------------------- làm mới trạng thái

    fun refresh(ctx: Context, done: (Boolean) -> Unit = {}) {
        init(ctx)
        if (s.loading) { done(false); return }
        upd { it.copy(loading = true, link = LinkKind.LOADING, linkDetail = "Đang kiểm tra DTS…") }
        val app = ctx.applicationContext
        Thread {
            val pkg = AudioSystem.packageInfo(app)
            val recv = pkg != null && AudioSystem.receiverResolves(app)
            val perm = AudioSystem.permissionGranted(app)
            val route = AudioSystem.route(app)
            val eff = AudioSystem.dtsEffect()
            val eq = EqResolver.resolve()
            ui.post {
                val eqS = (eq as? EqAvailability.Preview)?.status ?: ApiStatus.VERIFIED
                val eqR = (eq as? EqAvailability.Preview)?.reason ?: "Backend EQ khả dụng"
                val base = s.copy(
                    route = route.primary, routeDevices = route.all, dtsEffectPresent = eff.first,
                    eqStatus = eqS, eqReason = eqR, sdkVersion = s.sdkVersion
                )
                when {
                    pkg == null -> finishRefresh(base.copy(loading = false, link = LinkKind.DISCONNECTED, dts = null,
                        linkDetail = "Chưa cài DTS Ultra (${AudioSystem.DTS_PKG})"), false, done)
                    !recv -> finishRefresh(base.copy(loading = false, link = LinkKind.UNSUPPORTED, dts = null,
                        linkDetail = "Package Manager không resolve được receiver ${AudioSystem.DTS_RECEIVER}"), false, done)
                    !perm -> finishRefresh(base.copy(loading = false, link = LinkKind.DENIED, dts = null,
                        linkDetail = "Chưa được cấp quyền ${AudioSystem.DTS_PERMISSION}"), false, done)
                    else -> {
                        s = base
                        DtsController.readState(app) { r -> onRead(r, base, done) }
                    }
                }
            }
        }.start()
    }

    private fun onRead(r: DtsController.StateRead, base: AudioUiState, done: (Boolean) -> Unit) {
        val now = System.currentTimeMillis()
        when (val res = r.result) {
            is DtsBroadcastClient.Result.Reply -> {
                if (r.dts != null) {
                    finishRefresh(base.copy(loading = false, link = LinkKind.CONNECTED, linkDetail = "Đọc được trạng thái DTS",
                        dts = r.dts, dtsAt = now, sdkVersion = r.sdk ?: base.sdkVersion, lastRaw = r.raw), true, done)
                } else if (res.action == DtsBroadcastClient.RES_UNSUPPORTED) {
                    finishRefresh(base.copy(loading = false, link = LinkKind.UNSUPPORTED, dts = null,
                        linkDetail = "DTS trả UNSUPPORTED_INTENT cho GET_DTS_STATE", lastRaw = r.raw), false, done)
                } else {
                    finishRefresh(base.copy(loading = false, link = LinkKind.ERROR, dts = null,
                        linkDetail = "DTS trả lời nhưng không có dtsState đọc được (xem chi tiết)", lastRaw = r.raw), false, done)
                }
            }
            is DtsBroadcastClient.Result.Timeout -> finishRefresh(base.copy(loading = false, link = LinkKind.ERROR, dts = null,
                linkDetail = "DTS không phản hồi (đã thử requestId dạng số và chuỗi). Chưa xác minh được API trả lời ứng dụng bên thứ ba."), false, done)
            is DtsBroadcastClient.Result.Failed -> finishRefresh(base.copy(loading = false,
                link = if (res.denied) LinkKind.DENIED else LinkKind.ERROR, dts = null, linkDetail = res.reason), false, done)
        }
    }

    private fun finishRefresh(state: AudioUiState, ok: Boolean, done: (Boolean) -> Unit) {
        lastRefresh = System.currentTimeMillis()
        s = state
        listener?.invoke()
        done(ok)
    }

    // ---------------------------------------------------------------- điều khiển DTS

    fun canControl(): Boolean =
        s.link == LinkKind.CONNECTED && s.dts != null && s.control != ControlCap.READ_ONLY && s.control != ControlCap.BLOCKED

    /** Cho phép thử xác minh lại điều khiển (đặt về UNVERIFIED). */
    fun resetControlVerification(ctx: Context) {
        val p = AudioPrefs(ctx)
        p.controlCap = ControlCap.UNVERIFIED.name; p.controlNote = ""; p.controlAt = 0L
        upd { it.copy(control = ControlCap.UNVERIFIED, controlDetail = "") }
    }

    /**
     * Gửi SET, đợi, rồi ĐỌC LẠI. Chỉ khi đọc lại khớp mới báo thành công và đánh dấu VERIFIED.
     * Nếu đọc lại không đổi => READ_ONLY (đã gửi lệnh nhưng DTS không đổi). Có Shizuku thì đối chiếu thêm AudioFlinger.
     */
    fun setDts(ctx: Context, enable: Boolean, done: (ok: Boolean, message: String) -> Unit) {
        init(ctx)
        if (!canControl()) { done(false, "Chưa thể điều khiển: ${s.controlDetail.ifBlank { s.linkDetail }}"); return }
        if (s.busyControl) { done(false, "Đang xử lý lệnh trước đó"); return }
        val app = ctx.applicationContext
        upd { it.copy(busyControl = true) }
        DtsController.send(app, enable) { sent ->
            val setAction = (sent as? DtsBroadcastClient.Result.Reply)?.action
            ui.postDelayed({
                DtsController.readState(app) { rb ->
                    val p = AudioPrefs(app)
                    val now = System.currentTimeMillis()
                    val after = rb.dts
                    if (after == null) {
                        upd { it.copy(busyControl = false) }
                        done(false, "Đã gửi lệnh nhưng không đọc lại được trạng thái DTS — chưa xác nhận được kết quả.")
                    } else if (after == enable) {
                        p.controlCap = ControlCap.VERIFIED.name; p.controlAt = now
                        p.controlNote = "Đã xác minh: gửi lệnh rồi đọc lại thấy DTS đổi sang ${if (enable) "BẬT" else "TẮT"}."
                        upd { it.copy(busyControl = false, dts = after, dtsAt = now, control = ControlCap.VERIFIED,
                            controlDetail = p.controlNote, lastRaw = rb.raw.ifBlank { it.lastRaw }) }
                        crossCheck(app, enable)
                        done(true, "DTS đã ${if (enable) "BẬT" else "TẮT"} (đã đọc lại xác nhận)")
                    } else {
                        val unsupported = setAction == DtsBroadcastClient.RES_UNSUPPORTED
                        val cap = if (unsupported) ControlCap.BLOCKED else ControlCap.READ_ONLY
                        p.controlCap = cap.name; p.controlAt = now
                        p.controlNote = if (unsupported) "DTS trả UNSUPPORTED_INTENT cho lệnh SET."
                        else "Đã gửi SET nhưng đọc lại DTS không đổi — chỉ đọc được trạng thái (Read-only)."
                        upd { it.copy(busyControl = false, dts = after, dtsAt = now, control = cap, controlDetail = p.controlNote) }
                        done(false, p.controlNote)
                    }
                }
            }, 500L)
        }
    }

    /** Đối chiếu độc lập (nếu có Shizuku): AudioFlinger có đúng "DTS Enabled" như vừa đặt? Chỉ ghi chú, không đổi kết luận. */
    private fun crossCheck(app: Context, enable: Boolean) {
        if (!Shizu.granted()) return
        Shizu.exec("dumpsys media.audio_flinger | grep -i dts") { out ->
            if (out.startsWith("ERR")) return@exec
            val f = DtsController.parseFlinger(out)
            if (f.enabled != null && f.enabled != enable) {
                val note = s.controlDetail + " (Lưu ý: AudioFlinger đang báo DTS Enabled=${if (f.enabled) "Y" else "N"} — lệch với trạng thái vừa đặt.)"
                AudioPrefs(app).controlNote = note
                upd { it.copy(control = ControlCap.VERIFIED, controlDetail = note) }
            }
        }
    }

    // ---------------------------------------------------------------- EQ xem trước + preset (không tác động hệ thống)

    fun setBand(ctx: Context, i: Int, g: Int) { eqGains[i] = Eq.clamp(g) }
    fun commitEq(ctx: Context) { AudioPrefs(ctx).editGains = eqGains; listener?.invoke() }

    fun setPreviewOn(ctx: Context, on: Boolean) { previewOn = on; AudioPrefs(ctx).previewOn = on; listener?.invoke() }

    fun loadPreset(ctx: Context, p: AudioPreset) { eqGains = Eq.normalize(p.gains.copyOf()); AudioPrefs(ctx).editGains = eqGains; listener?.invoke() }
    fun resetEq(ctx: Context) { eqGains = IntArray(Eq.BANDS); AudioPrefs(ctx).editGains = eqGains; listener?.invoke() }

    fun saveUserPreset(ctx: Context, name: String): AudioPreset {
        val prefs = AudioPrefs(ctx)
        val list = prefs.userPresets().toMutableList()
        val p = AudioPreset("u" + System.currentTimeMillis(), name.trim().take(24).ifBlank { "Custom" }, "Preset do bạn lưu", 0,
            eqGains.copyOf(), builtin = false)
        list.add(p)
        prefs.saveUserPresets(list)
        listener?.invoke()
        return p
    }

    fun deleteUserPreset(ctx: Context, id: String) {
        val prefs = AudioPrefs(ctx)
        prefs.saveUserPresets(prefs.userPresets().filter { it.id != id })
        listener?.invoke()
    }

    // ---------------------------------------------------------------- chẩn đoán

    fun runDiagnostics(ctx: Context, done: (Boolean) -> Unit = {}) {
        init(ctx)
        if (s.diagRunning) { done(false); return }
        upd { it.copy(diagRunning = true, diagStep = 0, diagTotal = AudioDiagnostics.TOTAL, reports = emptyList()) }
        AudioDiagnostics.run(ctx.applicationContext,
            progress = { list -> upd { it.copy(reports = list, diagStep = list.size) } },
            finished = { list, raw ->
                upd { it.copy(diagRunning = false, reports = list, reportRaw = raw, reportAt = System.currentTimeMillis(), diagStep = list.size) }
                done(true)
            })
    }
}
