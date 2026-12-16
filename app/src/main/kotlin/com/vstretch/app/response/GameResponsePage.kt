package com.vstretch.app.response

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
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
    private lateinit var horizontalFov:EditText; private lateinit var verticalFov:EditText; private lateinit var gyroMode:EditText
    private lateinit var offsetUncertainty:EditText
    private lateinit var profilePicker:Spinner; private lateinit var fovCalibrated:CheckBox; private lateinit var fovStatus:TextView
    private lateinit var testName:EditText
    private var selectedProfile=GameProfileId.VALORANT_MOBILE_CN
    private var loadingProfile=false
    private var reportMetrics:LinearLayout?=null
    private val profilePrefs by lazy { a.getSharedPreferences("response_game_profiles", Activity.MODE_PRIVATE) }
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
        profilePicker=Spinner(a).apply {
            adapter=ArrayAdapter(a,android.R.layout.simple_spinner_dropdown_item,GameProfileId.values().map { it.label })
            setSelection(GameProfileId.values().indexOf(selectedProfile),false)
        }
        sensitivity=field("Gyro sensitivity (user entered)",true); version=field("Game version (optional)"); testName=field("Test selection/name")
        gyroMode=field("Gyro mode (Aim Champ; user supplied)"); offset=field("Manual video-to-gyro offset (ms)",true)
        horizontalFov=field("Horizontal FOV in degrees (optional)",true); verticalFov=field("Vertical FOV in degrees (optional)",true)
        offsetUncertainty=field("Manual alignment uncertainty in ms (required)",true)
        fovCalibrated=CheckBox(a).apply {
            text="I calibrated these FOV values for this selected game/profile"
            setTextColor(Ui.TEXT); buttonTintList=android.content.res.ColorStateList.valueOf(Ui.PINK)
        }
        fovStatus=Ui.tv(a,"FOV status: UNCALIBRATED",12f,Ui.WARN)
        loadingProfile=true
        selectedProfile=GameProfileId.values().firstOrNull { it.key==profilePrefs.getString("selected_profile",GameProfileId.VALORANT_MOBILE_CN.key) } ?: GameProfileId.VALORANT_MOBILE_CN
        profilePicker.setSelection(GameProfileId.values().indexOf(selectedProfile),false)
        loadProfileFields()
        listOf(sensitivity,version,testName,gyroMode,horizontalFov,verticalFov).forEach { input ->
            input.addTextChangedListener(object:TextWatcher {
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) { if(!loadingProfile) { saveProfileFields(); updateFovState() } }
                override fun afterTextChanged(s:Editable?) {}
            })
        }
        fovCalibrated.setOnCheckedChangeListener { _, _ -> if(!loadingProfile) { saveProfileFields(); updateFovState() } }
        profilePicker.onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent:AdapterView<*>?) {}
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long) {
                val newProfile=GameProfileId.values()[position]
                if(newProfile!=selectedProfile) {
                    saveProfileFields(); selectedProfile=newProfile
                    profilePrefs.edit().putString("selected_profile",newProfile.key).apply()
                    loadingProfile=true; loadProfileFields(); loadingProfile=false; updateFovState()
                }
            }
        }
        loadingProfile=false
        offset.addTextChangedListener(simpleWatcher { saveProfileFields() })
        offsetUncertainty.addTextChangedListener(simpleWatcher { saveProfileFields() })
        updateFovState()
        return card("GAME RESPONSE PROFILE", profilePicker,
            Ui.tv(a,"Sensitivity and FOV values are isolated by game profile. Aim Champ values are never reused for Valorant Mobile CN.",12f,Ui.MUTED),
            sensitivity,version,testName,gyroMode,horizontalFov,verticalFov,fovCalibrated,fovStatus,offset,offsetUncertainty)
    }

    private fun simpleWatcher(onChange:()->Unit)=object:TextWatcher {
        override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
        override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) { if(!loadingProfile) onChange() }
        override fun afterTextChanged(s:Editable?) {}
    }

    private fun loadProfileFields() {
        val p=selectedProfile.key
        sensitivity.setText(profilePrefs.getString("${p}_sensitivity",""))
        version.setText(profilePrefs.getString("${p}_version",""))
        testName.setText(profilePrefs.getString("${p}_test",""))
        gyroMode.setText(profilePrefs.getString("${p}_gyro_mode",""))
        horizontalFov.setText(profilePrefs.getString("${p}_fov_h",""))
        verticalFov.setText(profilePrefs.getString("${p}_fov_v",""))
        offset.setText(profilePrefs.getString("${p}_offset",""))
        offsetUncertainty.setText(profilePrefs.getString("${p}_offset_uncertainty",""))
        fovCalibrated.isChecked=profilePrefs.getBoolean("${p}_fov_calibrated",false)
    }

    private fun saveProfileFields() {
        if(!::sensitivity.isInitialized) return
        val p=selectedProfile.key
        profilePrefs.edit().putString("${p}_sensitivity",sensitivity.text.toString())
            .putString("${p}_version",version.text.toString()).putString("${p}_test",testName.text.toString())
            .putString("${p}_gyro_mode",gyroMode.text.toString()).putString("${p}_fov_h",horizontalFov.text.toString())
            .putString("${p}_fov_v",verticalFov.text.toString()).putBoolean("${p}_fov_calibrated",fovCalibrated.isChecked)
            .putString("${p}_offset",offset.text.toString()).putString("${p}_offset_uncertainty",offsetUncertainty.text.toString())
            .apply()
    }

    private fun fovInput():CameraFov? {
        val h=horizontalFov.text.toString().toDoubleOrNull() ?: return null
        val v=verticalFov.text.toString().toDoubleOrNull() ?: return null
        return try { CameraFov(h,v) } catch(_:IllegalArgumentException) { null }
    }

    private fun updateFovState() {
        if(!::fovStatus.isInitialized) return
        val calibrated=fovCalibrated.isChecked && fovInput()!=null
        fovStatus.text="FOV status: ${if(calibrated) "CALIBRATED" else "UNCALIBRATED"} · ${selectedProfile.label}"
        fovStatus.setTextColor(if(calibrated) Ui.OK else Ui.WARN)
    }

    private fun createGameProfile():GameProfile {
        val sensText=sensitivity.text.toString().trim()
        val sens=if(sensText.isEmpty()) null else sensText.toDoubleOrNull()?.takeIf { it.isFinite() }
            ?: throw IllegalArgumentException("Sensitivity must be a finite number")
        val fov=fovInput()
        val state=if(fovCalibrated.isChecked && fov!=null) FovCalibrationState.CALIBRATED else FovCalibrationState.UNCALIBRATED
        val test=testName.text.toString().ifBlank { "Manual response test" }
        val gameVersion=version.text.toString().takeIf(String::isNotBlank)
        return when(selectedProfile) {
            GameProfileId.VALORANT_MOBILE_CN -> GameProfileManager.valorantCn(sens,gameVersion,test,fov,state)
            GameProfileId.AIM_CHAMP -> GameProfileManager.aimChamp(sens,gameVersion,gyroMode.text.toString().takeIf(String::isNotBlank),test,fov,state)
        }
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
    private fun reportCard():View {
        val metrics=LinearLayout(a).apply { orientation=LinearLayout.VERTICAL }
        reportMetrics=metrics
        val report=session?.let(ResponseAnalyzer::analyze)
        if(report==null) metrics.addView(Ui.tv(a,"No analysis yet.",12f,Ui.MUTED)) else renderMetrics(report)
        return card("MEASUREMENT REPORT",metrics,
            button("Export Report JSON") { export(json=true) },
            button("Export Measurements CSV") { export(json=false,metrics=false) },
            button("Export Metric Report CSV") { export(json=false,metrics=true) })
    }

    private fun renderMetrics(report:AnalysisReport) {
        val holder=reportMetrics ?: return
        holder.removeAllViews()
        holder.addView(Ui.tv(a,"Game: ${session?.manifest?.profile?.displayName ?: selectedProfile.label} · FOV: ${report.fovCalibration}",12f,Ui.TEXT,true))
        val sync=report.synchronization
        val syncOffset=sync.offsetNs?.let { "%.3f ms".format(java.util.Locale.US,it/1e6) } ?: "—"
        val syncUncertainty=sync.uncertaintyNs?.let { "%.3f ms".format(java.util.Locale.US,it/1e6) } ?: "—"
        val syncQuality=sync.confidence?.let { "%.3f correlation".format(java.util.Locale.US,it) } ?: when(sync.method) { "manual"->"user supplied uncertainty"; "markers"->"marker residual evidence"; else->"—" }
        holder.addView(Ui.tv(a,"Synchronization: ${if(sync.valid) "VALID" else "UNAVAILABLE"} · ${sync.method}\nOffset: $syncOffset · Uncertainty: $syncUncertainty · Confidence: $syncQuality\nEvidence: ${sync.evidence?.detail ?: sync.reason ?: "not measured"}",12f,if(sync.valid) Ui.OK else Ui.WARN,true))
        report.metrics.forEach { metric ->
            val value=metric.value?.let { "${"%.6f".format(java.util.Locale.US,it)} ${metric.unit}" } ?: "Unavailable · ${metric.reason ?: "not measured"}"
            val quality=metric.quality?.let { "${metric.qualityLabel}: ${"%.3f".format(java.util.Locale.US,it)}" } ?: metric.qualityLabel
            holder.addView(Ui.tv(a,"${metric.key}: $value\n${metric.validity} · ${metric.source} · $quality\nCalibration: ${metric.calibrationDependencies.joinToString().ifBlank { "none" }}",11f,
                if(metric.validity==MetricValidity.UNAVAILABLE || metric.validity==MetricValidity.INVALID) Ui.WARN else Ui.MUTED).apply { setPadding(0,dp(7),0,dp(4)) })
        }
    }
    private fun pick(code:Int,type:String) { a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); this.type=type },code) }
    fun onResult(request:Int,result:Int,data:Intent?) {
        if(request==REQ_PROJECTION && result==Activity.RESULT_OK && data!=null) {
            LiveCaptureManager.start(a,result,data)
            status?.text="Live Capture: recording · Gyro: active · Sync: automatic motion matching after import"
            return
        }
        if(result!=Activity.RESULT_OK || data?.data==null) return
        when(request) { REQ_VIDEO->video=data.data; REQ_CSV->csv=data.data; REQ_JSON->metadata=data.data }
        status?.text="Video: ${if(video!=null) "ready" else "—"}  ·  Gyro CSV: ${if(csv!=null) "ready" else "—"}  ·  Sync: automatic motion matching pending"
    }
    private fun analyzeImport() {
        val vu=video; val cu=csv
        if(vu==null || cu==null) { toast("Select both gameplay video and gyro CSV"); return }
        status?.text="Validating files and synchronization…"
        val profile=try { createGameProfile() }
            catch(e:Exception) { toast(e.message ?: "Invalid game profile input"); return }
        val manual=offset.text.toString().toDoubleOrNull()?.let { (it*1e6).toLong() }
        val manualUncertainty=offsetUncertainty.text.toString().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.let { (it*1e6).toLong() }
        exec.execute {
            val videoAvailable=try { a.contentResolver.openAssetFileDescriptor(vu,"r")?.use { it.length < 0L || it.length > 0L } == true } catch(_:Exception) { false }
            if(!videoAvailable) { a.runOnUiThread { status?.text="INVALID IMPORT · Gameplay video is unavailable or unreadable" }; return@execute }
            val (gyro,issues)=ImportCaptureManager.parseGyro(a.contentResolver,cu)
            if(issues.isNotEmpty()) { a.runOnUiThread { status?.text="INVALID CSV · ${issues.joinToString("; ")}" }; return@execute }
            var markersGyro=emptyList<Long>(); var markersVideo=emptyList<Long>(); var repetitions=emptyList<Long>(); var markerUncertainty:Long?=null
            try { metadata?.let { m -> val j=ImportCaptureManager.parseMetadata(a.contentResolver,m); val ga=j.optJSONArray("gyro_markers_ns"); val va=j.optJSONArray("video_markers_ns"); if(ga!=null&&va!=null) { markersGyro=(0 until ga.length()).map(ga::getLong); markersVideo=(0 until va.length()).map(va::getLong) }; val reps=j.optJSONArray("repetition_markers_ns"); if(reps!=null) repetitions=(0 until reps.length()).map(reps::getLong); if(j.has("synchronization_uncertainty_ns")) markerUncertainty=j.getLong("synchronization_uncertainty_ns") } } catch(e:Exception) { }
            val tracking=CameraMotionEstimator.estimate(a,vu,0L,profile.fov.takeIf { profile.fovCalibration==FovCalibrationState.CALIBRATED })
            val markerSync=if(manual==null && markersGyro.size>=2 && markerUncertainty!=null)
                TimestampSynchronizer.align(null,null,markersGyro,markersVideo,markerUncertainty) else null
            val manualSync=if(manual!=null) TimestampSynchronizer.align(manual,manualUncertainty,emptyList(),emptyList()) else null
            val sync=when {
                manualSync?.valid==true -> manualSync
                markerSync?.valid==true -> markerSync
                else -> MotionSynchronizationEstimator.estimate(gyro,tracking.points,tracking.frameIntervalNs)
            }
            val imported=SessionManager.imported(profile,gyro,ImportCaptureManager.displayName(a.contentResolver,cu)?:"gyro.csv",vu,ImportCaptureManager.displayName(a.contentResolver,vu),sync,repetitions)
            val allIssues=issues+imported.issues
            if(imported.session==null) { a.runOnUiThread { status?.text="INVALID IMPORT · ${allIssues.distinct().joinToString("; ")}" }; return@execute }
            val alignedPoints=if(sync.valid && sync.offsetNs!=null) tracking.points.map { p ->
                val videoTs=p.videoTimestampNs ?: p.timestampNs
                p.copy(timestampNs=videoTs+sync.offsetNs)
            } else tracking.points
            val tracked=imported.session.copy(camera=alignedPoints,calibration=GyroPrefs(a).loadCalibration(),manifest=imported.session.manifest.copy(droppedFrames=tracking.rejectedFrames))
            val report=ResponseAnalyzer.analyze(tracked); session=tracked
            a.runOnUiThread {
                val syncOffset=sync.offsetNs?.let { "%.3f ms".format(java.util.Locale.US,it/1e6) } ?: "—"
                val syncUncertainty=sync.uncertaintyNs?.let { "%.3f ms".format(java.util.Locale.US,it/1e6) } ?: "—"
                val syncConfidence=sync.confidence?.let { "%.3f".format(java.util.Locale.US,it) } ?: when(sync.method) { "manual"->"user supplied uncertainty"; "markers"->"marker residual evidence"; else->"—" }
                status?.text="${report.status} · ${tracking.status} · FOV ${report.fovCalibration}\nSync ${if(sync.valid) "VALID" else "UNAVAILABLE"} (${sync.method}) · offset $syncOffset · uncertainty $syncUncertainty · confidence $syncConfidence\n${sync.reason ?: ""}"
                renderMetrics(report)
            }
        }
    }
    private fun export(json:Boolean,metrics:Boolean=false) {
        val s=session ?: run { toast("Analyze a session before exporting"); return }
        val report=ResponseAnalyzer.analyze(s)
        val intent=Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(if(json) "application/json" else "text/csv")
            .putExtra(Intent.EXTRA_TITLE,when { json->"stretchx_response.json"; metrics->"stretchx_metric_report.csv"; else->"stretchx_response.csv" })
        pendingExportJson=json; pendingExportMetrics=metrics; pendingSession=s; pendingReport=report
        a.startActivityForResult(intent,if(metrics) REQ_METRICS_EXPORT else REQ_EXPORT)
    }
    fun saveExport(uri:Uri?) { if(uri==null)return; try { val s=pendingSession?:return; val r=pendingReport?:return
        when { pendingExportJson->SessionExporter.writeJson(a.contentResolver,uri,s,r); pendingExportMetrics->SessionExporter.writeMetricsCsv(a.contentResolver,uri,r); else->SessionExporter.writeCsv(a.contentResolver,uri,s,r) }
        toast("Report exported") } catch(e:Exception) { toast("Export failed: ${e.message}") } }
    companion object {
        const val REQ_VIDEO=7310; const val REQ_CSV=7311; const val REQ_JSON=7312; const val REQ_PROJECTION=7313; const val REQ_EXPORT=7314; const val REQ_METRICS_EXPORT=7315
        private var pendingExportJson=false; private var pendingExportMetrics=false; private var pendingSession:Session?=null; private var pendingReport:AnalysisReport?=null
    }
}
