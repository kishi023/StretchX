package com.vstretch.app.audio

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.vstretch.app.BuildConfig
import com.vstretch.app.Shizu
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Chẩn đoán (prototype chạy NGAY TRÊN thiết bị): mỗi API được phân loại VERIFIED / PARTIAL / BLOCKED / UNVERIFIED / UNSUPPORTED
 * dựa trên bằng chứng chạy thật bằng UID của StretchX. Kết quả của Termux/Shizuku shell KHÔNG được dùng để kết luận quyền của StretchX.
 * Không tự đổi trạng thái DTS: mục "Điều khiển (SET)" chỉ phản ánh lần thử có xác nhận của người dùng.
 */
object AudioDiagnostics {
    const val TOTAL = 12
    private val ui = Handler(Looper.getMainLooper())

    fun run(app: Context, progress: (List<ApiReport>) -> Unit, finished: (List<ApiReport>, String) -> Unit) {
        val reports = ArrayList<ApiReport>()
        val raw = StringBuilder()
        fun add(r: ApiReport) { reports.add(r); progress(ArrayList(reports)) }

        Thread {
            val pkg = AudioSystem.packageInfo(app)
            val recv = pkg != null && AudioSystem.receiverResolves(app)
            val declared = AudioSystem.permissionDeclared(app)
            val granted = AudioSystem.permissionGranted(app)
            val eff = AudioSystem.dtsEffect()
            val route = AudioSystem.route(app)
            val eq = EqResolver.resolve()
            val prefs = AudioPrefs(app)
            ui.post { stepPackage(app, pkg, recv, declared, granted, eff, route, eq, prefs, ::add, raw, reports, progress, finished) }
        }.start()
    }

    private fun stepPackage(
        app: Context, pkg: AudioSystem.Pkg?, recv: Boolean, declared: Boolean, granted: Boolean,
        eff: Pair<Boolean, String>, route: AudioSystem.Route, eq: EqAvailability, prefs: AudioPrefs,
        add: (ApiReport) -> Unit, raw: StringBuilder, reports: ArrayList<ApiReport>,
        progress: (List<ApiReport>) -> Unit, finished: (List<ApiReport>, String) -> Unit
    ) {
        add(if (pkg != null) ApiReport("pkg", "DTS Ultra đã cài", ApiStatus.VERIFIED,
            "${AudioSystem.DTS_PKG} · phiên bản ${pkg.versionName} (code ${pkg.versionCode})")
        else ApiReport("pkg", "DTS Ultra đã cài", ApiStatus.UNSUPPORTED, "Không thấy ${AudioSystem.DTS_PKG} trên thiết bị này"))

        add(if (recv) ApiReport("recv", "Broadcast receiver DtsBroadcastManager", ApiStatus.VERIFIED,
            "Package Manager resolve được ${AudioSystem.DTS_RECEIVER} cho action GET_DTS_STATE")
        else ApiReport("recv", "Broadcast receiver DtsBroadcastManager", if (pkg == null) ApiStatus.UNSUPPORTED else ApiStatus.BLOCKED,
            "Không resolve được receiver (không cài DTS, hoặc bị ẩn bởi package visibility)"))

        add(when {
            granted -> ApiReport("perm", "Quyền ${AudioSystem.DTS_PERMISSION}", ApiStatus.VERIFIED, "Đã khai báo trong manifest StretchX và hệ thống đã cấp")
            declared -> ApiReport("perm", "Quyền ${AudioSystem.DTS_PERMISSION}", ApiStatus.BLOCKED, "Đã khai báo nhưng hệ thống chưa cấp cho StretchX")
            else -> ApiReport("perm", "Quyền ${AudioSystem.DTS_PERMISSION}", ApiStatus.BLOCKED, "Manifest StretchX chưa khai báo quyền này")
        })

        if (pkg == null || !recv || !granted) {
            val why = "Bỏ qua vì điều kiện trước chưa đạt"
            add(ApiReport("get", "Đọc trạng thái DTS (GET_DTS_STATE)", ApiStatus.UNVERIFIED, why))
            add(ApiReport("info", "Thông tin SDK (GET_INFO)", ApiStatus.UNVERIFIED, why))
            stepRest(app, eff, route, eq, prefs, add, raw, reports, finished)
            return
        }

        DtsController.readState(app) { g ->
            add(describeGet("get", "Đọc trạng thái DTS (GET_DTS_STATE)", g, requireState = true))
            raw.append("[GET_DTS_STATE]\n").append(if (g.raw.isBlank()) "(không có phản hồi: ${resultName(g.result)})" else g.raw).append("\n\n")
            DtsController.readInfo(app) { i ->
                add(describeGet("info", "Thông tin SDK (GET_INFO)", i, requireState = false))
                raw.append("[GET_INFO]\n").append(if (i.raw.isBlank()) "(không có phản hồi: ${resultName(i.result)})" else i.raw).append("\n\n")
                stepRest(app, eff, route, eq, prefs, add, raw, reports, finished)
            }
        }
    }

