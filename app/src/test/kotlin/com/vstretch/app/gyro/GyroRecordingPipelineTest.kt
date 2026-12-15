package com.vstretch.app.gyro

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GyroRecordingPipelineTest {
    @Test fun writesLegacyCsvWithOnlyOriginalSensorTimestamps() {
        val dir = Files.createTempDirectory("gyro-recorder-test").toFile()
        val file = File(dir, "samples.csv")
        val done = CountDownLatch(1)
        var result: RecordResult? = null
        val recorder = GyroRecorder(file, onLimit = { error("unexpected size limit") })
        recorder.start()
        val input = listOf(
            GyroSample(1_000_000_000L, 0.125f, -0.25f, 0.5f, 3),
            GyroSample(1_005_000_000L, 0.25f, -0.5f, 1.0f, 3),
            GyroSample(1_015_000_000L, 0.375f, -0.75f, 1.5f, 2)
        )
        input.forEach(recorder::offer)
        recorder.stop { result = it; done.countDown() }

        assertTrue("writer did not close", done.await(5, TimeUnit.SECONDS))
        val lines = file.readLines()
        assertEquals(GyroRecordingRecovery.HEADER, lines.first())
        assertEquals(4, lines.size)
        assertEquals(input.map { it.tsNs }, lines.drop(1).map { it.substringBefore(',').toLong() })
        assertEquals(listOf("0.000", "5.000", "15.000"), lines.drop(1).map { it.split(',')[1] })
        assertEquals(3L, result?.samples)
        assertEquals(15.0, result?.durationMs ?: -1.0, 0.001)
        assertFalse(result?.interrupted ?: true)
        dir.deleteRecursively()
    }

    @Test fun interruptedRecoveryTruncatesInvalidTailAndKeepsValidRows() {
        val dir = Files.createTempDirectory("gyro-recovery-test").toFile()
        val file = File(dir, "partial.csv")
        file.writeText(
            GyroRecordingRecovery.HEADER + "\n" +
                "2000000000,0.000,0.100000,0.200000,0.300000,3\n" +
                "2010000000,10.000,0.200000,0.300000,0.400000,3\n" +
                "invalid,incomplete"
        )
        val result = GyroRecordingRecovery.inspectPartial(file)
        assertEquals(2L, result.samples)
        assertTrue(result.interrupted)
        assertEquals(-1L, result.dropped)
        assertEquals(10.0, result.durationMs, 0.001)
        assertEquals(3, file.readLines().size)
        dir.deleteRecursively()
    }
}
