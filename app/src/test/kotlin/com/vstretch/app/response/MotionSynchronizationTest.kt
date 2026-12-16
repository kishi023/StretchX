package com.vstretch.app.response

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class MotionSynchronizationTest {
    @Test fun estimatesKnownPositiveAndNegativeOffsets() {
        listOf(730_000_000L, -430_000_000L).forEach { expected ->
            val (gyro, camera) = synthetic(expected)
            val result = MotionSynchronizationEstimator.estimate(gyro, camera, 20_000_000L)
            assertTrue("$expected -> $result", result.valid)
            assertNotNull(result.offsetNs)
            assertTrue("offset error=${result.offsetNs!! - expected}", kotlin.math.abs(result.offsetNs!! - expected) <= 20_000_000L)
            assertTrue(result.uncertaintyNs!! <= 20_000_000L)
            assertTrue(result.confidence!! >= .55)
        }
    }

    @Test fun alignsStreamRelativeVideoToElapsedRealtimeGyroWithoutAssumingEqualStarts() {
        val gyroBootClock=42_000_000_000_000L
        val (gyro,camera)=synthetic(730_000_000L,videoBase=0L,gyroBase=gyroBootClock)
        val result=MotionSynchronizationEstimator.estimate(gyro,camera,20_000_000L)
        assertTrue(result.toString(),result.valid)
        assertTrue(kotlin.math.abs(result.offsetNs!!-(gyroBootClock+730_000_000L))<=20_000_000L)
    }

    @Test fun missingTimestampsAndSensorGapsAreRejectedWithoutOffset() {
        assertNull(MotionSynchronizationEstimator.estimate(emptyList(), emptyList()).offsetNs)
        val (gyro, camera) = synthetic(250_000_000L)
        val nonMonotonic=gyro.toMutableList().apply { this[200]=this[200].copy(timestampNs=this[199].timestampNs) }
        val invalidOrder=MotionSynchronizationEstimator.estimate(nonMonotonic,camera,20_000_000L)
        assertFalse(invalidOrder.valid); assertNull(invalidOrder.offsetNs)
        val gap = gyro.toMutableList().apply { removeAll { it.timestampNs in (gyro[200].timestampNs + 1)..(gyro[260].timestampNs - 1) } }
        val result = MotionSynchronizationEstimator.estimate(gap, camera, 20_000_000L)
        assertFalse(result.valid)
        assertNull(result.offsetNs)
        assertTrue(result.reason.orEmpty().contains("gap"))
    }

    @Test fun lowMotionAndPeriodicAmbiguityAreRejected() {
        val (gyro, camera) = synthetic(350_000_000L)
        val stillGyro = gyro.map { it.copy(xRadS=0.0, zRadS=0.0) }
        val stillCamera = camera.map { it.copy(normalizedDx=0.0, normalizedDy=0.0) }
        assertFalse(MotionSynchronizationEstimator.estimate(stillGyro,stillCamera,20_000_000L).valid)

        val (periodicGyro, periodicCamera) = synthetic(350_000_000L, periodic=true)
        val periodic = MotionSynchronizationEstimator.estimate(periodicGyro,periodicCamera,20_000_000L)
        assertFalse(periodic.valid)
        assertNull(periodic.offsetNs)
        assertTrue(periodic.reason.orEmpty().contains("ambiguous") || periodic.reason.orEmpty().contains("uncertainty"))
    }

    @Test fun legacyLiveMarkerPairDoesNotClaimSynchronization() {
        val result=TimestampSynchronizer.align(null,null,listOf(9_000_000_000L),listOf(0L),null)
        assertFalse(result.valid)
        assertNull(result.offsetNs)
        assertNull(result.uncertaintyNs)
        val overLimitManual=TimestampSynchronizer.align(120_000_000L,21_000_000L,emptyList(),emptyList())
        assertFalse(overLimitManual.valid)
        assertNull(overLimitManual.offsetNs)
    }

    private fun synthetic(offsetNs:Long, periodic:Boolean=false, videoBase:Long=5_000_000_000L, gyroBase:Long=5_000_000_000L):Pair<List<GyroPoint>,List<CameraPoint>> {
        val videoStep=20_000_000L
        val sensorStep=10_000_000L
        val videoDuration=20_000_000_000L
        fun motion(t:Double):Double = if(periodic) sin(2.0*PI*.8*t) else {
            val bucket=(t*10.0).toInt()
            val random=((bucket.toLong()*1103515245L+12345L) and 0x7fffffffL).toDouble()/0x7fffffffL
            (random-.5)*2.0 + .17*sin(2.0*PI*2.13*t)
        }
        val sensorStart=offsetNs-1_000_000_000L
        val sensorEnd=offsetNs+videoDuration+1_000_000_000L
        val gyro=generateSequence(sensorStart) { it+sensorStep }.takeWhile { it<=sensorEnd }.map { ts ->
            val t=(ts-offsetNs)/1e9
            GyroPoint(gyroBase+ts,0.0,0.0,motion(t),3)
        }.toList()
        val camera=(0..(videoDuration/videoStep).toInt()).map { i ->
            val t=videoBase+i*videoStep
            val v=motion(i*videoStep/1e9)
            CameraPoint(t,0.0,0.0,v*videoStep/1e9,0.0,0.0,0.0,0.0,0.0,null,null,.9,30,t)
        }
        return gyro to camera
    }
}
