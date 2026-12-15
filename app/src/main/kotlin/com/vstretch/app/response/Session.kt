package com.vstretch.app.response

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.vstretch.app.gyro.CalibrationResult
import com.vstretch.app.gyro.GyroSample
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.UUID
import kotlin.math.abs

enum class GameProfileId(val key: String, val label: String) {
    AIM_CHAMP("aim_champ_fp", "Aim Champ – First Person"),
    VALORANT_MOBILE_CN("valorant_mobile_cn", "Valorant Mobile CN")
}

enum class FovCalibrationState { CALIBRATED, UNCALIBRATED }

data class CameraFov(val horizontalDeg: Double, val verticalDeg: Double) {
    init {
        require(horizontalDeg.isFinite() && horizontalDeg in 0.01..179.99)
        require(verticalDeg.isFinite() && verticalDeg in 0.01..179.99)
    }
}

sealed interface GameProfile {
    val id: String
    val gameId: GameProfileId
    val displayName: String
    val sensitivity: Double?
    val gameVersion: String?
    val gyroMode: String?
    val testName: String
    val fov: CameraFov?
    val fovCalibration: FovCalibrationState
}

data class ValorantCnProfile(
    override val sensitivity: Double?, override val gameVersion: String?, override val gyroMode: String? = "Always On",
    override val testName: String, override val id: String = UUID.randomUUID().toString(),
    override val fov: CameraFov? = null,
    override val fovCalibration: FovCalibrationState = FovCalibrationState.UNCALIBRATED
) : GameProfile {
    override val gameId = GameProfileId.VALORANT_MOBILE_CN
    override val displayName = gameId.label
    init { require(sensitivity == null || sensitivity.isFinite()) }
}

data class AimChampProfile(
    override val sensitivity: Double?, override val gameVersion: String?, override val gyroMode: String?,
    override val testName: String, override val id: String = UUID.randomUUID().toString(),
    override val fov: CameraFov? = null,
    override val fovCalibration: FovCalibrationState = FovCalibrationState.UNCALIBRATED
) : GameProfile {
    override val gameId = GameProfileId.AIM_CHAMP
    override val displayName = gameId.label
    init { require(sensitivity == null || sensitivity.isFinite()) }
}

object GameProfileManager {
    fun valorantCn(sensitivity: Double?, version: String?, test: String,
                   fov: CameraFov? = null, fovCalibration: FovCalibrationState = FovCalibrationState.UNCALIBRATED) =
        ValorantCnProfile(sensitivity, version, testName = test, fov = fov, fovCalibration = fovCalibration)

    fun aimChamp(sensitivity: Double?, version: String?, gyroMode: String?, test: String,
                 fov: CameraFov? = null, fovCalibration: FovCalibrationState = FovCalibrationState.UNCALIBRATED) =
        AimChampProfile(sensitivity, version, gyroMode, testName = test, fov = fov, fovCalibration = fovCalibration)
}

enum class CaptureKind { IMPORT, LIVE }
data class GyroPoint(val timestampNs: Long, val xRadS: Double, val yRadS: Double, val zRadS: Double, val accuracy: Int)
data class CameraPoint(
    val timestampNs: Long,
    val pixelDx: Double, val pixelDy: Double,
    val normalizedDx: Double, val normalizedDy: Double,
    val cumulativePixelX: Double, val cumulativePixelY: Double,
    val cumulativeNormalizedX: Double, val cumulativeNormalizedY: Double,
    val yawRad: Double?, val pitchRad: Double?,
    val inlierRatio: Double, val trackedFeatures: Int
)
data class SessionManifest(
    val sessionId: String, val profile: GameProfile, val captureKind: CaptureKind,
    val createdAtEpochMs: Long, val gyroSource: String?, val videoSource: String?,
    val syncOffsetNs: Long?, val syncUncertaintyNs: Long?, val markersNs: List<Long> = emptyList(),
    val sensorInterrupted: Boolean = false, val droppedFrames: Int = 0, val touchInterference: Boolean = false
)
data class Session(
    val manifest: SessionManifest, val gyro: List<GyroPoint>, val camera: List<CameraPoint> = emptyList(),
    val calibration: CalibrationResult? = null, val videoUri: Uri? = null
)
data class SyncResult(val offsetNs: Long, val uncertaintyNs: Long, val method: String, val valid: Boolean, val reason: String?)
data class ImportResult(val session: Session?, val issues: List<String>)

