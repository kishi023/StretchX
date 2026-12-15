package com.vstretch.app.gyro

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File

/**
 * Bộ điều khiển Gyro Lab (singleton, chỉ giữ applicationContext — không giữ Activity).
 *
 * Vòng đời listener xem trực tiếp: chỉ đăng ký khi trang Gyro hiển thị hoặc calibration.
 * Phiên ghi riêng do [GyroRecordingService] sở hữu, độc lập với Activity. UI không bị gọi theo từng mẫu: luồng cảm biến chỉ cập nhật
 * bộ đệm; giao diện tự đọc ảnh chụp theo nhịp [TICK_MS] qua [uiTick].
 */
object GyroLab {
    const val CHART_WINDOW_NS = 5_000_000_000L
    private const val RING = 8192
    private const val TICK_MS = 40L

    /** Trạng thái đổi (ghi/dừng/calibration/lỗi…) -> UI dựng lại trang. Đặt null khi Activity hủy. */
    @Volatile
    var listener: (() -> Unit)? = null

    /** Thông báo ngắn (toast). Đặt null khi Activity hủy. */
    @Volatile
    var events: ((String) -> Unit)? = null

    /** Nhịp cập nhật số liệu trực tiếp khi trang hiển thị. Đặt null khi Activity hủy. */
    @Volatile
    var uiTick: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var sm: GyroSensorManager? = null
    private var prefs: GyroPrefs? = null

    val stats = GyroAccumulator()
    val calibration = GyroCalibration()

    var info: GyroSensorInfo? = null
        private set
    var rate: RateMode = RateMode.HZ200
        private set
    var effectiveRate: RateMode? = null
        private set
    var notice: String? = null
        private set
    var applyBias: Boolean = false
        private set
    var savedCalibration: CalibrationResult? = null
        private set
    var recording: Boolean = false
        private set
    var finalizing: Boolean = false
        private set
    var lastRecording: RecordResult? = null
        private set

    private var recStartMs = 0L
    private var pageVisible = false
    private var tickOn = false

    // ---- bộ đệm vòng cho biểu đồ / giá trị trực tiếp (ghi từ luồng cảm biến) ----
    private val ringLock = Any()
    private val rts = LongArray(RING)
    private val rx = FloatArray(RING)
    private val ry = FloatArray(RING)
    private val rz = FloatArray(RING)
    private var ringHead = 0
    private var ringCount = 0
    private var haveLive = false

    val hasSensor: Boolean get() = sm?.sensor != null
    val sensorActive: Boolean get() = GyroRecordingService.isRecording() || sm?.active == true
    val accuracy: Int get() = GyroRecordingService.snapshot()?.accuracy ?: sm?.lastAccuracy ?: -1

    fun init(ctx: Context) {
        if (app != null) return
        val a = ctx.applicationContext
        app = a
        val p = GyroPrefs(a)
        prefs = p
        val m = GyroSensorManager(a)
        sm = m
        info = m.info()
        rate = RateMode.of(p.rateKey)
        savedCalibration = p.loadCalibration()?.takeIf { it.sensorName == info?.name }
        applyBias = p.applyBias && savedCalibration != null
        refreshBias()
        GyroRecordingService.recoverInterrupted(a) { recovered ->
            if (recovered != null) main.post {
                lastRecording = recovered
                notice = "Bản ghi trước bị gián đoạn; đã khôi phục ${recovered.samples} mẫu hợp lệ"
                notifyState()
            }
        }
    }

    private fun refreshBias() {
        stats.bias = if (applyBias) savedCalibration?.bias else null
    }

    // ------------------------------------------------------------------ vòng đời

    /** Trang Gyro hiển thị / ẩn. */
    fun visible(on: Boolean) {
        pageVisible = on
        sync()
    }

    /** Reconcile UI state with the process-wide service after Activity recreation/resume. */
    fun refreshServiceState() {
        if (GyroRecordingService.isRecording()) {
            recording = true
            finalizing = false
            notifyState()
        }
    }

