package com.vstretch.app.gyro

import android.app.Activity
import android.app.AlertDialog
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.vstretch.app.R
import com.vstretch.app.SurfaceDrawable
import com.vstretch.app.Ui
import com.vstretch.app.motion.ActionButton
import com.vstretch.app.motion.ExpandablePanel
import com.vstretch.app.motion.GlowCard
import com.vstretch.app.motion.LiquidBar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Trang "Gyro Lab". Chỉ dựng giao diện từ [GyroLab]; mọi thao tác gọi lại GyroLab.
 * Số liệu trực tiếp cập nhật qua [GyroLab.uiTick] (không dựng lại trang theo từng mẫu).
 */
class GyroLabPage(private val a: Activity, private val toast: (String) -> Unit) {
    private val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
    private val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
    private val clock = SimpleDateFormat("dd/MM HH:mm", Locale.US)

    private fun dp(v: Int) = Ui.dp(a, v)

    // ---- tham chiếu view được cập nhật theo nhịp ----
    private var chart: GyroChartView? = null
    private val liveVal = arrayOfNulls<TextView>(4)
    private val liveSub = arrayOfNulls<TextView>(4)
    private var liveInfo: TextView? = null
    private var recInfo: TextView? = null
    private var calibInfo: TextView? = null
    private var calibBar: LiquidBar? = null
    private val statViews = HashMap<String, TextView>()
    private var tickN = 0
    private var exportDone: ((Boolean) -> Unit)? = null
    private var awaitingNotificationPermission = false

    fun cards(): List<View> {
        GyroLab.init(a)
        chart = null; liveInfo = null; recInfo = null; calibInfo = null; calibBar = null
        liveVal.fill(null); liveSub.fill(null); statViews.clear()
        val out = listOf(controlCard(), liveCard(), statsCard(), calibrationCard(), sensorCard(), profileCard())
        GyroLab.uiTick = { tick() }
        tick()
        return out
    }

    // ------------------------------------------------------------------ khối dựng chung

