package com.vstretch.app.response

import android.content.ContentResolver
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.util.Locale

object SessionExporter {
    fun writeCsv(resolver: ContentResolver, uri: Uri, session: Session, report: AnalysisReport) {
        resolver.openOutputStream(uri,"w")?.bufferedWriter()?.use { w ->
            w.appendLine("timestamp_ns,x_rad_s,y_rad_s,z_rad_s,accuracy,camera_yaw_rad,camera_pitch_rad,tracking_inlier_ratio")
            session.gyro.forEach { p ->
                val c=session.camera.minByOrNull { kotlin.math.abs(it.timestampNs-p.timestampNs) }
                w.appendLine(String.format(Locale.US,"%d,%.8f,%.8f,%.8f,%d,%s,%s,%s",p.timestampNs,p.xRadS,p.yRadS,p.zRadS,p.accuracy,c?.yawRad?.toString()?:"",c?.pitchRad?.toString()?:"",c?.inlierRatio?.toString()?:""))
            }
        } ?: throw IllegalStateException("Cannot write CSV")
    }
    fun writeJson(resolver: ContentResolver, uri: Uri, session: Session, report: AnalysisReport) {
        val root=JSONObject().put("manifest",JSONObject().put("session_id",session.manifest.sessionId)
            .put("game","Valorant Mobile CN").put("gyro_mode",session.manifest.profile.gyroMode)
            .put("sensitivity",session.manifest.profile.sensitivity ?: JSONObject.NULL).put("game_version",session.manifest.profile.gameVersion ?: JSONObject.NULL)
            .put("capture_kind",session.manifest.captureKind.name).put("sync_offset_ns",session.manifest.syncOffsetNs ?: JSONObject.NULL)
            .put("sync_uncertainty_ns",session.manifest.syncUncertaintyNs ?: JSONObject.NULL)
            .put("repetition_markers_ns",JSONArray(session.manifest.markersNs)))
            .put("analysis",JSONObject().put("status",report.status).put("horizontal_gain",report.horizontal.gain ?: JSONObject.NULL)
                .put("vertical_gain",report.vertical.gain ?: JSONObject.NULL).put("horizontal_angular_error_rad",report.horizontal.angularErrorRad ?: JSONObject.NULL)
                .put("vertical_angular_error_rad",report.vertical.angularErrorRad ?: JSONObject.NULL)
                .put("horizontal_repeatability",report.horizontal.repeatability ?: JSONObject.NULL)
                .put("vertical_repeatability",report.vertical.repeatability ?: JSONObject.NULL)
                .put("horizontal_delay_ms",report.horizontal.delayMs ?: JSONObject.NULL)
                .put("vertical_delay_ms",report.vertical.delayMs ?: JSONObject.NULL).put("tracking_quality",report.trackingQuality ?: JSONObject.NULL)
                .put("uncertainty",report.uncertainty ?: JSONObject.NULL).put("validation_reasons",JSONArray(report.reasons))
                .put("gyro_sample_count",session.gyro.size).put("camera_sample_count",session.camera.size))
        resolver.openOutputStream(uri,"w")?.use { OutputStreamWriter(it).use { out -> out.write(root.toString(2)) } }
            ?: throw IllegalStateException("Cannot write JSON")
    }
}