    /** Activity ra nền: phiên ghi thuộc foreground service nên tiếp tục; calibration thì hủy an toàn. */
    fun onPause() {
        pageVisible = false
        if (calibration.phase == GyroCalibration.Phase.COLLECTING) { calibration.cancel(); say("Đã hủy calibration vì ứng dụng ra nền") }
        sync()
        notifyState()
    }

    /** Activity bị hủy: dừng listener UI/calibration và gỡ tham chiếu UI; không dừng phiên service. */
    fun release() {
        onPause()
        uiTick = null
        listener = null
        events = null
        tickOn = false
        main.removeCallbacks(tickRun)
    }

    private fun wantSensor(): Boolean =
        pageVisible || calibration.phase == GyroCalibration.Phase.COLLECTING

    private fun sync() {
        val m = sm
        if (m != null && m.sensor != null) {
            if (recording || finalizing || GyroRecordingService.isRecording()) {
                if (m.active) { m.sink = null; m.stop(); effectiveRate = null }
            } else if (wantSensor()) {
                if (!m.active) startSensor()
            } else if (m.active) {
                m.stop()
                effectiveRate = null
                stats.markGap()
            }
        }
        updateTick()
    }

    private fun startSensor() {
        val m = sm ?: return
        stats.markGap()
        synchronized(ringLock) { ringHead = 0; ringCount = 0; haveLive = false }
        m.sink = { ts, x, y, z, _ -> onSample(ts, x, y, z) }
        val r = m.start(rate)
        if (r.status == GyroSensorManager.Status.OK) {
            effectiveRate = r.effective
            notice = r.note
        } else {
            m.sink = null
            effectiveRate = null
            notice = r.note ?: "Không khởi động được cảm biến"
        }
    }

    /** Chạy trên luồng cảm biến. */
    private fun onSample(ts: Long, x: Float, y: Float, z: Float) {
        synchronized(ringLock) {
            val i = ringHead
            rts[i] = ts; rx[i] = x; ry[i] = y; rz[i] = z
            ringHead = (i + 1) % RING
            if (ringCount < RING) ringCount++
            haveLive = true
        }
        stats.add(ts, x, y, z)
        if (calibration.phase == GyroCalibration.Phase.COLLECTING && calibration.onSample(ts, x, y, z)) {
            main.post { finishCalibration() }
        }
    }

    // ------------------------------------------------------------------ nhịp cập nhật UI

    private val tickRun = object : Runnable {
        override fun run() {
            if (!tickOn) return
            uiTick?.invoke()
            main.postDelayed(this, TICK_MS)
        }
    }

    private fun updateTick() {
        val want = pageVisible && sensorActive
        if (want && !tickOn) { tickOn = true; main.post(tickRun) }
        else if (!want && tickOn) { tickOn = false; main.removeCallbacks(tickRun) }
    }

    private fun notifyState() { main.post { listener?.invoke() } }
    private fun say(msg: String) { main.post { events?.invoke(msg) } }

    // ------------------------------------------------------------------ dữ liệu trực tiếp

    class Live(val x: Float, val y: Float, val z: Float, val accuracy: Int)

    /** Giá trị mới nhất (đã trừ bias nếu đang bật). null nếu chưa có mẫu. */
    fun live(): Live? {
        val b = if (applyBias) savedCalibration?.bias else null
        return synchronized(ringLock) {
            if (!haveLive) null
            else {
                val i = (ringHead - 1 + RING) % RING
                Live((rx[i] - (b?.x ?: 0.0)).toFloat(), (ry[i] - (b?.y ?: 0.0)).toFloat(), (rz[i] - (b?.z ?: 0.0)).toFloat(), accuracy)
            }
        }
    }