    private fun card(title: String, vararg views: View) = GlowCard(a).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.panel(context)
        setPadding(dp(18), dp(16), dp(18), dp(16))
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) }
        addView(Ui.title(context, title))
        views.forEach { addView(it) }
    }

    private fun row(vararg v: View) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0)
        v.forEach { addView(it, LinearLayout.LayoutParams(0, WRAP, 1f).apply { setMargins(dp(3), 0, dp(3), 0) }) }
    }

    private fun note(s: String, color: Int = Ui.MUTED) = Ui.tv(a, s, 12f, color).apply { setPadding(0, dp(8), 0, 0) }

    private fun badge(text: String, color: Int) = Ui.tv(a, text, 10f, color, true).apply {
        letterSpacing = 0.08f
        setPadding(dp(8), dp(3), dp(8), dp(3))
        background = SurfaceDrawable(0x1FFFFFFF, color and 0x00FFFFFF or 0x66000000, dp(1).toFloat(), dp(8).toFloat())
    }

    private fun enable(b: View, on: Boolean) { b.isEnabled = on; b.alpha = if (on) 1f else 0.4f }

    private fun kv(k: String, v: String): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(6), 0, dp(6))
        addView(Ui.tv(a, k, 12f, Ui.DIM), LinearLayout.LayoutParams(0, WRAP, 0.45f))
        addView(Ui.tv(a, v, 13f, Ui.TEXT, true), LinearLayout.LayoutParams(0, WRAP, 0.55f))
    }

    /** Dòng thống kê: nhãn + giá trị; giá trị được đăng ký để cập nhật theo nhịp. */
    private fun statRow(key: String, label: String, hint: String? = null): View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(6), 0, dp(6))
        addView(Ui.tv(a, label, 11f, Ui.DIM))
        val v = Ui.tv(a, "—", 13f, Ui.TEXT, true)
        statViews[key] = v
        addView(v)
        if (hint != null) addView(Ui.tv(a, hint, 11f, Ui.DIM))
    }

    private fun liveTile(i: Int, label: String): View {
        val r = dp(12).toFloat()
        return LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = SurfaceDrawable(Ui.SURFACE_HI, Ui.LINE, dp(1).toFloat(), r)
            addView(Ui.tv(a, label, 10f, Ui.DIM, true).apply { letterSpacing = 0.1f })
            val v = Ui.tv(a, "—", 16f, Ui.TEXT, true).apply { typeface = Typeface.MONOSPACE }
            val s = Ui.tv(a, "", 11f, Ui.MUTED)
            liveVal[i] = v; liveSub[i] = s
            addView(v, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
            addView(s)
        }
    }

    private fun f4(v: Double) = String.format(Locale.US, "%+.4f", v)
    private fun f3(v: Double) = String.format(Locale.US, "%.3f", v)
    private fun deg(v: Double) = Math.toDegrees(v)
    private fun triple(v: DoubleArray, fmt: (Double) -> String) = "${fmt(v[0])} / ${fmt(v[1])} / ${fmt(v[2])}"
    private fun accName(acc: Int) = when (acc) {
        3 -> "3 (HIGH)"; 2 -> "2 (MEDIUM)"; 1 -> "1 (LOW)"; 0 -> "0 (UNRELIABLE)"; -1 -> "chưa có"; else -> "$acc"
    }

    // ------------------------------------------------------------------ điều khiển

    private fun controlCard(): View {
        val c = card("Gyro Lab")
        if (!GyroLab.hasSensor) {
            c.addView(Ui.emptyIllustration(a, R.drawable.ill_empty_list, "Máy không có gyroscope",
                "Sensor.TYPE_GYROSCOPE không khả dụng trên thiết bị này."))
            return c
        }
        val rec = GyroLab.recording
        c.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(badge(if (rec) "● RECORDING" else "■ STOPPED", if (rec) Ui.ERR else Ui.MUTED))
            addView(badge(if (GyroLab.sensorActive) "SENSOR ON" else "SENSOR OFF", if (GyroLab.sensorActive) Ui.OK else Ui.DIM),
                LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(8) })
        })
        val ri = Ui.tv(a, "", 12f, Ui.MUTED).apply { setPadding(0, dp(8), 0, 0) }
        recInfo = ri
        c.addView(ri)

        c.addView(Ui.tv(a, "Tốc độ lấy mẫu yêu cầu", 11f, Ui.DIM).apply { setPadding(0, dp(10), 0, 0) })
        c.addView(row(*RateMode.values().map { m ->
            Ui.choice(a, m.label, GyroLab.rate == m, "gyro-rate:${m.key}") {
                if (!GyroLab.setRate(m)) toast("Dừng ghi/calibration trước khi đổi tốc độ")
            }
        }.toTypedArray()))
        val decl = GyroLab.info?.declaredMaxRateHz?.let { String.format(Locale.US, "%.0f Hz", it) } ?: "không khai báo"
        val eff = GyroLab.effectiveRate?.label ?: "—"
        c.addView(note("Đang dùng: $eff · cảm biến khai báo tối đa: $decl. Tốc độ THỰC được đo từ timestamp (xem Thống kê). " +
            "“Tối đa” có thể vượt 200 Hz (quyền HIGH_SAMPLING_RATE_SENSORS, cấp tự động)."))
        GyroLab.notice?.let { c.addView(note("⚠ $it", Ui.WARN)) }

        val start = Ui.btn(a, "Start", Ui.PINK) { startRecordingFromUserAction() }
        val stop = Ui.btn(a, "Stop", Ui.GRAY) { GyroLab.stopRecording() }
        enable(start, !rec && !GyroLab.finalizing)
        enable(stop, rec)
        c.addView(row(start, stop))
        c.addView(row(
            Ui.actionBtn(a, "Export CSV", Ui.GRAY, EXPORT_KEY, guard = true) { done -> exportClicked(done) },
            Ui.btn(a, "Reset Statistics", Ui.GRAY) { GyroLab.resetStats(); toast("Đã đặt lại thống kê") }
        ))
        c.addView(Ui.switchRow(a, "Trừ bias đã hiệu chuẩn",
            if (GyroLab.savedCalibration == null) "Chưa có calibration ổn định" else "Áp dụng cho số liệu trực tiếp, biểu đồ và tích phân góc (CSV luôn là dữ liệu thô)",
            GyroLab.applyBias) {
            if (!GyroLab.setApplyBias(!GyroLab.applyBias)) toast("Chưa có calibration ổn định — hãy calibration trước")
        })
        c.addView(note("Start tạo foreground service có thông báo thường trực. Ghi tiếp tục khi Home, đổi ứng dụng hoặc tắt màn hình; Stop mới kết thúc phiên. " +
            "Không cần root hay Shizuku."))
        return c
    }

    private fun startRecordingFromUserAction() {
        if (Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            awaitingNotificationPermission = true
            a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
            return
        }
        beginRecording()
    }

    fun onNotificationPermissionResult(requestCode: Int, granted: Boolean) {
        if (requestCode != REQ_NOTIFICATIONS || !awaitingNotificationPermission) return
        awaitingNotificationPermission = false
        beginRecording()
        if (!granted) toast("Quyền thông báo bị từ chối; Android vẫn giữ FGS trong Task Manager, nhưng có thể ẩn thông báo trong ngăn thông báo.")
    }

    private fun beginRecording() {
        val err = GyroLab.startRecording()
        if (err != null) toast("⚠ $err")
    }

    private fun updateRec() {
        val t = recInfo ?: return
        val r = GyroLab.lastRecording
        t.text = when {
            GyroLab.finalizing -> "Đang đóng file…"
            GyroLab.recording -> {
                val snap = com.vstretch.app.gyro.GyroRecordingService.snapshot()
                "● Đang ghi: ${String.format(Locale.US, "%.1f", GyroLab.recElapsedMs / 1000.0)} s · ${GyroLab.recSamples} mẫu" +
                    (snap?.sensorGaps?.takeIf { it > 0 }?.let { " · $it khoảng gián đoạn" } ?: "")
            }
            r != null && r.error != null -> (if (r.interrupted) "Bản ghi bị gián đoạn · " else "✖ Lỗi ghi: ") + r.error
            r != null -> (if (r.interrupted) "Bản ghi bị gián đoạn, đã khôi phục: " else "Bản ghi gần nhất: ") +
                "${r.samples} mẫu · ${String.format(Locale.US, "%.1f", r.durationMs / 1000.0)} s · ${r.bytes / 1024} KB" +
                (if (r.dropped > 0) " · bỏ ${r.dropped} mẫu" else if (r.dropped < 0) " · số mẫu bị bỏ không xác định" else "") +
                (if (r.sensorGaps > 0) " · ${r.sensorGaps} khoảng gián đoạn" else if (r.sensorGaps < 0) " · khoảng gián đoạn không xác định" else "") +
                (if (r.limitHit) " · dừng do đạt giới hạn dung lượng" else "")
            else -> "Chưa có bản ghi. Bấm Start để ghi vào bộ nhớ riêng của app; Export CSV để lưu ra nơi bạn chọn."
        }
    }

    // ------------------------------------------------------------------ xuất CSV (SAF)

    private fun exportClicked(done: (Boolean) -> Unit) {
        val f = GyroLab.exportableFile()
        if (f == null) {
            toast("Chưa có bản ghi để xuất — bấm Start rồi Stop trước")
            ActionButton.abort(EXPORT_KEY)
            return
        }
        exportDone = done
        try {
            a.startActivityForResult(GyroCsvExporter.createIntent(GyroCsvExporter.suggestedName()), GyroCsvExporter.REQ_EXPORT)
        } catch (e: Exception) {
            exportDone = null
            toast("⚠ Không mở được trình chọn nơi lưu")
            ActionButton.abort(EXPORT_KEY)
        }
    }

    /** MainActivity chuyển tiếp onActivityResult. */
    fun onResult(req: Int, res: Int, data: Intent?) {
        if (req != GyroCsvExporter.REQ_EXPORT) return
        val done = exportDone
        exportDone = null
        val uri = data?.data
        val f = GyroLab.exportableFile()
        if (res != Activity.RESULT_OK || uri == null || f == null) {
            ActionButton.abort(EXPORT_KEY)
            toast("Đã hủy xuất CSV")
            return
        }
        GyroCsvExporter.copyAsync(a.contentResolver, f, uri) { ok, msg ->
            done?.invoke(ok)
            toast(if (ok) msg else "⚠ $msg")
        }
    }

    // ------------------------------------------------------------------ trực tiếp

    private fun liveCard(): View {
        val c = card("Live Gyroscope")
        val ch = GyroChartView(a)
        chart = ch
        c.addView(ch, LinearLayout.LayoutParams(MATCH, WRAP))
        c.addView(row(liveTile(0, "X (rad/s)"), liveTile(1, "Y (rad/s)")))
        c.addView(row(liveTile(2, "Z (rad/s)"), liveTile(3, "TỔNG |ω| (rad/s)")))
        val li = Ui.tv(a, "", 12f, Ui.MUTED).apply { setPadding(0, dp(8), 0, 0) }
        liveInfo = li
        c.addView(li)
        return c
    }

    private fun updateLive() {
        chart?.setData(GyroLab.chart())
        val lv = GyroLab.live()
        val info = liveInfo
        if (lv == null) {
            for (i in 0..3) { liveVal[i]?.text = "—"; liveSub[i]?.text = "" }
            info?.text = if (GyroLab.sensorActive) "Đang chờ dữ liệu từ cảm biến…" else "Cảm biến chưa chạy"
            return
        }
        val v = doubleArrayOf(lv.x.toDouble(), lv.y.toDouble(), lv.z.toDouble())
        val mag = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        for (i in 0..2) { liveVal[i]?.text = f4(v[i]); liveSub[i]?.text = String.format(Locale.US, "%+.2f °/s", deg(v[i])) }
        liveVal[3]?.text = String.format(Locale.US, "%.4f", mag)
        liveSub[3]?.text = String.format(Locale.US, "%.2f °/s", deg(mag))
        info?.text = "Accuracy: ${accName(lv.accuracy)}" + if (GyroLab.applyBias) " · đã trừ bias calibration" else " · giá trị thô"
    }

    // ------------------------------------------------------------------ thống kê

    private fun statsCard(): View {
        val c = card("Sensor Statistics")
        c.addView(statRow("rate", "Actual sample rate (đo từ timestamp)"))
        c.addView(statRow("dt", "Average sample interval ± độ lệch chuẩn"))
        c.addView(statRow("n", "Số mẫu · thời gian có mẫu liên tục"))
        c.addView(statRow("mean", "Mean X / Y / Z (rad/s)", "≈ bias CHỈ khi máy đặt yên; khi đang cầm/xoay thì đó là chuyển động"))
        c.addView(statRow("std", "Standard deviation X / Y / Z (rad/s) — noise"))
        c.addView(statRow("min", "Minimum X / Y / Z (rad/s)"))
        c.addView(statRow("max", "Maximum X / Y / Z (rad/s)"))
        val more = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(statRow("rms", "RMS X / Y / Z (rad/s)"))
            addView(statRow("peak", "Peak angular velocity |ω|"))
            addView(statRow("dtext", "Interval min / max / p50 / p95 / p99 (ms)"))
            addView(statRow("hist", "Phân bố khoảng cách mẫu (quanh median)"))
            addView(statRow("angle", "Góc tích phân ƯỚC LƯỢNG X / Y / Z (°)",
                "angle += ω × Δt. Chỉ là ước lượng, KHÔNG phải góc tuyệt đối: bias còn dư sẽ cộng dồn thành drift."))
            addView(statRow("drift", "Drift ước tính khi đứng yên (°/phút)",
                "Chỉ có nghĩa khi máy đặt yên suốt phép đo. Trừ bias calibration sẽ làm giảm drift."))
        }
        c.addView(ExpandablePanel(a, "Phân tích chi tiết", "gyro-detail", more),
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
        return c
    }

    private fun setStat(k: String, v: String) { statViews[k]?.text = v }

    private fun updateStats() {
        val s = GyroLab.stats.snapshot()
        if (s.n < 2) {
            for (k in statViews.keys) setStat(k, "—")
            return
        }
        setStat("rate", String.format(Locale.US, "%.1f Hz", s.rateHz) +
            (GyroLab.effectiveRate?.let { "  (yêu cầu: ${it.label})" } ?: ""))
        setStat("dt", String.format(Locale.US, "%.3f ms ± %.3f ms", s.meanDtMs, s.stdDtMs))
        setStat("n", "${s.n} mẫu · ${String.format(Locale.US, "%.1f", s.activeS)} s" + if (s.gaps > 0) " · ${s.gaps} lần đứt mẫu" else "")
        setStat("mean", triple(s.mean, { f4(it) }))
        setStat("std", triple(s.std) { String.format(Locale.US, "%.5f", it) })
        setStat("min", triple(s.min, { f4(it) }))
        setStat("max", triple(s.max, { f4(it) }))
        setStat("rms", triple(s.rms) { String.format(Locale.US, "%.5f", it) })
        setStat("peak", "${f3(s.peakMag)} rad/s (${String.format(Locale.US, "%.2f", deg(s.peakMag))} °/s)")
        setStat("dtext", String.format(Locale.US, "%.3f / %.3f / %.3f / %.3f / %.3f", s.minDtMs, s.maxDtMs, s.p50DtMs, s.p95DtMs, s.p99DtMs))
        setStat("hist", histText(s))
        setStat("angle", triple(DoubleArray(3) { deg(s.angleRad[it]) }) { String.format(Locale.US, "%+.3f", it) })
        setStat("drift", triple(s.driftDegPerMin) { String.format(Locale.US, "%+.3f", it) })
    }

    private fun histText(s: GyroStats): String {
        if (s.hist.isEmpty()) return "—"
        val total = max(1, s.hist.sum())
        val sb = StringBuilder()
        for (i in s.hist.indices) {
            val frac = s.hist[i].toDouble() / total
            val bar = "█".repeat((frac * 16).roundToInt())
            sb.append(String.format(Locale.US, "%.2f–%.2f ms %3d%% %s", s.histEdgesMs[i], s.histEdgesMs[i + 1], (frac * 100).roundToInt(), bar))
            if (i < s.hist.size - 1) sb.append('\n')
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ calibration

    private fun calibrationCard(): View {
        val c = card("Gyro Calibration")
        val cal = GyroLab.calibration
        val collecting = cal.phase == GyroCalibration.Phase.COLLECTING
        c.addView(note("1) Đặt thiết bị lên mặt phẳng ổn định, màn hình hướng lên, không chạm. 2) Chọn thời lượng rồi bấm Bắt đầu. " +
            "3) Giữ yên đến khi xong. Bias = độ lệch trung bình; Noise = dao động ngẫu nhiên; Drift = sai số cộng dồn khi tích phân. " +
            "Bias KHÔNG phải độ nghiêng của thiết bị và có thể đổi theo nhiệt độ."))
        c.addView(row(*listOf(30, 45, 60).map { sec ->
            Ui.choice(a, "$sec s", GyroLab.calibSeconds == sec, "gyro-cd:$sec") {
                if (GyroLab.calibration.phase == GyroCalibration.Phase.COLLECTING) toast("Đang calibration — chờ xong hoặc hủy")
                else GyroLab.setCalibSeconds(sec)
            }
        }.toTypedArray()))
        val bar = LiquidBar(a)
        calibBar = bar
        c.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
        val ci = Ui.tv(a, "", 12f, Ui.MUTED).apply { setPadding(0, dp(6), 0, 0) }
        calibInfo = ci
        c.addView(ci)
        c.addView(row(
            if (collecting) Ui.btn(a, "Hủy calibration", Ui.GRAY) { GyroLab.cancelCalibration() }
            else Ui.btn(a, if (GyroLab.savedCalibration != null || cal.result != null) "Calibration lại" else "Bắt đầu calibration", Ui.PINK) {
                val err = GyroLab.startCalibration(GyroLab.calibSeconds)
                if (err != null) toast("⚠ $err")
            }
        ))
        val r = cal.result
        if (r != null) {
            c.addView(Ui.tv(a, if (r.stable) "✔ Ổn định — đã lưu và áp dụng" else "✖ Không ổn định — KHÔNG áp dụng", 13f,
                if (r.stable) Ui.OK else Ui.ERR, true).apply { setPadding(0, dp(12), 0, dp(2)) })
            r.reasons.forEach { c.addView(note("• $it", Ui.WARN)) }
            c.addView(resultRows(r))
        }
        val saved = GyroLab.savedCalibration
        if (saved != null && (r == null || !r.stable)) {
            c.addView(Ui.tv(a, "Calibration đã lưu (${clock.format(Date(saved.savedAtMs))})", 13f, Ui.TEXT, true).apply { setPadding(0, dp(12), 0, dp(2)) })
            c.addView(resultRows(saved))
        }
        if (saved != null) c.addView(row(Ui.btn(a, "Xóa calibration", Ui.GRAY) { GyroLab.clearCalibration(); toast("Đã xóa calibration") }))
        if (r == null && saved == null) c.addView(note("Chưa có calibration."))
        return c
    }

    private fun resultRows(r: CalibrationResult): View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        val b = doubleArrayOf(r.bias.x, r.bias.y, r.bias.z)
        val s = doubleArrayOf(r.std.x, r.std.y, r.std.z)
        val h = doubleArrayOf(r.halfDelta.x, r.halfDelta.y, r.halfDelta.z)
        addView(kv("Bias X / Y / Z (rad/s)", triple(b, { f4(it) })))
        addView(kv("Bias (°/s)", triple(b) { String.format(Locale.US, "%+.3f", deg(it)) }))
        addView(kv("Noise (std, rad/s)", triple(s) { String.format(Locale.US, "%.5f", it) }))
        addView(kv("Trôi nửa đầu↔nửa sau", triple(h) { String.format(Locale.US, "%.5f", it) }))
        addView(kv("Mẫu · thời gian · tốc độ thực", "${r.samples} · ${String.format(Locale.US, "%.1f", r.durationS)} s · ${String.format(Locale.US, "%.0f", r.rateHz)} Hz"))
    }

    private fun updateCalib() {
        val cal = GyroLab.calibration
        val bar = calibBar
        val info = calibInfo ?: return
        if (cal.phase == GyroCalibration.Phase.COLLECTING) {
            bar?.showValue(cal.progress(), "bar:gyro-calib", false)
            val peak = cal.peakSoFar
            info.text = String.format(Locale.US, "Đang thu: %.1f / %d s · tốc độ góc đỉnh %.2f °/s", cal.elapsedS, cal.targetSeconds, deg(peak)) +
                if (peak > GyroAnalysisEngine.PEAK_MAX) "\n⚠ Phát hiện chuyển động — giữ máy thật yên" else ""
        } else {
            bar?.showValue(if (cal.phase == GyroCalibration.Phase.DONE) 1f else 0f, "bar:gyro-calib", false)
            info.text = "Sẵn sàng"
        }
    }

    // ------------------------------------------------------------------ thông tin cảm biến

    private fun sensorCard(): View {
        val c = card("Sensor Information")
        val i = GyroLab.info
        if (i == null) {
            c.addView(note("Không có gyroscope để đọc thông tin."))
            return c
        }
        c.addView(kv("Sensor name", i.name))
        c.addView(kv("Vendor", i.vendor))
        c.addView(kv("Resolution", String.format(Locale.US, "%.6f rad/s (%.5f °/s)", i.resolution, deg(i.resolution.toDouble()))))
        c.addView(kv("Maximum range", String.format(Locale.US, "%.3f rad/s (%.1f °/s)", i.maxRange, deg(i.maxRange.toDouble()))))
        c.addView(kv("Power", String.format(Locale.US, "%.3f mA", i.powerMa)))
        c.addView(kv("Min delay", if (i.minDelayUs > 0) "${i.minDelayUs} µs (≈ ${String.format(Locale.US, "%.0f", 1_000_000.0 / i.minDelayUs)} Hz)" else "không khai báo"))
        c.addView(kv("Max delay", if (i.maxDelayUs > 0) "${i.maxDelayUs} µs" else "không khai báo"))
        c.addView(kv("Reporting mode", i.reportingModeName))
        c.addView(kv("FIFO (tối đa / dành riêng)", "${i.fifoMax} / ${i.fifoReserved}"))
        c.addView(kv("Wake-up · Dynamic", "${i.wakeUp} · ${i.dynamic}"))
        c.addView(kv("Version · ID", "${i.version} · ${i.id}"))
        c.addView(note("Đọc trực tiếp từ SensorManager tại runtime (không hardcode). TYPE_GYROSCOPE thường đã được HAL bù bias/nhiệt độ, " +
            "nên mean khi đứng yên thường nhỏ nhưng không chắc bằng 0 — hãy dựa vào số đo thật."))
        return c
    }

    // ------------------------------------------------------------------ hồ sơ (chuẩn bị Sensitivity Finder)

    private fun profileCard(): View {
        val c = card("Sensitivity Finder · chuẩn bị")
        c.addView(note("CHƯA triển khai suy luận sensitivity. Dưới đây chỉ là dữ liệu thật hoặc do bạn nhập; không có giá trị sensitivity nào được tạo ra."))
        val dp0 = GyroLab.deviceProfile()
        c.addView(Ui.tv(a, "Device Profile (tự thu thập)", 13f, Ui.TEXT, true).apply { setPadding(0, dp(10), 0, dp(2)) })
        c.addView(kv("Sensor", dp0.sensorName ?: "—"))
        c.addView(kv("Resolution", dp0.resolutionRadS?.let { String.format(Locale.US, "%.6f rad/s", it) } ?: "—"))
        c.addView(kv("Sample rate đo được", dp0.measuredRateHz?.let { String.format(Locale.US, "%.1f Hz", it) } ?: "— (chạy cảm biến để đo)"))
        c.addView(kv("Bias", dp0.bias?.let { triple(doubleArrayOf(it.x, it.y, it.z), { f4(it) }) } ?: "— (chưa calibration)"))
        c.addView(kv("Noise (std)", dp0.noiseStd?.let { triple(doubleArrayOf(it.x, it.y, it.z)) { v -> String.format(Locale.US, "%.5f", v) } } ?: "—"))

        c.addView(Ui.tv(a, "Player Profile", 13f, Ui.TEXT, true).apply { setPadding(0, dp(10), 0, dp(2)) })
        c.addView(note("Chưa có dữ liệu — dành cho phiên bản sau (thói quen xoay thiết bị, chuyển động gyro thực tế)."))

        val gp = GyroLab.gameProfile()
        c.addView(Ui.tv(a, "Game Profile — ${gp.game} (do bạn nhập)", 13f, Ui.TEXT, true).apply { setPadding(0, dp(10), 0, dp(2)) })
        c.addView(kv("Sensitivity", gp.sensitivity?.toString() ?: "—"))
        c.addView(kv("ADS Gyro Sensitivity", gp.adsGyroSensitivity?.toString() ?: "—"))
        c.addView(kv("Ghi chú", gp.notes ?: "—"))
        c.addView(row(Ui.btn(a, "Nhập thông số game", Ui.GRAY) { editGame() }))
        c.addView(note("Không thể suy ra sensitivity trong game chỉ từ dữ liệu cảm biến: cần bước hiệu chuẩn đối chiếu chuyển động thiết bị " +
            "với góc quay camera trong game (do bạn tự ghi lại). Gyro Lab chỉ phân tích dữ liệu bạn ghi, không can thiệp game."))
        return c
    }

    private fun editGame() {
        val gp = GyroLab.gameProfile()
        fun field(hint: String, v: String, numeric: Boolean) = EditText(a).apply {
            setHint(hint); setText(v)
            setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM)
            inputType = if (numeric) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL else InputType.TYPE_CLASS_TEXT
        }
        val sens = field("Sensitivity trong game", gp.sensitivity?.toString() ?: "", true)
        val ads = field("ADS Gyro Sensitivity (nếu có)", gp.adsGyroSensitivity?.toString() ?: "", true)
        val notes = field("Ghi chú (tuỳ chọn)", gp.notes ?: "", false)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(sens); addView(ads); addView(notes)
        }
        AlertDialog.Builder(a, R.style.StretchX_Dialog)
            .setTitle("Thông số game — ${gp.game}")
            .setView(box)
            .setPositiveButton("Lưu") { _, _ ->
                GyroLab.saveGameProfile(
                    sens.text.toString().trim().toDoubleOrNull(),
                    ads.text.toString().trim().toDoubleOrNull(),
                    notes.text.toString().trim()
                )
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    // ------------------------------------------------------------------ nhịp cập nhật

    private fun tick() {
        updateLive()
        updateRec()
        updateCalib()
        if (tickN++ % 5 == 0) updateStats()
    }

    companion object {
        const val EXPORT_KEY = "gyro-export"
        const val REQ_NOTIFICATIONS = 7302
    }
}
