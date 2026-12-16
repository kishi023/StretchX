package com.vstretch.app.response

import com.vstretch.app.gyro.CalibrationResult
import com.vstretch.app.gyro.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponseLabFovAnalysisTest {
    @Test fun uncalibratedFovKeepsScreenMetricsAndWithholdsAngularMetrics() {
        val session = session(fovState = FovCalibrationState.UNCALIBRATED, fov = null, syncOffset = 0L, syncUncertainty = 4_000_000L)
        val report = ResponseAnalyzer.analyze(session)
        assertEquals(FovCalibrationState.UNCALIBRATED, report.fovCalibration)
        assertEquals(MetricValidity.VALID, report.metrics.first { it.key == "gyro_timestamp_integrity" }.validity)
        assertNotNull(report.metrics.first { it.key == "gyro_sample_rate" }.value)
        assertNotNull(report.metrics.first { it.key == "camera_pixel_displacement" }.value)
        assertNotNull(report.metrics.first { it.key == "normalized_screen_displacement" }.value)
        assertNotNull(report.metrics.first { it.key == "tracking_consistency" }.quality)
        assertNotNull(report.metrics.first { it.key == "repeatability" }.value)
        assertEquals(MetricValidity.UNAVAILABLE, report.metrics.first { it.key == "camera_angle" }.validity)
        assertEquals(MetricValidity.UNAVAILABLE, report.metrics.first { it.key == "horizontal_angular_gain" }.validity)
        assertNull(report.horizontal.gain)
        assertTrue(report.metrics.all { it.qualityLabel.isNotBlank() && it.unit.isNotBlank() && it.calibrationDependencies.isNotEmpty() })
    }

    @Test fun calibratedFovEnablesAngularEstimateOnlyForSelectedProfile() {
        val fov = CameraFov(84.0, 58.0)
        val session = session(fovState = FovCalibrationState.CALIBRATED, fov = fov, syncOffset = 0L, syncUncertainty = 4_000_000L)
        val report = ResponseAnalyzer.analyze(session)
        assertEquals(FovCalibrationState.CALIBRATED, report.fovCalibration)
        assertNotNull(report.metrics.first { it.key == "camera_angle" }.value)
        assertNotNull(report.metrics.first { it.key == "horizontal_angular_gain" }.value)
        assertNotNull(report.horizontal.gain)

        val otherGame = GameProfileManager.aimChamp(22.0, "1.0", "Gyro", "aim", CameraFov(100.0, 70.0), FovCalibrationState.CALIBRATED)
        val cn = GameProfileManager.valorantCn(33.0, "CN-build", "test", fov, FovCalibrationState.CALIBRATED)
        assertEquals(84.0, cn.fov?.horizontalDeg ?: -1.0, 0.0)
        assertEquals(100.0, otherGame.fov?.horizontalDeg ?: -1.0, 0.0)
        assertFalse(cn.gameId == otherGame.gameId)
    }

    @Test fun missingAndOverLimitSynchronizationWithholdOnlyTemporalMetrics() {
        val missing = ResponseAnalyzer.analyze(session(FovCalibrationState.UNCALIBRATED, null, null, null))
        val correlationMissing = missing.metrics.first { it.key == "sensor_camera_temporal_correlation" }
        assertEquals(MetricValidity.UNAVAILABLE, correlationMissing.validity)
        assertNotNull(missing.metrics.first { it.key == "camera_pixel_displacement" }.value)

        val invalid = ResponseAnalyzer.analyze(session(FovCalibrationState.UNCALIBRATED, null, 0L, 25_000_000L))
        assertEquals(MetricValidity.UNAVAILABLE, invalid.metrics.first { it.key == "sensor_camera_temporal_correlation" }.validity)
        assertEquals(MetricValidity.UNAVAILABLE, invalid.metrics.first { it.key == "repeatability" }.validity)
        assertNotNull(invalid.metrics.first { it.key == "gyro_sample_rate" }.value)
    }

    @Test fun offsetWithoutValidatedMethodIsNotReportedAsValid() {
        val input=session(FovCalibrationState.UNCALIBRATED,null,0L,4_000_000L)
        val unverified=input.copy(manifest=input.manifest.copy(syncMethod=null))
        val report=ResponseAnalyzer.analyze(unverified)
        assertFalse(report.synchronization.valid)
        assertNull(report.synchronization.offsetNs)
        assertEquals(MetricValidity.UNAVAILABLE,report.metrics.first { it.key=="sensor_camera_temporal_correlation" }.validity)
    }

    @Test fun existingGyroCsvAndBothReportExportsRemainReadable() {
        val header = "timestamp_ns,elapsed_ms,x_rad_s,y_rad_s,z_rad_s,accuracy"
        val csv = "$header\n1000000000,0.000,0.100000,0.200000,0.300000,3\n1010000000,10.000,0.110000,0.210000,0.310000,3\n"
        val (parsed, issues) = ImportCaptureManager.parseGyroText(csv)
        assertTrue(issues.toString(), issues.isEmpty())
        assertEquals(listOf(1_000_000_000L, 1_010_000_000L), parsed.map { it.timestampNs })

        val original = session(FovCalibrationState.UNCALIBRATED, null, 0L, 4_000_000L)
        val s = original.copy(manifest=original.manifest.copy(syncMethod="motion_correlation",syncConfidence=.91,
            syncEvidence=SyncEvidence(.91,.22,180,20_000_000L,33_333_333L,10_000_000L,20_000_000L,10_000_000L,"synthetic evidence")))
        val report = ResponseAnalyzer.analyze(s)
        val sampleCsv = SessionExporter.sampleCsv(s)
        assertEquals("timestamp_ns,x_rad_s,y_rad_s,z_rad_s,accuracy,camera_yaw_rad,camera_pitch_rad,tracking_inlier_ratio", sampleCsv.lineSequence().first())
        assertTrue(sampleCsv.lineSequence().drop(1).first().split(',')[5].isEmpty())
        val metricCsv = SessionExporter.metricsCsv(report)
        assertTrue(metricCsv.contains("camera_pixel_displacement"))
        assertTrue(metricCsv.contains("UNAVAILABLE"))
        assertTrue(metricCsv.contains("sync_best_correlation"))
        assertTrue(metricCsv.contains("sync_evidence_detail"))
        val json = SessionExporter.reportJson(s, report)
        assertTrue(json.contains("\"game_id\": \"valorant_mobile_cn\""))
        assertTrue(json.contains("\"fov_calibration\": \"UNCALIBRATED\""))
        assertTrue(json.contains("sensor_camera_temporal_correlation"))
        assertTrue(json.contains("\"synchronization\""))
        assertTrue(json.contains("best_correlation"))
    }

    private fun session(
        fovState: FovCalibrationState,
        fov: CameraFov?,
        syncOffset: Long?,
        syncUncertainty: Long?
    ): Session {
        val profile = GameProfileManager.valorantCn(32.0, "mobile-test", "three sweeps", fov, fovState)
        val start = 1_000_000_000L
        val gyro = (0..300).map { i ->
            val t = start + i * 10_000_000L
            val phase = i / 300.0 * Math.PI * 4.0
            GyroPoint(t, 0.05 * kotlin.math.sin(phase), 0.03 * kotlin.math.cos(phase), 0.08 + 0.04 * kotlin.math.sin(phase), 3)
        }
        val camera = (1..25).map { i ->
            val t = start + i * 100_000_000L
            val phase = i / 25.0 * Math.PI * 4.0
            val dx = 3.0 * kotlin.math.sin(phase)
            val dy = 2.0 * kotlin.math.cos(phase)
            CameraPoint(t, dx, dy, dx / 1000.0, dy / 700.0, i * dx, i * dy,
                i * dx / 1000.0, i * dy / 700.0,
                if (fovState == FovCalibrationState.CALIBRATED) i * .01 else null,
                if (fovState == FovCalibrationState.CALIBRATED) i * .005 else null,
                .82, 32)
        }
        val manifest = SessionManifest("test-session", profile, CaptureKind.IMPORT, 1L, "gyro.csv", "video.mp4",
            syncOffset, syncUncertainty, markersNs = listOf(start+200_000_000L,start+700_000_000L,
                start+900_000_000L,start+1_400_000_000L,start+1_600_000_000L,start+2_100_000_000L),
            syncMethod=if(syncOffset!=null) "manual" else null)
        val calibration = CalibrationResult(Vec3(0.0,0.0,0.0),Vec3(.001,.001,.001),Vec3(0.0,0.0,0.0),
            .01,1000,10.0,10,100.0,true, emptyList(),"test gyro",1L)
        return Session(manifest, gyro, camera, calibration)
    }
}
