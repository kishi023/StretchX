package com.vstretch.app.response

import android.content.ContentResolver
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.util.Locale

object SessionExporter {
    /** Keep the existing sample CSV's first eight columns and ordering for compatibility. */
    fun writeCsv(resolver: ContentResolver, uri: Uri, session: Session, report: AnalysisReport) {
        resolver.openOutputStream(uri,"w")?.bufferedWriter()?.use { it.write(sampleCsv(session)) }
            ?: throw IllegalStateException("Cannot write CSV")
    }

    fun sampleCsv(session: Session):String = buildString {
        appendLine("timestamp_ns,x_rad_s,y_rad_s,z_rad_s,accuracy,camera_yaw_rad,camera_pitch_rad,tracking_inlier_ratio")
        session.gyro.forEach { p ->
            val c=session.camera.minByOrNull { kotlin.math.abs(it.timestampNs-p.timestampNs) }
            appendLine(String.format(Locale.US,"%d,%.8f,%.8f,%.8f,%d,%s,%s,%s",p.timestampNs,p.xRadS,p.yRadS,p.zRadS,p.accuracy,
                c?.yawRad?.toString()?:"",c?.pitchRad?.toString()?:"",c?.inlierRatio?.toString()?:""))
        }
    }

    fun metricsCsv(report: AnalysisReport): String = buildString {
        appendLine("metric_key,value,unit,validity,quality,quality_label,source,calibration_dependencies,reason")
        report.metrics.forEach { m ->
            appendLine(listOf(m.key,m.value?.let { String.format(Locale.US,"%.10g",it) }.orEmpty(),m.unit,m.validity.name,
                m.quality?.let { String.format(Locale.US,"%.6f",it) }.orEmpty(),m.qualityLabel,m.source.name,
                m.calibrationDependencies.joinToString(";"),m.reason.orEmpty()).joinToString(",") { csv(it) })
        }
    }

    fun writeMetricsCsv(resolver: ContentResolver, uri: Uri, report: AnalysisReport) {
        resolver.openOutputStream(uri,"w")?.bufferedWriter()?.use { it.write(metricsCsv(report)) }
            ?: throw IllegalStateException("Cannot write metrics CSV")
    }

    fun reportJson(session: Session, report: AnalysisReport): String {
        val profile=session.manifest.profile
        val metricArray=JSONArray().apply {
            report.metrics.forEach { m -> put(JSONObject().put("key",m.key).put("value",m.value ?: JSONObject.NULL)
                .put("unit",m.unit).put("validity",m.validity.name).put("quality",m.quality ?: JSONObject.NULL)
                .put("quality_label",m.qualityLabel).put("source",m.source.name)
                .put("calibration_dependencies",JSONArray(m.calibrationDependencies)).put("reason",m.reason ?: JSONObject.NULL)) }
        }
        return JSONObject().put("manifest",JSONObject().put("session_id",session.manifest.sessionId)
            .put("game_id",profile.gameId.key).put("game",profile.displayName).put("gyro_mode",profile.gyroMode ?: JSONObject.NULL)
            .put("sensitivity",profile.sensitivity ?: JSONObject.NULL).put("game_version",profile.gameVersion ?: JSONObject.NULL)
            .put("fov_calibration",report.fovCalibration.name)
            .put("horizontal_fov_deg",if(report.fovCalibration==FovCalibrationState.CALIBRATED) profile.fov?.horizontalDeg ?: JSONObject.NULL else JSONObject.NULL)
            .put("vertical_fov_deg",if(report.fovCalibration==FovCalibrationState.CALIBRATED) profile.fov?.verticalDeg ?: JSONObject.NULL else JSONObject.NULL)
            .put("capture_kind",session.manifest.captureKind.name).put("sync_offset_ns",session.manifest.syncOffsetNs ?: JSONObject.NULL)
            .put("sync_uncertainty_ns",session.manifest.syncUncertaintyNs ?: JSONObject.NULL)
            .put("repetition_markers_ns",JSONArray(session.manifest.markersNs)))
            .put("report",JSONObject().put("status",report.status).put("fov_calibration",report.fovCalibration.name)
                .put("metrics",metricArray).put("reasons",JSONArray(report.reasons))
                .put("gyro_sample_count",session.gyro.size).put("camera_sample_count",session.camera.size)).toString(2)
    }

    fun writeJson(resolver: ContentResolver, uri: Uri, session: Session, report: AnalysisReport) {
        resolver.openOutputStream(uri,"w")?.use { OutputStreamWriter(it).use { out -> out.write(reportJson(session,report)) } }
            ?: throw IllegalStateException("Cannot write JSON")
    }

    private fun csv(s:String):String = "\"${s.replace("\"","\"\"")}\""
}