object TimestampSynchronizer {
    fun align(manualOffsetNs: Long?, manualUncertaintyNs: Long?, gyroMarkers: List<Long>, videoMarkers: List<Long>, markerUncertaintyNs: Long? = null): SyncResult {
        if (manualOffsetNs != null) {
            if(manualUncertaintyNs == null || manualUncertaintyNs < 0L) return SyncResult(manualOffsetNs, Long.MAX_VALUE, "manual", false, "Manual alignment uncertainty is required")
            return SyncResult(manualOffsetNs, manualUncertaintyNs, "manual", manualUncertaintyNs <= 20_000_000L, if(manualUncertaintyNs <= 20_000_000L) null else "Manual synchronization uncertainty exceeds 20 ms")
        }
        if (gyroMarkers.size != videoMarkers.size || gyroMarkers.size < 2 || markerUncertaintyNs == null || markerUncertaintyNs < 0L)
            return SyncResult(0, Long.MAX_VALUE, "none", false, "Two or more explicit markers and their timestamp uncertainty, or manual alignment with uncertainty, are required")
        val offsets = gyroMarkers.zip(videoMarkers).map { it.first - it.second }.sorted()
        val median = offsets[offsets.size / 2]
        val residual = offsets.map { abs(it - median) }.sorted()[offsets.size / 2]
        val uncertainty = residual + markerUncertaintyNs
        return SyncResult(median, uncertainty, "markers", uncertainty <= 20_000_000L, if (uncertainty <= 20_000_000L) null else "Marker uncertainty exceeds 20 ms")
    }
}

object ImportCaptureManager {
    /** Parse StretchX's legacy header without changing its exporter or interpreting elapsed_ms as wall time. */
    fun parseGyro(resolver: ContentResolver, uri: Uri): Pair<List<GyroPoint>, List<String>> {
        return try {
            resolver.openInputStream(uri)?.use { stream ->
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).useLines { parseGyroLines(it) }
            } ?: (emptyList<GyroPoint>() to listOf("Cannot read CSV"))
        } catch (e: Exception) { emptyList<GyroPoint>() to listOf(e.message ?: "CSV read failed") }
    }

    /** Pure parser entry point used by compatibility tests and file-backed imports. */
    fun parseGyroText(text: String): Pair<List<GyroPoint>, List<String>> = parseGyroLines(text.lineSequence())

    private fun parseGyroLines(lines: Sequence<String>): Pair<List<GyroPoint>, List<String>> {
        val issues = mutableListOf<String>()
        val points = mutableListOf<GyroPoint>()
        try {
            val it = lines.iterator()
            if (!it.hasNext()) throw IllegalArgumentException("CSV is empty")
            val header = it.next().trim().split(',').map(String::trim)
            val required = listOf("timestamp_ns", "elapsed_ms", "x_rad_s", "y_rad_s", "z_rad_s", "accuracy")
            val index = required.associateWith { name -> header.indexOf(name) }
            val missing = index.filterValues { it < 0 }.keys
            require(missing.isEmpty()) { "Missing CSV columns: ${missing.joinToString()}" }
            var prev = Long.MIN_VALUE
            var first = Long.MIN_VALUE
            while (it.hasNext()) {
                val row = it.next()
                if (row.isBlank()) continue
                val cells = row.split(',')
                try {
                    val ts = cells[index.getValue("timestamp_ns")].trim().toLong()
                    val elapsedMs = cells[index.getValue("elapsed_ms")].trim().toDouble()
                    val x = cells[index.getValue("x_rad_s")].trim().toDouble()
                    val y = cells[index.getValue("y_rad_s")].trim().toDouble()
                    val z = cells[index.getValue("z_rad_s")].trim().toDouble()
                    val acc = cells[index.getValue("accuracy")].trim().toInt()
                    if(first==Long.MIN_VALUE) first=ts
                    require(ts > prev && elapsedMs.isFinite() && x.isFinite() && y.isFinite() && z.isFinite())
                    require(kotlin.math.abs((ts-first)/1e6-elapsedMs) <= 5.0) { "elapsed_ms does not match timestamp_ns" }
                    points += GyroPoint(ts, x, y, z, acc); prev = ts
                } catch (_: Exception) { issues += "Invalid or non-monotonic row ${points.size + issues.size + 2}" }
            }
        } catch (e: Exception) { issues += (e.message ?: "CSV read failed") }
        if (points.size < 2) issues += "At least two valid gyro samples are required"
        return points to issues
    }

    fun parseMetadata(resolver: ContentResolver, uri: Uri): JSONObject =
        resolver.openInputStream(uri)?.bufferedReader()?.use { JSONObject(it.readText()) }
            ?: throw IllegalArgumentException("Cannot read metadata JSON")

    fun displayName(resolver: ContentResolver, uri: Uri): String? = resolver.query(uri, null, null, null, null)?.use { c ->
        if (!c.moveToFirst()) null else c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let(c::getString)
    }
}

object SessionManager {
    fun imported(profile: GameProfile, gyro: List<GyroPoint>, csvName: String, video: Uri?, videoName: String?, sync: SyncResult, repetitionMarkersNs: List<Long> = emptyList()): ImportResult {
        val issues = mutableListOf<String>()
        if (video == null) issues += "Gameplay video is required"
        if (gyro.size < 2) issues += "CSV integrity check failed"
        if (videoName != null && csvName == videoName) issues += "CSV/video pairing looks invalid"
        if (issues.isNotEmpty()) return ImportResult(null, issues)
        val manifest = SessionManifest(UUID.randomUUID().toString(), profile, CaptureKind.IMPORT,
            System.currentTimeMillis(), csvName, videoName, sync.offsetNs, sync.uncertaintyNs, markersNs = repetitionMarkersNs)
        return ImportResult(Session(manifest, gyro, videoUri = video), if (sync.valid) emptyList() else listOf(sync.reason ?: "Synchronization invalid; temporal metrics unavailable"))
    }
}