    /** Cửa sổ dữ liệu cho biểu đồ (đã trừ bias nếu đang bật). */
    fun chart(): GyroChartView.Data? {
        val b = if (applyBias) savedCalibration?.bias else null
        val bx = (b?.x ?: 0.0).toFloat(); val by = (b?.y ?: 0.0).toFloat(); val bz = (b?.z ?: 0.0).toFloat()
        return synchronized(ringLock) {
            if (ringCount < 2) return@synchronized null
            val last = (ringHead - 1 + RING) % RING
            val tEnd = rts[last]
            var n = 0
            while (n < ringCount) {
                val idx = (last - n + RING) % RING
                if (tEnd - rts[idx] > CHART_WINDOW_NS) break
                n++
            }
            if (n < 2) return@synchronized null
            val t = LongArray(n); val x = FloatArray(n); val y = FloatArray(n); val z = FloatArray(n)
            for (k in 0 until n) {
                val idx = (last - (n - 1 - k) + RING) % RING
                t[k] = rts[idx]; x[k] = rx[idx] - bx; y[k] = ry[idx] - by; z[k] = rz[idx] - bz
            }
            GyroChartView.Data(n, t, x, y, z)
        }
    }

    // ------------------------------------------------------------------ điều khiển

    fun canChangeRate(): Boolean = !recording && calibration.phase != GyroCalibration.Phase.COLLECTING

    fun setRate(mode: RateMode): Boolean {
        if (!canChangeRate()) return false
        rate = mode
        prefs?.rateKey = mode.key
        val m = sm
        if (m != null && m.active) { m.stop(); startSensor() }
        stats.reset()
        notifyState()
        return true
    }

    fun setApplyBias(on: Boolean): Boolean {
        if (on && savedCalibration == null) return false
        applyBias = on
        prefs?.applyBias = on
        refreshBias()
        stats.reset()          // đổi bias -> tích phân góc phải bắt đầu lại để nhất quán
        notifyState()
        return true
    }

    fun resetStats() {
        stats.reset()
        notifyState()
    }

    /** Trả null nếu OK, hoặc thông báo lỗi. */
    fun startRecording(): String? {
        val m = sm ?: return "Không có SensorManager"
        if (m.sensor == null) return "Máy không có gyroscope"
        if (recording || finalizing || GyroRecordingService.isRecording()) return "Đang ghi / đang đóng file"
        if (calibration.phase == GyroCalibration.Phase.COLLECTING) return "Đang calibration — chờ xong rồi ghi"
        val a = app ?: return "Chưa khởi tạo"
        // Stop the page-scoped listener before handing exclusive ownership to the service.
        m.sink = null
        if (m.active) m.stop()
        effectiveRate = null
        stats.markGap()
        synchronized(ringLock) { ringHead = 0; ringCount = 0; haveLive = false }
        recording = true
        finalizing = false
        recStartMs = android.os.SystemClock.elapsedRealtime()
        val error = GyroRecordingService.requestStart(a, rate)
        if (error != null) {
            recording = false
            sync()
            return error
        }
        sync()
        notifyState()
        return null
    }

    fun stopRecording() {
        if (!recording || finalizing) return
        finalizing = true
        GyroRecordingService.requestStop(app ?: return)
        sync()
        notifyState()
    }

    val recSamples: Long get() = GyroRecordingService.snapshot()?.samples ?: lastRecording?.samples ?: 0L
    val recElapsedMs: Double
        get() = GyroRecordingService.snapshot()?.elapsedMs?.takeIf { recording } ?: lastRecording?.durationMs ?: 0.0

    /** File CSV đã ghi xong và hợp lệ; null nếu chưa có / đang ghi / đang đóng. */
    fun exportableFile(): File? {
        if (recording || finalizing) return null
        val r = lastRecording ?: return null
        return if (r.samples > 0 && r.file.exists()) r.file else null
    }

    /** Service callbacks are the only recording data path; called from its sensor/writer threads. */
    internal fun onServiceSample(ts: Long, x: Float, y: Float, z: Float) = onSample(ts, x, y, z)