    private fun resultName(r: DtsBroadcastClient.Result) = when (r) {
        is DtsBroadcastClient.Result.Reply -> "reply ${r.action}"
        is DtsBroadcastClient.Result.Timeout -> "hết giờ"
        is DtsBroadcastClient.Result.Failed -> "lỗi: ${r.reason}"
    }

    private fun describeGet(id: String, title: String, r: DtsController.StateRead, requireState: Boolean): ApiReport {
        return when (val res = r.result) {
            is DtsBroadcastClient.Result.Reply -> when {
                res.action == DtsBroadcastClient.RES_UNSUPPORTED -> ApiReport(id, title, ApiStatus.UNSUPPORTED, "DTS trả UNSUPPORTED_INTENT")
                requireState && r.dts == null -> ApiReport(id, title, ApiStatus.PARTIAL, "DTS có trả lời (${res.action}) nhưng không đọc được dtsState")
                else -> ApiReport(id, title, ApiStatus.VERIFIED,
                    "Có phản hồi ${res.action}" + (r.dts?.let { " · DTS ${if (it) "BẬT" else "TẮT"}" } ?: "") +
                        (r.sdk?.let { " · SDK $it" } ?: "") + (r.resultCode?.let { " · resultCode=$it" } ?: ""))
            }
            is DtsBroadcastClient.Result.Timeout -> ApiReport(id, title, ApiStatus.UNVERIFIED,
                "Gửi được nhưng DTS không phản hồi trong thời gian chờ — chưa chứng minh API trả lời ứng dụng bên thứ ba")
            is DtsBroadcastClient.Result.Failed -> ApiReport(id, title, if (res.denied) ApiStatus.BLOCKED else ApiStatus.UNVERIFIED, res.reason)
        }
    }

