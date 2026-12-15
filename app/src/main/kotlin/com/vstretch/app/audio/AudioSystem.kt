package com.vstretch.app.audio

import android.content.Context
import android.content.Intent
import android.content.ComponentName
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.os.Build
import java.util.UUID

/** Các kiểm tra CHỈ ĐỌC bằng API công khai của Android (không cần quyền đặc biệt, không đổi âm thanh). */
object AudioSystem {
    const val DTS_PKG = "com.dts.dtsxultra"
    const val DTS_RECEIVER = "com.dts.dtssdk.DtsBroadcastManager"
    const val DTS_PERMISSION = "com.dts.permission.DTS_EFFECT"
    val DTS_EFFECT_UUID: UUID = UUID.fromString("146edfc0-7ed2-11e4-80eb-0002a5d5c51b")

    class Pkg(val versionName: String, val versionCode: Long)
    class Route(val primary: String?, val all: List<String>)

    fun packageInfo(ctx: Context): Pkg? = try {
        val i = ctx.packageManager.getPackageInfo(DTS_PKG, 0)
        Pkg(i.versionName ?: "?", i.longVersionCode)
    } catch (_: Exception) { null }

    /** Package Manager có resolve được receiver exported của DTS cho action GET_DTS_STATE không. */
    @Suppress("DEPRECATION")
    fun receiverResolves(ctx: Context): Boolean = try {
        val i = Intent(DtsBroadcastClient.ACT_GET_STATE).setPackage(DTS_PKG)
        ctx.packageManager.queryBroadcastReceivers(i, 0).any { it.activityInfo?.name == DTS_RECEIVER }
    } catch (_: Exception) { false }

    /** Manifest của StretchX có khai báo quyền DTS_EFFECT và hệ thống đã cấp chưa (UID của CHÍNH StretchX). */
    @Suppress("DEPRECATION")
    fun permissionDeclared(ctx: Context): Boolean = try {
        val p = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS)
        p.requestedPermissions?.contains(DTS_PERMISSION) == true
    } catch (_: Exception) { false }

    fun permissionGranted(ctx: Context): Boolean =
        ctx.checkSelfPermission(DTS_PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Các effect hệ thống liệt kê qua AudioEffect.queryEffects() (API công khai). Trả (có DTS UUID?, mô tả). */
    fun dtsEffect(): Pair<Boolean, String> = try {
        val all = AudioEffect.queryEffects() ?: emptyArray()
        val hit = all.filter { it.uuid == DTS_EFFECT_UUID || it.type == DTS_EFFECT_UUID }
        if (hit.isEmpty()) false to "Không thấy UUID $DTS_EFFECT_UUID trong ${all.size} effect"
        else true to hit.joinToString { "${it.name} (${it.implementor})" } + " · tổng ${all.size} effect"
    } catch (e: Throwable) { false to "queryEffects lỗi: ${e.javaClass.simpleName}" }

    fun route(ctx: Context): Route {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return Route(null, emptyList())
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build()
        // API công khai từ Android 13 (trả AudioDeviceInfo, không cần quyền). Lưu ý: AudioManager.getDevicesForAttributes()
        // là @SystemApi/@hide (trả AudioDeviceAttributes, cần MODIFY_AUDIO_ROUTING) nên KHÔNG dùng được trong ứng dụng thường.
        val cur: List<AudioDeviceInfo> = if (Build.VERSION.SDK_INT >= 33) {
            try { am.getAudioDevicesForAttributes(attrs) } catch (_: Throwable) { emptyList() }
        } else emptyList()
        val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        val use = cur.ifEmpty { outs.filter { it.type != AudioDeviceInfo.TYPE_TELEPHONY } }
        val names = use.map { label(it) }.distinct()
        return Route(names.firstOrNull(), outs.map { label(it) }.distinct())
    }

    private fun label(d: AudioDeviceInfo): String {
        val t = when (d.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Loa ngoài"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Loa thoại"
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Tai nghe có dây"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "Tai nghe USB"
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "Thiết bị USB"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO"
            AudioDeviceInfo.TYPE_HDMI -> "HDMI"
            AudioDeviceInfo.TYPE_LINE_ANALOG -> "Line out"
            else -> if (Build.VERSION.SDK_INT >= 31 && d.type == AudioDeviceInfo.TYPE_BLE_HEADSET) "Bluetooth LE" else "Loại ${d.type}"
        }
        val n = d.productName?.toString().orEmpty()
        return if (n.isBlank() || n == Build.MODEL) t else "$t · $n"
    }
}
