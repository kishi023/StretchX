package com.vstretch.app.gyro

import java.io.File
import java.io.RandomAccessFile

/** Recovers only complete, timestamp-valid CSV rows after an unclean service/process stop. */
object GyroRecordingRecovery {
    const val HEADER = "timestamp_ns,elapsed_ms,x_rad_s,y_rad_s,z_rad_s,accuracy"

    fun inspectPartial(file: File, interrupted: Boolean = true): RecordResult {
        var rows = 0L
        var first = -1L
        var last = -1L
        try {
            RandomAccessFile(file, "rw").use { raf ->
                val header = raf.readLine()
                if (header != HEADER) return RecordResult(file, 0, -1, file.length(), 0.0,
                    "Invalid or missing CSV header", false, interrupted, -1)
                while (true) {
                    val rowStart = raf.filePointer
                    val line = raf.readLine() ?: break
                    if (line.isBlank()) continue
                    val cells = line.split(',')
                    val valid = try {
                        if (cells.size != 6) false else {
                            val ts = cells[0].toLong()
                            val elapsed = cells[1].toDouble()
                            val x = cells[2].toDouble(); val y = cells[3].toDouble(); val z = cells[4].toDouble()
                            cells[5].toInt()
                            val expected = if (first < 0) 0.0 else (ts - first) / 1e6
                            val ok = ts > last && elapsed.isFinite() && x.isFinite() && y.isFinite() && z.isFinite() &&
                                kotlin.math.abs(elapsed - expected) <= 5.0
                            if (ok) {
                                if (first < 0) first = ts
                                last = ts
                            }
                            ok
                        }
                    } catch (_: Exception) { false }
                    if (!valid) {
                        raf.setLength(rowStart)
                        break
                    }
                    rows++
                }
            }
        } catch (e: Exception) {
            return RecordResult(file, rows, -1, file.length(), 0.0,
                e.message ?: "Could not recover partial CSV", false, interrupted, -1)
        }
        val duration = if (rows > 1 && last >= first) (last - first) / 1e6 else 0.0
        val error = if (rows == 0L) "No complete sensor samples were recovered" else null
        return RecordResult(file, rows, -1, file.length(), duration, error, false, interrupted, -1)
    }
}
