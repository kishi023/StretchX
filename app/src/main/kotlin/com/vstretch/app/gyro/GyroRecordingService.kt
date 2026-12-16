package com.vstretch.app.gyro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import com.vstretch.app.MainActivity
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Owns the sole gyroscope listener and writer for a user-started, persistent Gyro Lab session. */
class GyroRecordingService : Service() {
    @Volatile private var sessionActive = false
    @Volatile private var stopping = false
    @Volatile private var startElapsedNs = 0L
    @Volatile private var sensorGaps = 0L
    @Volatile private var lastSensorTsNs = 0L
    @Volatile private var effectiveRate: RateMode? = null
    private var file: File? = null
    private var marker: File? = null
    private var sensor: GyroSensorManager? = null
    private var writer: GyroRecorder? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())
    private val renewWakeLock = object : Runnable {
        override fun run() {
            if (!sessionActive || stopping) return
            try {
                val lock = wakeLock
                if (lock != null && !lock.isHeld) lock.acquire(WAKELOCK_TIMEOUT_MS)
            } catch (_: Exception) { }
            main.postDelayed(this, WAKELOCK_RENEW_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        synchronized(LOCK) { current = this }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        requesting.set(false)
        if (intent?.action != ACTION_START && intent?.action != ACTION_STOP) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent.action == ACTION_STOP) {
            if (sessionActive) stopSession(interrupted = false)
            else stopSelf(startId)
            return START_NOT_STICKY
        }
        if (sessionActive || stopping) return START_NOT_STICKY
        val mode = RateMode.of(intent.getIntExtra(EXTRA_RATE, RateMode.HZ200.key))
        try {
            enterForeground()
            beginSession(mode)
        } catch (e: Exception) {
            stopSensorsAndWakeLock()
            sessionActive = false
            stopping = false
            file?.delete()
            marker?.delete()
            GyroLab.onServiceStartFailed(e.message ?: e.javaClass.simpleName)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun beginSession(mode: RateMode) {
        val sensorInfo = GyroSensorManager(applicationContext)
        if (sensorInfo.sensor == null) throw IllegalStateException("Máy không có gyroscope")
        val folder = File(filesDir, RECORDING_DIR).apply {
            if (!exists() && !mkdirs()) throw IllegalStateException("Không tạo được thư mục bản ghi")
        }
        val sessionId = "gyro_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
        val csv = File(folder, "$sessionId.csv")
        val activeMarker = File(folder, ACTIVE_MARKER)
        activeMarker.writeText(csv.absolutePath)
        file = csv
        marker = activeMarker
        sensor = sensorInfo
        val rec = GyroRecorder(csv,
            onLimit = { main.post { if (sessionActive && !stopping) stopSession(interrupted = false, limitStop = true) } },
            onFailure = { main.post { if (sessionActive && !stopping) stopSession(interrupted = false) } })
        writer = rec
        acquireWakeLock()
        startElapsedNs = SystemClock.elapsedRealtimeNanos()
        lastSensorTsNs = 0L
        sensorGaps = 0L
        sensorInfo.sink = { ts, x, y, z, accuracy ->
            if (sessionActive && !stopping) {
                val previous = lastSensorTsNs
                if (previous > 0L && ts - previous > SENSOR_GAP_NS) sensorGaps++
                lastSensorTsNs = ts
                rec.offer(GyroSample(ts, x, y, z, accuracy))
                GyroLab.onServiceSample(ts, x, y, z)
            }
        }
        sessionActive = true
        val started = sensorInfo.start(mode)
        if (started.status != GyroSensorManager.Status.OK) {
            sessionActive = false
            sensorInfo.sink = null
            sensorInfo.stop()
            activeMarker.delete()
            csv.delete()
            throw IllegalStateException(started.note ?: "Không đăng ký được gyroscope")
        }
        effectiveRate = started.effective
        rec.start()
        GyroLab.onServiceStarted(mode, started.effective ?: mode)
    }

    private fun enterForeground() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Gyro Lab recording", NotificationManager.IMPORTANCE_LOW))
        }
        val n = notification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, GyroRecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = notificationBuilder()
        val stopIcon = android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_pause)
        return builder.setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("StretchX · Gyro Lab đang ghi")
            .setContentText("Đang lưu timestamp cảm biến · nhấn Stop để kết thúc")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(stopIcon, "Stop", stop).build())
            .build()
    }

    @Suppress("DEPRECATION")
    private fun notificationBuilder(): Notification.Builder = if (Build.VERSION.SDK_INT >= 26)
        Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)

    private fun acquireWakeLock() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:GyroRecording")
        lock.setReferenceCounted(false)
        lock.acquire(WAKELOCK_TIMEOUT_MS)
        wakeLock = lock
        main.removeCallbacks(renewWakeLock)
        main.postDelayed(renewWakeLock, WAKELOCK_RENEW_MS)
    }

    private fun stopSensorsAndWakeLock() {
        main.removeCallbacks(renewWakeLock)
        try { sensor?.sink = null; sensor?.stop() } catch (_: Exception) { }
        sensor = null
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) { }
        wakeLock = null
    }

    private fun stopSession(interrupted: Boolean, limitStop: Boolean = false) {
        if (stopping) return
        stopping = true
        sessionActive = false
        stopSensorsAndWakeLock()
        val rec = writer
        if (rec == null) {
            completeStop(null, interrupted, limitStop)
            return
        }
        rec.stop { result -> main.post { completeStop(result, interrupted, limitStop) } }
    }

    private fun completeStop(result: RecordResult?, interrupted: Boolean, limitStop: Boolean) {
        val final = result?.let {
            RecordResult(it.file, it.samples, it.dropped, it.bytes, it.durationMs, it.error,
                it.limitHit || limitStop, it.interrupted || interrupted, if (interrupted) -1L else sensorGaps)
        }
        if (!interrupted) marker?.delete()
        writer = null
        file = null
        marker = null
        effectiveRate = null
        stopping = false
        GyroLab.onServiceStopped(final, interrupted)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Removing the task does not cancel an explicitly user-started recording.
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (sessionActive && !stopping) stopSession(interrupted = true)
        else stopSensorsAndWakeLock()
        synchronized(LOCK) { if (current === this) current = null }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    data class Snapshot(val active: Boolean, val samples: Long, val elapsedMs: Double, val sensorGaps: Long, val accuracy: Int, val file: File?)

    companion object {
        private const val ACTION_START = "com.vstretch.app.gyro.START_RECORDING"
        private const val ACTION_STOP = "com.vstretch.app.gyro.STOP_RECORDING"
        private const val EXTRA_RATE = "rate_mode"
        private const val CHANNEL_ID = "gyro_recording"
        private const val NOTIFICATION_ID = 7301
        private const val RECORDING_DIR = "gyro_recordings"
        private const val ACTIVE_MARKER = ".active_session"
        private const val SENSOR_GAP_NS = 250_000_000L
        private const val WAKELOCK_TIMEOUT_MS = 6L * 60L * 60L * 1000L
        private const val WAKELOCK_RENEW_MS = 5L * 60L * 60L * 1000L
        private val LOCK = Any()
        private val requesting = AtomicBoolean(false)
        private val recovering = AtomicBoolean(false)
        @Volatile private var current: GyroRecordingService? = null

        fun requestStart(context: Context, rate: RateMode): String? {
            if (recovering.get() || File(File(context.filesDir, RECORDING_DIR), ACTIVE_MARKER).exists())
                return "Đang khôi phục bản ghi bị gián đoạn; hãy chờ hoàn tất rồi thử lại"
            synchronized(LOCK) {
                if (current?.sessionActive == true || requesting.get()) return null
                if (current != null) return "Gyro recording service đang kết thúc phiên trước"
                if (!requesting.compareAndSet(false, true)) return null
            }
            val intent = Intent(context, GyroRecordingService::class.java)
                .setAction(ACTION_START).putExtra(EXTRA_RATE, rate.key)
            return try {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
                null
            } catch (e: Exception) {
                requesting.set(false)
                e.message ?: "Không khởi động được foreground service"
            }
        }

        fun requestStop(context: Context) {
            try {
                context.startService(Intent(context, GyroRecordingService::class.java).setAction(ACTION_STOP))
            } catch (e: Exception) {
                current?.let { it.main.post { it.stopSession(interrupted = true) } }
            }
        }

        fun isRecording(): Boolean = current?.sessionActive == true

        fun clearRecoveryMarker(context: Context) {
            File(File(context.filesDir, RECORDING_DIR), ACTIVE_MARKER).delete()
        }

        fun snapshot(): Snapshot? {
            val service = current ?: return null
            val active = service.sessionActive
            val elapsed = if (active) (SystemClock.elapsedRealtimeNanos() - service.startElapsedNs) / 1e6 else 0.0
            return Snapshot(active, service.writer?.written ?: 0L, elapsed, service.sensorGaps,
                service.sensor?.lastAccuracy ?: -1, service.file)
        }

        /** Returns a marker path for async startup recovery; no output file is overwritten. */
        fun recoverInterrupted(context: Context, done: (RecordResult?) -> Unit) {
            val folder = File(context.filesDir, RECORDING_DIR)
            val marker = File(folder, ACTIVE_MARKER)
            if (!marker.isFile || current != null) { done(null); return }
            if (!recovering.compareAndSet(false, true)) { done(null); return }
            val markerValue = try { marker.readText().trim() } catch (_: Exception) {
                marker.delete(); recovering.set(false); done(null); return
            }
            val csv = File(markerValue)
            Thread({
                val recovered = try {
                    if (csv.isFile) GyroRecordingRecovery.inspectPartial(csv, interrupted = true) else null
                } catch (_: Exception) { null }
                try { if (marker.isFile && marker.readText().trim() == markerValue) marker.delete() } catch (_: Exception) { }
                recovering.set(false)
                done(recovered)
            }, "GyroLab-recovery").start()
        }
    }
}