    internal fun onServiceStarted(requested: RateMode, effective: RateMode) {
        main.post {
            recording = true; finalizing = false; lastRecording = null
            recStartMs = android.os.SystemClock.elapsedRealtime()
            rate = requested; effectiveRate = effective
            notice = null
            updateTick()
            notifyState()
        }
    }

    internal fun onServiceStartFailed(message: String) {
        main.post {
            recording = false; finalizing = false; effectiveRate = null
            notice = "Không thể tiếp tục ghi nền: $message"
            sync(); say(notice!!); notifyState()
        }
    }

    internal fun onServiceStopped(result: RecordResult?, interrupted: Boolean) {
        main.post {
            GyroRecordingService.clearRecoveryMarker(app ?: return@post)
            recording = false; finalizing = false; effectiveRate = null
            if (result != null) {
                lastRecording = result
                when {
                    interrupted -> notice = "Bản ghi bị gián đoạn; dữ liệu đã lưu được giữ lại"
                    result.error != null -> events?.invoke("Lỗi ghi CSV: ${result.error}")
                    result.dropped > 0 -> events?.invoke("Cảnh báo: ${result.dropped} mẫu bị bỏ do hàng đợi đầy")
                    result.sensorGaps > 0 -> notice = "Đã ghi nhận ${result.sensorGaps} khoảng gián đoạn cảm biến theo timestamp"
                }
            }
            sync(); notifyState()
        }
    }

    fun startCalibration(seconds: Int): String? {
        val m = sm ?: return "Không có SensorManager"
        if (m.sensor == null) return "Máy không có gyroscope"
        if (recording || finalizing) return "Dừng ghi trước khi calibration"
        prefs?.calibSeconds = seconds
        stats.markGap()
        calibration.begin(seconds)
        sync()
        if (!m.active) {
            calibration.cancel()
            sync()
            return notice ?: "Không khởi động được cảm biến"
        }
        notifyState()
        return null
    }

    fun cancelCalibration() {
        calibration.cancel()
        sync()
        notifyState()
    }

    val calibSeconds: Int get() = prefs?.calibSeconds ?: 30

    fun setCalibSeconds(sec: Int) {
        if (calibration.phase == GyroCalibration.Phase.COLLECTING) return
        prefs?.calibSeconds = sec
        notifyState()
    }

    private fun finishCalibration() {
        if (calibration.phase != GyroCalibration.Phase.COLLECTING) return     // đã bị hủy trong lúc chờ
        val r = calibration.build(info?.name ?: "?", System.currentTimeMillis())
        if (r != null && r.stable) {
            savedCalibration = r
            prefs?.saveCalibration(r)
            applyBias = true
            prefs?.applyBias = true
            refreshBias()
            stats.reset()
            say("Calibration ổn định — đã lưu và áp dụng bias")
        } else if (r != null) {
            say("Calibration KHÔNG ổn định — không áp dụng")
        }
        sync()
        notifyState()
    }

    fun clearCalibration() {
        prefs?.clearCalibration()
        savedCalibration = null
        applyBias = false
        prefs?.applyBias = false
        calibration.clearResult()
        refreshBias()
        stats.reset()
        notifyState()
    }

    // ------------------------------------------------------------------ hồ sơ (chuẩn bị Sensitivity Finder)

    fun deviceProfile(): DeviceProfile {
        val s = stats.snapshot()
        val i = info
        return DeviceProfile(
            sensorName = i?.name, vendor = i?.vendor, resolutionRadS = i?.resolution,
            measuredRateHz = if (s.n > 1 && s.rateHz > 0.0) s.rateHz else null,
            bias = savedCalibration?.bias, noiseStd = savedCalibration?.std
        )
    }

    fun gameProfile(): GameProfile = prefs?.loadGameProfile() ?: GameProfile("VALORANT Mobile", null, null, null)

    fun saveGameProfile(sens: Double?, ads: Double?, notes: String?) {
        prefs?.saveGameProfile(sens, ads, notes)
        notifyState()
    }
}
