package com.vstretch.app.gyro

import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Ghi CSV trên luồng riêng (không bao giờ trên main thread). Luồng cảm biến chỉ đẩy mẫu vào hàng đợi,
 * luồng ghi rút ra theo lô -> không mất mẫu khi UI cập nhật. Mẫu bị tràn hàng đợi (nếu có) được ĐẾM, không âm thầm bỏ.
 *
 * Header: timestamp_ns,elapsed_ms,x_rad_s,y_rad_s,z_rad_s,accuracy
 * Dữ liệu LUÔN là giá trị thô của cảm biến (chưa trừ bias calibration).
 */
class GyroRecorder(
    private val file: File,
    private val onLimit: () -> Unit,
    private val onFailure: (RecordResult) -> Unit = {}
) {
    private val queue = LinkedBlockingQueue<GyroSample>(QUEUE_CAP)
    private val dropped = AtomicLong(0)
    private val offered = AtomicLong(0)
    private val lock = Any()

    @Volatile
    private var stopping = false

    @Volatile
    var written: Long = 0L
        private set

    private var done: ((RecordResult) -> Unit)? = null
    private var result: RecordResult? = null
    private var thread: Thread? = null

    /** Gọi từ luồng cảm biến. */
    fun offer(s: GyroSample) {
        if (stopping) return
        offered.incrementAndGet()
        if (!queue.offer(s)) dropped.incrementAndGet()
    }

    fun start() {
        val t = Thread({ runWriter() }, "GyroLab-writer")
        thread = t
        t.start()
    }

    /** Dừng an toàn: ngừng nhận mẫu mới, ghi nốt hàng đợi, đóng file, rồi gọi [cb] (trên luồng ghi). */
    fun stop(cb: (RecordResult) -> Unit) {
        stopping = true
        val r = synchronized(lock) {
            val x = result
            if (x == null) done = cb
            x
        }
        if (r != null) cb(r)
    }

    private fun finish(r: RecordResult) {
        val cb = synchronized(lock) {
            result = r
            val c = done
            done = null
            c
        }
        cb?.invoke(r)
        if (r.error != null) onFailure(r)
    }

    private fun runWriter() {
        var error: String? = null
        var limit = false
        var bytes = 0L
        var first = -1L
        var last = -1L
        try {
            val stream = FileOutputStream(file)
            BufferedWriter(OutputStreamWriter(stream, Charsets.UTF_8), 64 * 1024).use { w ->
                val header = "timestamp_ns,elapsed_ms,x_rad_s,y_rad_s,z_rad_s,accuracy\n"
                w.write(header)
                w.flush()
                stream.fd.sync()
                bytes += header.length
                var batchCount = 0
                var lastFlushNs = System.nanoTime()
                while (true) {
                    val s = queue.poll(50, TimeUnit.MILLISECONDS)
                    if (s == null) {
                        if (stopping) break else continue
                    }
                    if (first < 0) first = s.tsNs
                    val d = s.tsNs - first
                    val line = String.format(
                        Locale.US, "%d,%d.%03d,%.6f,%.6f,%.6f,%d\n",
                        s.tsNs, d / 1_000_000L, (d % 1_000_000L) / 1000L, s.x, s.y, s.z, s.accuracy
                    )
                    w.write(line)
                    bytes += line.length
                    written++
                    batchCount++
                    last = s.tsNs
                    val nowNs = System.nanoTime()
                    if (batchCount >= FLUSH_BATCH_SAMPLES || nowNs - lastFlushNs >= FLUSH_INTERVAL_NS) {
                        w.flush()
                        stream.fd.sync()
                        batchCount = 0
                        lastFlushNs = nowNs
                    }
                    if (bytes > MAX_BYTES) {
                        limit = true
                        stopping = true
                        queue.clear()
                        break
                    }
                }
            }
        } catch (e: IOException) {
            error = e.message ?: "Lỗi ghi file"
        } catch (e: InterruptedException) {
            error = "Bị ngắt"
        }
        val dur = if (first >= 0 && last >= first) (last - first) / 1e6 else 0.0
        finish(RecordResult(file, written, dropped.get(), bytes, dur, error, limit))
        if (limit) onLimit()
    }

    companion object {
        const val QUEUE_CAP = 500_000
        const val MAX_BYTES = 150L * 1024 * 1024
        const val FLUSH_BATCH_SAMPLES = 128
        const val FLUSH_INTERVAL_NS = 1_000_000_000L
    }
}