    private fun stepRest(
        app: Context, eff: Pair<Boolean, String>, route: AudioSystem.Route, eq: EqAvailability, prefs: AudioPrefs,
        add: (ApiReport) -> Unit, raw: StringBuilder, reports: ArrayList<ApiReport>,
        finished: (List<ApiReport>, String) -> Unit
    ) {
        val cap = try { ControlCap.valueOf(prefs.controlCap) } catch (_: Exception) { ControlCap.UNVERIFIED }
        val note = prefs.controlNote
        add(when (cap) {
            ControlCap.VERIFIED -> ApiReport("set", "Điều khiển DTS (SET)", ApiStatus.VERIFIED, note.ifBlank { "Đã xác minh bằng gửi lệnh + đọc lại" })
            ControlCap.READ_ONLY -> ApiReport("set", "Điều khiển DTS (SET)", ApiStatus.PARTIAL, note.ifBlank { "Chỉ đọc được trạng thái" })
            ControlCap.BLOCKED -> ApiReport("set", "Điều khiển DTS (SET)", ApiStatus.BLOCKED, note)
            ControlCap.UNVERIFIED -> ApiReport("set", "Điều khiển DTS (SET)", ApiStatus.UNVERIFIED,
                "Chưa thử. Chẩn đoán không tự đổi âm thanh — hãy dùng công tắc DTS (có xác nhận) để kiểm chứng.")
        })

        add(if (eff.first) ApiReport("uuid", "Audio effect DTS (UUID)", ApiStatus.VERIFIED, eff.second)
        else ApiReport("uuid", "Audio effect DTS (UUID)", ApiStatus.UNVERIFIED, eff.second +
            ". AudioEffect.queryEffects() có thể không liệt kê effect của hãng dù AudioFlinger có."))

        add(ApiReport("route", "Audio route hiện tại", if (route.primary != null) ApiStatus.VERIFIED else ApiStatus.UNVERIFIED,
            (route.primary ?: "Không xác định được") + if (route.all.isNotEmpty()) " · thiết bị ra: ${route.all.joinToString()}" else ""))

        val refl = (eq as? EqAvailability.Preview)
        add(ApiReport("refl", "Lớp DtsAudio (reflection)", refl?.status ?: ApiStatus.VERIFIED, refl?.reason ?: "Backend EQ khả dụng"))

        add(ApiReport("geq", "GEQ 10 băng (DtsManager)", ApiStatus.UNVERIFIED,
            "Chưa có tên lớp đầy đủ, ID tham số GEQ, quyền và kết quả đọc-lại được xác minh từ StretchX. Không thử gọi. EQ chạy ở chế độ Preview only."))

        add(ApiReport("sig", "EqualizerSettingProvider / EqualizerService / gamefloat", ApiStatus.BLOCKED,
            "Theo phân tích APK: signature / signature|privileged, onBind()=null. StretchX KHÔNG thử vượt bảo vệ này."))

        if (Shizu.granted()) {
            Shizu.exec("dumpsys media.audio_flinger | grep -i dts") { out ->
                val f = DtsController.parseFlinger(out)
                raw.append("[AudioFlinger qua Shizuku — UID shell, chỉ để đối chiếu]\n").append(out.take(1500)).append("\n\n")
                add(when {
                    out.startsWith("ERR") -> ApiReport("flinger", "AudioFlinger (đọc qua Shizuku)", ApiStatus.UNVERIFIED, out.take(160))
                    f.enabled != null -> ApiReport("flinger", "AudioFlinger (đọc qua Shizuku)", ApiStatus.VERIFIED,
                        "DTS Enabled=${if (f.enabled) "Y" else "N"}" + (f.bypass?.let { " · Bypass=${if (it) "Y" else "N"}" } ?: "") + " (UID shell, chỉ đối chiếu)")
                    else -> ApiReport("flinger", "AudioFlinger (đọc qua Shizuku)", ApiStatus.PARTIAL, "Có chạy lệnh nhưng không thấy dòng \"DTS Enabled\"")
                })
                done(app, reports, raw, finished)
            }
        } else {
            add(ApiReport("flinger", "AudioFlinger (đọc qua Shizuku)", ApiStatus.UNVERIFIED, "Shizuku chưa chạy hoặc chưa cấp quyền — bỏ qua (tùy chọn)"))
            done(app, reports, raw, finished)
        }
    }

    private fun done(app: Context, reports: ArrayList<ApiReport>, raw: StringBuilder, finished: (List<ApiReport>, String) -> Unit) {
        val head = StringBuilder()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        head.append("StretchX Gaming Audio Studio — báo cáo chẩn đoán\n")
        head.append("Thời gian: ").append(fmt.format(Date())).append("\n")
        head.append("StretchX ").append(BuildConfig.VERSION_NAME).append(" · ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(" · Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n\n")
        reports.forEach { r ->
            head.append('[').append(r.status.name).append("] ").append(r.title).append(" — ").append(r.detail).append('\n')
        }
        head.append("\n").append(raw)
        finished(ArrayList(reports), head.toString())
    }
}
