package com.vstretch.app.gyro

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Xuất CSV bằng Storage Access Framework (ACTION_CREATE_DOCUMENT): người dùng tự chọn nơi lưu,
 * app KHÔNG xin quyền lưu trữ rộng. Sao chép file chạy trên luồng nền; callback về main thread.
 */
object GyroCsvExporter {
    const val REQ_EXPORT = 7101

    fun suggestedName(): String =
        "gyro_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".csv"

    fun createIntent(name: String): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/csv"
            putExtra(Intent.EXTRA_TITLE, name)
        }

    fun copyAsync(cr: ContentResolver, src: File, dest: Uri, done: (ok: Boolean, message: String) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        Thread({
            var ok = false
            var msg: String
            try {
                val out = cr.openOutputStream(dest, "w")
                if (out == null) {
                    msg = "Không mở được nơi lưu"
                } else {
                    out.use { o -> src.inputStream().use { it.copyTo(o) } }
                    ok = true
                    msg = "Đã xuất CSV (${src.length() / 1024} KB)"
                }
            } catch (e: Exception) {
                msg = "Lỗi xuất CSV: ${e.message ?: e.javaClass.simpleName}"
            }
            main.post { done(ok, msg) }
        }, "GyroLab-export").start()
    }
}
