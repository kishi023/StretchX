package com.vstretch.app.response

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.content.Context
import android.os.SystemClock
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import java.io.File
import java.io.BufferedWriter
import java.io.FileWriter
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Each start consumes one fresh consent result/token. The service never retries/reuses it. */
class LiveCaptureService : Service(), SensorEventListener {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var gyro: SensorManager? = null
    private val stopping = AtomicBoolean(false)
    private var output: File? = null
    private var captureStartNs: Long = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopCapture(); return START_NOT_STICKY }
        if (projection != null) { stopSelf(); return START_NOT_STICKY }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (resultCode != Activity.RESULT_OK || data == null) { stopSelf(); return START_NOT_STICKY }
        startForeground(NOTIFICATION_ID, notification())
        try {
            val pm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = pm.getMediaProjection(resultCode, data).also { p -> p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopCapture() }
            }, null) }
            output = File(getExternalFilesDir(null), "capture_${System.currentTimeMillis()}.mp4")
            val width = resources.displayMetrics.widthPixels; val height=resources.displayMetrics.heightPixels; val dpi=resources.displayMetrics.densityDpi
            val r = createRecorder()
            recorder = r
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE); r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264); r.setVideoEncodingBitRate(12_000_000); r.setVideoFrameRate(30)
            r.setVideoSize(width - width%2, height-height%2); r.setOutputFile(output!!.absolutePath); r.prepare()
            display = projection!!.createVirtualDisplay("StretchX Response Capture", width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null)
            captureStartNs = SystemClock.elapsedRealtimeNanos()
            r.start()
            GyroStreamManager.start(this)
        } catch (_: Exception) { stopCapture() }
        return START_NOT_STICKY
    }

    override fun onSensorChanged(event: SensorEvent) { GyroStreamManager.offer(event.timestamp,event.values[0],event.values[1],event.values[2],event.accuracy) }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    private fun stopCapture() {
        if (!stopping.compareAndSet(false,true)) return
        val samples=GyroStreamManager.stop(this)
        try { display?.release() } catch (_: Exception) {}
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.reset(); recorder?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try {
            output?.parentFile?.let { dir ->
                val stem=output!!.nameWithoutExtension
                val gyroFile=File(dir,"${stem}_gyro.csv")
                val metadataFile=File(dir,"${stem}_metadata.json")
                BufferedWriter(FileWriter(gyroFile)).use { w ->
                    w.appendLine("timestamp_ns,elapsed_ms,x_rad_s,y_rad_s,z_rad_s,accuracy")
                    val first=samples.firstOrNull()?.timestampNs ?: captureStartNs
                    samples.forEach { s -> w.appendLine(String.format(Locale.US,"%d,%.3f,%.8f,%.8f,%.8f,%d",s.timestampNs,(s.timestampNs-first)/1e6,s.xRadS,s.yRadS,s.zRadS,s.accuracy)) }
                }
                val manifest=JSONObject().put("session_id",stem).put("game","Valorant Mobile CN")
                    .put("gyro_mode","Always On").put("capture_kind","LIVE")
                    .put("gyro_timestamp_timebase","SensorEvent.timestamp: elapsedRealtimeNanos since boot")
                    .put("video_timestamp_timebase","MP4 track presentationTimeUs: stream-relative")
                    .put("capture_start_elapsed_realtime_ns",captureStartNs)
                    .put("sensor_interrupted",samples.isEmpty()).put("created_at_epoch_ms",System.currentTimeMillis())
                    .put("gyro_first_timestamp_ns",samples.firstOrNull()?.timestampNs ?: JSONObject.NULL)
                    .put("gyro_last_timestamp_ns",samples.lastOrNull()?.timestampNs ?: JSONObject.NULL)
                    .put("synchronization_status","UNESTIMATED")
                metadataFile.writeText(manifest.toString(2))
                if(output!!.isFile && gyroFile.isFile && metadataFile.isFile)
                    LiveCaptureManager.record(LiveCaptureFiles(output!!,gyroFile,metadataFile))
            }
        } catch (_: Exception) { }
        display=null; recorder=null; projection=null
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }
    override fun onDestroy() { stopCapture(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    private fun createRecorder():MediaRecorder = if(Build.VERSION.SDK_INT>=31) MediaRecorder(this) else MediaRecorder()

    private fun notification(): Notification {
        val manager=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if(Build.VERSION.SDK_INT>=26) manager.createNotificationChannel(NotificationChannel(CHANNEL,"Game Response Capture",NotificationManager.IMPORTANCE_LOW))
        val stop=PendingIntent.getService(this,12,Intent(this,LiveCaptureService::class.java).setAction(ACTION_STOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b=if(Build.VERSION.SDK_INT>=26) Notification.Builder(this,CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this)
        val icon=android.graphics.drawable.Icon.createWithResource(this,android.R.drawable.ic_media_pause)
        return b.setContentTitle("StretchX · Live Capture").setContentText("Screen and gyro capture active")
            .setSmallIcon(android.R.drawable.presence_video_online).addAction(Notification.Action.Builder(icon,"Stop",stop).build()).build()
    }
    companion object {
        const val ACTION_STOP="com.vstretch.app.response.STOP_CAPTURE"
        const val EXTRA_RESULT="projection_result"; const val EXTRA_DATA="projection_data"
        private const val CHANNEL="response_capture"; private const val NOTIFICATION_ID=2401
    }
}

data class LiveCaptureFiles(val video:File,val gyroCsv:File,val metadata:File)
object LiveCaptureManager {
    @Volatile var latestCapture:LiveCaptureFiles?=null
        private set
    internal fun record(files:LiveCaptureFiles) { latestCapture=files }
    fun start(context: android.content.Context, resultCode: Int, permissionData: Intent) {
        val intent=Intent(context,LiveCaptureService::class.java)
            .putExtra(LiveCaptureService.EXTRA_RESULT,resultCode)
            .putExtra(LiveCaptureService.EXTRA_DATA,permissionData)
        if(Build.VERSION.SDK_INT>=26) context.startForegroundService(intent) else context.startService(intent)
    }
    fun stop(context: android.content.Context) {
        context.startService(Intent(context,LiveCaptureService::class.java).setAction(LiveCaptureService.ACTION_STOP))
    }
    fun latest():LiveCaptureFiles?=latestCapture
}

object GyroStreamManager : SensorEventListener {
    private val samples=java.util.concurrent.CopyOnWriteArrayList<GyroPoint>()
    @Volatile private var active=false
    fun start(service: Service) {
        samples.clear(); val manager=service.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor=manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: throw IllegalStateException("Gyroscope unavailable")
        active=true; check(manager.registerListener(this,sensor,SensorManager.SENSOR_DELAY_GAME)) { "Gyroscope registration failed" }
    }
    override fun onSensorChanged(event: SensorEvent) { offer(event.timestamp,event.values[0],event.values[1],event.values[2],event.accuracy) }
    fun offer(ts:Long,x:Float,y:Float,z:Float,accuracy:Int) { if(active) samples.add(GyroPoint(ts,x.toDouble(),y.toDouble(),z.toDouble(),accuracy)) }
    fun stop(service: Service): List<GyroPoint> {
        active=false; (service.getSystemService(Context.SENSOR_SERVICE) as SensorManager).unregisterListener(this)
        return samples.toList()
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
