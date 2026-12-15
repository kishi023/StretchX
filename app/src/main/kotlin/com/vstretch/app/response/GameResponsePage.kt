package com.vstretch.app.response

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.vstretch.app.gyro.GyroPrefs
import com.vstretch.app.SurfaceDrawable
import com.vstretch.app.Ui
import com.vstretch.app.motion.GlowCard
import java.util.concurrent.Executors

class GameResponsePage(private val a: Activity, private val toast:(String)->Unit) {
    private val exec=Executors.newSingleThreadExecutor()
    private var video:Uri?=null; private var csv:Uri?=null; private var metadata:Uri?=null
    private var session:Session?=null; private var status:TextView?=null
    private lateinit var sensitivity:EditText; private lateinit var version:EditText; private lateinit var offset:EditText
    private lateinit var horizontalFov:EditText; private lateinit var verticalFov:EditText
    private lateinit var offsetUncertainty:EditText
    fun cards():List<View> = listOf(profileCard(), captureCard(), reportCard())
    private fun dp(v:Int)=Ui.dp(a,v)
    private fun card(title:String,vararg views:View)=GlowCard(a).apply {
        orientation=LinearLayout.VERTICAL; background=Ui.panel(context); setPadding(dp(18),dp(16),dp(18),dp(18))
        layoutParams=LinearLayout.LayoutParams(-1,-2).apply { setMargins(dp(5),dp(5),dp(5),dp(5)) }
        addView(Ui.title(context,title)); views.forEach { view -> addView(view) }
    }
    private fun field(hint:String,numeric:Boolean=false)=EditText(a).apply {
        this.hint=hint; setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM); textSize=14f
        inputType=if(numeric) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED else InputType.TYPE_CLASS_TEXT
        background=SurfaceDrawable(Ui.SURFACE_HI,Ui.LINE,dp(1).toFloat(),dp(10).toFloat()); setPadding(dp(12),dp(8),dp(12),dp(8))
    }
    private fun button(text:String,click:()->Unit)=android.widget.Button(a).apply {
        this.text=text; setTextColor(Ui.ON_PINK); textSize=14f; isAllCaps=false
        background=Ui.round(Ui.PINK,dp(12).toFloat()); setPadding(dp(12),dp(8),dp(12),dp(8))
        layoutParams=LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(7) }
        setOnClickListener { click() }
    }
    private fun profileCard():View {
        sensitivity=field("Gyro sensitivity (user entered)",true); version=field("Game version (optional)"); offset=field("Manual video-to-gyro offset (ms)",true)
        horizontalFov=field("Horizontal camera FOV in degrees (required)",true); verticalFov=field("Vertical camera FOV in degrees (required)",true)
        offsetUncertainty=field("Manual alignment uncertainty in ms (required)",true)
        return card("VALORANT CN · GYRO ALWAYS ON", Ui.tv(a,"Sensitivity and camera FOV are user supplied. Enter game version and synchronization offset plus its uncertainty when markers are unavailable.",12f,Ui.MUTED), sensitivity,version,horizontalFov,verticalFov,offset,offsetUncertainty)
    }
    private fun captureCard():View {
        status=Ui.tv(a,"Video: not selected  ·  Gyro CSV: not selected  ·  Sync: pending",12f,Ui.MUTED)
        val live=button("Request Live Capture") {
            val pm=a.getSystemService(android.content.Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            a.startActivityForResult(pm.createScreenCaptureIntent(),REQ_PROJECTION)
        }
        return card("CAPTURE SOURCE", button("Import Gameplay Video") { pick(REQ_VIDEO,"video/*") },
            button("Import Gyroscope CSV") { pick(REQ_CSV,"text/*") },button("Import Session Metadata JSON") { pick(REQ_JSON,"application/json") },
            live, button("Stop Live Capture") { LiveCaptureManager.stop(a); status?.text="Live capture stopping; tap Load Latest Capture when recording files are finalized" },
            button("Load Latest Live Capture") {
                val latest=LiveCaptureManager.latest()
                if(latest==null) toast("No completed live capture is available") else {
                    video=Uri.fromFile(latest.video); csv=Uri.fromFile(latest.gyroCsv); metadata=Uri.fromFile(latest.metadata)
                    status?.text="Live capture files loaded · enter manual sync offset and uncertainty, then Analyze"
                }
            },
            status!!, button("Analyze Imported Session") { analyzeImport() })
    }
    private fun reportCard():View = card("MEASUREMENT REPORT", Ui.tv(a,"No analysis yet. Reports only contain values supported by paired sensor and camera observations.",12f,Ui.MUTED),
        button("Export Report JSON") { export(true) },button("Export Measurements CSV") { export(false) })
    private fun pick(code:Int,type:String) { a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); this.type=type },code) }
    fun onResult(request:Int,result:Int,data:Intent?) {
        if(request==REQ_PROJECTION && result==Activity.RESULT_OK && data!=null) {
            LiveCaptureManager.start(a,result,data)
            status?.text="Live Capture: recording · Gyro: active · Sync: video timestamps"
            return
        }
        if(result!=Activity.RESULT_OK || data?.data==null) return
        when(request) { REQ_VIDEO->video=data.data; REQ_CSV->csv=data.data; REQ_JSON->metadata=data.data }
        status?.text="Video: ${if(video!=null) "ready" else "—"}  ·  Gyro CSV: ${if(csv!=null) "ready" else "—"}  ·  Sync: ${if(offset.text.isNotBlank()) "manual offset" else "markers/metadata required"}"
    }
    private fun analyzeImport() {
        val vu=video; val cu=csv
        if(vu==null || cu==null) { toast("Select both gameplay video and gyro CSV"); return }
        status?.text="Validating files and synchronization…"
        val profile=try { GameProfileManager.valorantCn(sensitivity.text.toString().toDoubleOrNull(),version.text.toString().takeIf(String::isNotBlank),"Manual response test") }
            catch(_:Exception) { toast("Sensitivity must be a number"); return }
        val manual=offset.text.toString().toDoubleOrNull()?.let { (it*1e6).toLong() }
        val manualUncertainty=offsetUncertainty.text.toString().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.let { (it*1e6).toLong() }
        val hfov=horizontalFov.text.toString().toDoubleOrNull(); val vfov=verticalFov.text.toString().toDoubleOrNull()
        if(hfov==null || vfov==null || hfov<=0 || hfov>=180 || vfov<=0 || vfov>=180) { toast("Enter valid horizontal and vertical FOV from game settings"); return }
        exec.execute {
            val videoAvailable=try { a.contentResolver.openAssetFileDescriptor(vu,"r")?.use { it.length < 0L || it.length > 0L } == true } catch(_:Exception) { false }
            if(!videoAvailable) { a.runOnUiThread { status?.text="INVALID IMPORT · Gameplay video is unavailable or unreadable" }; return@execute }
            val (gyro,issues)=ImportCaptureManager.parseGyro(a.contentResolver,cu)
            if(issues.isNotEmpty()) { a.runOnUiThread { status?.text="INVALID CSV · ${issues.joinToString("; ")}" }; return@execute }
            var markersGyro=emptyList<Long>(); var markersVideo=emptyList<Long>(); var repetitions=emptyList<Long>(); var markerUncertainty:Long?=null
            try { metadata?.let { m -> val j=ImportCaptureManager.parseMetadata(a.contentResolver,m); val ga=j.optJSONArray("gyro_markers_ns"); val va=j.optJSONArray("video_markers_ns"); if(ga!=null&&va!=null) { markersGyro=(0 until ga.length()).map(ga::getLong); markersVideo=(0 until va.length()).map(va::getLong) }; val reps=j.optJSONArray("repetition_markers_ns"); if(reps!=null) repetitions=(0 until reps.length()).map(reps::getLong); if(j.has("synchronization_uncertainty_ns")) markerUncertainty=j.getLong("synchronization_uncertainty_ns") } } catch(e:Exception) { }
            val sync=TimestampSynchronizer.align(manual,manualUncertainty,markersGyro,markersVideo,markerUncertainty)
            val imported=SessionManager.imported(profile,gyro,ImportCaptureManager.displayName(a.contentResolver,cu)?:"gyro.csv",vu,ImportCaptureManager.displayName(a.contentResolver,vu),sync,repetitions)
            val allIssues=issues+imported.issues
            if(imported.session==null) { a.runOnUiThread { status?.text="INVALID IMPORT · ${allIssues.distinct().joinToString("; ")}" }; return@execute }
            val tracking=CameraMotionEstimator.estimate(a,vu,sync.offsetNs,hfov,vfov)
            val tracked=imported.session.copy(camera=tracking.points,calibration=GyroPrefs(a).loadCalibration(),manifest=imported.session.manifest.copy(droppedFrames=tracking.rejectedFrames))
            val report=ResponseAnalyzer.analyze(tracked); session=tracked
            a.runOnUiThread { status?.text="${report.status} · ${tracking.status}\nH gain: ${report.horizontal.gain?.let { "%.4f".format(it) } ?: "—"} · V gain: ${report.vertical.gain?.let { "%.4f".format(it) } ?: "—"}\nDelay: not validated · uncertainty: ${report.uncertainty ?: "not available"}\n${report.reasons.joinToString("; ")}" }
        }
    }
    private fun export(json:Boolean) {
        val s=session ?: run { toast("Analyze a session before exporting"); return }
        val report=ResponseAnalyzer.analyze(s)
        val intent=Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(if(json) "application/json" else "text/csv")
            .putExtra(Intent.EXTRA_TITLE,if(json) "stretchx_response.json" else "stretchx_response.csv")
        pendingExportJson=json; pendingSession=s; pendingReport=report; a.startActivityForResult(intent,REQ_EXPORT)
    }
    fun saveExport(uri:Uri?) { if(uri==null)return; try { val s=pendingSession?:return; val r=pendingReport?:return
        if(pendingExportJson) SessionExporter.writeJson(a.contentResolver,uri,s,r) else SessionExporter.writeCsv(a.contentResolver,uri,s,r)
        toast("Report exported") } catch(e:Exception) { toast("Export failed: ${e.message}") } }
    companion object {
        const val REQ_VIDEO=7310; const val REQ_CSV=7311; const val REQ_JSON=7312; const val REQ_PROJECTION=7313; const val REQ_EXPORT=7314
        private var pendingExportJson=false; private var pendingSession:Session?=null; private var pendingReport:AnalysisReport?=null
    }
}
