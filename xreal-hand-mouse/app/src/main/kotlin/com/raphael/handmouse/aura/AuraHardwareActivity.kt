package com.raphael.handmouse.aura

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.raphael.handmouse.imu.XrealImuClient
import com.raphael.handmouse.service.HandMouseAccessibilityService
import java.util.concurrent.atomic.AtomicLong
import com.raphael.handmouse.aura.AuraDisplayPolicy.Mode

/** Handset-only experimental control. No automatic activation on attach/start, or mutation
 * of a new USB generation. The user confirms the picture separately from Android timing. */
class AuraHardwareActivity:AppCompatActivity() {
    private val manager by lazy { AuraConnectionManager.get(this) }
    private val displays by lazy { getSystemService(DisplayManager::class.java) }
    private val prefs by lazy { getSharedPreferences("aura_hardware_trial",Context.MODE_PRIVATE) }
    private val handler=Handler(Looper.getMainLooper())
    @Volatile private var resumed=false
    @Volatile private var lifecycleEpoch=0L
    private var busy=false
    private var ownsDisplay=false
    private var pending:Pending?=null
    private var imuClient:XrealImuClient?=null
    private var imuFinish:Runnable?=null
    private lateinit var status:TextView
    private lateinit var recoveryWarning:TextView
    private lateinit var route:Spinner
    private lateinit var experimental:CheckBox
    private lateinit var keep:Button
    private lateinit var undo:Button
    private lateinit var trialFooter:LinearLayout
    private lateinit var trialCountdown:TextView
    private val trialTick=object:Runnable {
        override fun run() {
            val trial=pending ?: return
            if(!resumed) return
            if(!busy && !AuraDisplayPolicy.beforeDeadline(SystemClock.elapsedRealtime(),trial.deadline)) {
                start(Action.UNDO)
            } else refreshButtons()
        }
    }
    private val buttons=mutableListOf<Button>()
    private val displayGeneration=AtomicLong(0)
    private val listener=object:DisplayManager.DisplayListener {
        override fun onDisplayAdded(id:Int) { if(id!=Display.DEFAULT_DISPLAY) displayGeneration.incrementAndGet() }
        override fun onDisplayRemoved(id:Int) { if(id!=Display.DEFAULT_DISPLAY) displayGeneration.incrementAndGet() }
        override fun onDisplayChanged(id:Int) { if(id!=Display.DEFAULT_DISPLAY) displayGeneration.incrementAndGet() }
    }
    private data class Timing(val id:Int,val modeId:Int,val width:Int,val height:Int,val hz:Float)
    private data class Output(val timing:Timing,val logicalWidth:Int,val logicalHeight:Int,val generation:Long,
                              val on:Boolean,val supported:String)
    private data class Pending(val generation:Long,val mode:Mode,val timing:Timing,val deadline:Long,
                               val hardwareEpoch:Long)
    private data class Result(val message:String,val pending:Pending?=null)
    private enum class Action(val mode:Mode?=null,val anchor:Boolean?=null) {
        READ, FLAT(Mode.FLAT), WIDE(Mode.ULTRAWIDE), SBS(Mode.SBS),
        ANCHOR_ON(anchor=true), ANCHOR_OFF(anchor=false), KEEP, UNDO,
        READ_OPTICS, FILM_CLEARER, FILM_DARKER, SCREEN_SMALLER, SCREEN_LARGER, RECENTER,
        READ_DISPLAY_DETAIL, RESTORE_FOLLOW;
        val optical get()=this in setOf(READ_OPTICS,FILM_CLEARER,FILM_DARKER,SCREEN_SMALLER,SCREEN_LARGER,RECENTER)
        val reading get()=this==READ || this==READ_OPTICS || this==READ_DISPLAY_DETAIL
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        displays.registerDisplayListener(listener,handler)
        val body=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            val p=(16*resources.displayMetrics.density).toInt()
            setPadding(p,p,p,p)
        }
        fun label(s:String) { body.addView(TextView(this).apply { text=s }) }
        fun infoTitle(title:String,description:String) {
            body.addView(LinearLayout(this).apply {
                gravity=android.view.Gravity.CENTER_VERTICAL
                addView(TextView(this@AuraHardwareActivity).apply {
                    text=title;textSize=19f;setTypeface(null,android.graphics.Typeface.BOLD)
                },LinearLayout.LayoutParams(0,-2,1f))
                addView(ImageButton(this@AuraHardwareActivity).apply {
                    setImageResource(com.raphael.handmouse.R.drawable.ic_info)
                    contentDescription=title+" 안내"
                    setPadding(dp(12),dp(12),dp(12),dp(12))
                    scaleType=ImageView.ScaleType.FIT_CENTER
                    setOnClickListener {
                        androidx.appcompat.app.AlertDialog.Builder(this@AuraHardwareActivity)
                            .setTitle(title).setMessage(description).setPositiveButton(android.R.string.ok,null).show()
                    }
                },LinearLayout.LayoutParams(dp(48),dp(48)))
            })
        }
        recoveryWarning=TextView(this).apply {
            text="복구 상태 확인 필요 · ⓘ"
            setTextColor(androidx.core.content.ContextCompat.getColor(context,com.raphael.handmouse.R.color.hm_warning))
            visibility=android.view.View.GONE
            setOnClickListener { showHardwareInfo() }
        }
        body.addView(recoveryWarning)
        status=TextView(this).apply {
            maxLines=4;ellipsize=android.text.TextUtils.TruncateAt.END
            accessibilityLiveRegion=android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener { showHardwareInfo() }
        }
        body.addView(LinearLayout(this).apply {
            gravity=android.view.Gravity.CENTER_VERTICAL
            addView(status,LinearLayout.LayoutParams(0,-2,1f))
            addView(ImageButton(this@AuraHardwareActivity).apply {
                setImageResource(com.raphael.handmouse.R.drawable.ic_info)
                contentDescription="전체 상태 및 복구 정보"
                setPadding(dp(12),dp(12),dp(12),dp(12))
                scaleType=ImageView.ScaleType.FIT_CENTER
                setOnClickListener { showHardwareInfo() }
            },LinearLayout.LayoutParams(dp(48),dp(48)))
        })
        infoTitle("Aura · 화면 모드","하드웨어 모드와 Android 출력 타이밍은 별개입니다. SBS는 기존 DeX 앱의 입체 렌더링을 의미하지 않습니다. 이동 중에는 모드 시험을 하지 마세요. 미확정 wide 시험을 떠나거나 시간이 끝나면 같은 연결에서 한 번만 2D 복구를 시도합니다.")
        label("정지 상태에서 시험 · OSD 복구 확인")
        route=Spinner(this).apply {
            adapter=ArrayAdapter(this@AuraHardwareActivity,android.R.layout.simple_spinner_dropdown_item,
                listOf("NCM (read / experimental write)","ECM (read only)"))
        }
        body.addView(route)
        experimental=CheckBox(this).apply { text="이번 화면에서만 실험 제어 허용 (OSD로 복구할 수 있을 때)"; isChecked=false
            setOnCheckedChangeListener { _,_ -> refreshButtons() } }
        body.addView(experimental)
        fun button(s:String,action:Action):Button=Button(this).apply {
            text=s; setOnClickListener { start(action) }; body.addView(this)
            if(action!=Action.KEEP && action!=Action.UNDO) { tag=action; buttons+=this }
        }
        button("현재 상태 읽기",Action.READ)
        button("2D / 복구",Action.FLAT)
        button("Ultrawide 시험",Action.WIDE)
        button("3D SBS 시험",Action.SBS)
        infoTitle("화면 상태","패널 duty는 발광 시간 비율이며 패널 밝기가 아닙니다. EDID는 조회만 합니다. Follow 복구에는 검증된 2D 및 Spatial Anchor 해제가 필요합니다.")
        button("추적 · Duty · EDID 읽기",Action.READ_DISPLAY_DETAIL)
        button("2D Follow 복구",Action.RESTORE_FOLLOW)
        button("Spatial Anchor 켜기 (2D 계열)",Action.ANCHOR_ON)
        button("Spatial Anchor 끄기",Action.ANCHOR_OFF)
        keep=Button(this).apply { text="화면 확인 / 유지"; setOnClickListener { start(Action.KEEP) }; minHeight=dp(48) }
        undo=Button(this).apply { text="2D 복구"; setOnClickListener { start(Action.UNDO) }; minHeight=dp(48) }
        trialCountdown=TextView(this)
        trialFooter=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(12),dp(8),dp(12),dp(8))
            addView(trialCountdown)
            addView(LinearLayout(this@AuraHardwareActivity).apply {
                addView(keep,LinearLayout.LayoutParams(0,-2,1f))
                addView(undo,LinearLayout.LayoutParams(0,-2,1f))
            })
            visibility=android.view.View.GONE
        }
        infoTitle("차광 · 광학 크기","Aura 실제 차광과 광학 화면 크기는 실험 기능이며 소프트웨어 FX와 독립입니다. 패널 밝기와 Sideview는 제어 명령 미확인 상태로 물리 OSD를 사용하세요.")
        button("차광 / 화면 크기 상태 읽기",Action.READ_OPTICS)
        button("차광 밝게 −",Action.FILM_CLEARER)
        button("차광 어둡게 +",Action.FILM_DARKER)
        button("안경 화면 크기 −",Action.SCREEN_SMALLER)
        button("안경 화면 크기 +",Action.SCREEN_LARGER)
        button("Ultrawide 재중심화 (눈으로 확인)",Action.RECENTER)
        infoTitle("펌웨어","안경 OSD의 Other에서 읽은 전체 버전을 기록합니다. TCP SW 버전과 별개입니다.")
        val firmware=EditText(this).apply {
            hint="16.1.04"; setSingleLine(true)
            setText(prefs.getString("osd",""))
        }
        body.addView(firmware)
        body.addView(Button(this).apply {
            text="OSD 버전 기록"
            setOnClickListener {
                val v=firmware.text.toString().trim()
                if(v.matches(Regex("[0-9]{1,4}(\\.[0-9]{1,8}){1,5}"))) {
                    prefs.edit().putString("osd",v).apply(); status.text="OSD (user reported): "+v
                } else status.text="숫자와 점으로 표시된 실제 OSD 버전만 입력하세요."
            }
        })
        body.addView(Button(this).apply {
            text="IMU 5초 측정 (안경을 정지 상태로 유지)"
            setOnClickListener { startImuMeasurement() }
        })
        body.addView(Button(this).apply {
            text="앱별 좌우 음향 지원 진단 (읽기 전용)"
            setOnClickListener {
                if(busy || pending!=null || imuClient!=null || !resumed)return@setOnClickListener
                val token=lifecycleEpoch
                isEnabled=false
                status.text="설치된 오디오 서비스 / 현재 재생 플레이어 확인 중"
                val started=HandMouseAccessibilityService.instance?.inspectZoneAudio { report ->
                    if(!isDestroyed) {
                        isEnabled=true
                        if(resumed && token==lifecycleEpoch) status.text=report?.let {
                            "오디오 조회: ${it.access}\n활성 플레이어 ${it.active} / UID 확인 ${it.identified} / 제어 객체 확인 ${it.proxies}"+
                            "\n현재 DeX 앱 UID 일치 ${it.matched}/${it.requested}"+
                            "\n패닝 메서드 선언: ${it.setterDeclared} / 복원값 getter 선언: ${it.getterDeclared}"+
                            "\n메서드 존재는 실제 제어 및 정확한 복원 증거가 아닙니다. 앱별 좌우 음향은 아직 비활성입니다. 원본 음향은 변경하지 않았습니다."
                        } ?: "오디오 진단 불가. Aura / DeX / Shizuku 연결과 권한을 확인하세요. 변경 없음."
                    }
                }==true
                if(!started) {
                    isEnabled=true
                    status.text="현재 오디오 진단을 시작할 수 없습니다. 기존 Shizuku 권한과 Aura 연결을 확인하세요."
                }
            }
        })
        body.addView(Button(this).apply {
            text="OSD에서 차광·크기 상태 확인 후 미확정 기록 지우기"
            setOnClickListener {
                if(busy || pending!=null || !resumed)return@setOnClickListener
                androidx.appcompat.app.AlertDialog.Builder(this@AuraHardwareActivity)
                    .setMessage("실제 OSD로 차광과 화면 크기를 확인했을 때만 기록을 지웁니다. 안경 설정은 변경하지 않습니다.")
                    .setNegativeButton(android.R.string.cancel,null)
                    .setPositiveButton(android.R.string.ok) { _,_ ->
                        if(!busy && pending==null && resumed) {
                            prefs.edit().remove("manualFilm").remove("manualScreen").commit()
                            status.text=manualNote()
                            refreshButtons()
                        }
                    }.show()
            }
        })
        body.addView(Button(this).apply {
            text="장애 진단 (개인 정보/영상 제외)"
            setOnClickListener { status.text=AuraDiagnostics.summary(this@AuraHardwareActivity) }
        })
        setContentView(LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            addView(ScrollView(this@AuraHardwareActivity).apply { addView(body) },LinearLayout.LayoutParams(-1,0,1f))
            addView(trialFooter)
            setOnApplyWindowInsetsListener { v,insets ->
                val safe=insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                v.setPadding(safe.left,safe.top,safe.right,safe.bottom)
                insets
            }
        })
        status.text=manualNote()
        refreshButtons()
    }
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    override fun onResume() { super.onResume(); resumed=true; refreshButtons() }
    override fun onPause() {
        resumed=false; lifecycleEpoch++
        stopImuMeasurement()
        handler.removeCallbacks(trialTick)
        if(!busy) {
            // Only a verified pending trial may continue to recover after this Activity leaves.
            // No new wide request, and never a recovery against a different USB generation.
            if(pending!=null) start(Action.UNDO,pauseRecovery=true)
            if(!busy) {
                if(pending!=null) status.text="Interrupted. "+manualNote()
                pending=null; releaseDisplay()
            }
        }
        super.onPause()
    }
    override fun onDestroy() {
        stopImuMeasurement()
        displays.unregisterDisplayListener(listener)
        handler.removeCallbacksAndMessages(null)
        if(!busy) releaseDisplay()
        super.onDestroy()
    }
    private fun manualNote():String=buildList {
        if(prefs.getBoolean("manual2d",false))
            add("이전 제어의 복구 여부 미확인: 안경 OSD에서 2D / Ultrawide 끄기, 필요하면 케이블 재연결. 이전 ID로 자동 복구하지 않습니다.")
        if(prefs.getBoolean("manualAnchor",false))
            add("Spatial Anchor 변경 여부 미확인: 안경 OSD에서 상태를 확인하세요.")
        if(prefs.getBoolean("manualFollow",false))
            add("2D Follow 복구 결과 미확인: 안경 OSD에서 확인하고 추적 모드 상태를 다시 읽으세요.")
        prefs.getString("manualFilm",null)?.let { add("전자 차광 변경 여부 미확인. OSD에서 상태를 확인하세요. "+it) }
        prefs.getString("manualScreen",null)?.let { add("화면 크기 변경 여부 미확인. OSD에서 상태를 확인하세요. "+it) }
        if(isEmpty()) add("읽기 전용으로 시작합니다. 실제 기기 검증 전 기능은 실험용입니다.")
    }.joinToString("\n")
    private fun showHardwareInfo() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Aura · 상태 / 복구")
            .setMessage(listOf(status.text.toString(),manualNote()).filter { it.isNotBlank() }.distinct().joinToString("\n\n"))
            .setPositiveButton(android.R.string.ok,null).show()
    }
    private fun hasRecoveryWarning()=listOf("manual2d","manualAnchor","manualFollow").any {
        prefs.getBoolean(it,false)
    } || prefs.contains("manualFilm") || prefs.contains("manualScreen")

    private fun releaseDisplay() {
        if(ownsDisplay) { ownsDisplay=false; AuraHardwareGate.displayBusy.set(false) }
    }
    private fun refreshButtons() {
        if(!::keep.isInitialized) return
        if(::recoveryWarning.isInitialized) recoveryWarning.visibility=
            if(hasRecoveryWarning()) android.view.View.VISIBLE else android.view.View.GONE
        buttons.forEach { b -> b.isEnabled=resumed && !busy && imuClient==null && pending==null &&
            ((b.tag as? Action)?.reading==true || experimental.isChecked) }
        route.isEnabled=!busy && imuClient==null && pending==null
        experimental.isEnabled=!busy && imuClient==null && pending==null
        val trial=pending
        val now=SystemClock.elapsedRealtime()
        val seconds=trial?.let { ((it.deadline-now).coerceAtLeast(0)+999)/1000 }
        keep.isEnabled=resumed && !busy && trial!=null && AuraDisplayPolicy.beforeDeadline(now,trial.deadline)
        undo.isEnabled=resumed && !busy && trial!=null
        trialFooter.visibility=if(trial!=null) android.view.View.VISIBLE else android.view.View.GONE
        trialCountdown.text=if(busy) "하드웨어 다시 확인 중…" else "안경 실제 화면 확인 · ${seconds ?: 0}초"
        handler.removeCallbacks(trialTick)
        if(resumed && trial!=null) handler.postDelayed(trialTick,250L)
    }
    @Suppress("DEPRECATION")
    private fun output():Output?=runCatching {
        val d=displays.displays.singleOrNull { d -> d.displayId!=Display.DEFAULT_DISPLAY && d.isValid &&
            (d.name.contains("Aura",true) || d.deviceProductInfo?.name?.contains("Aura",true)==true) }
            ?: return@runCatching null
        val m=d.mode
        val metrics=DisplayMetrics().also { d.getRealMetrics(it) }
        Output(Timing(d.displayId,m.modeId,m.physicalWidth,m.physicalHeight,m.refreshRate),
            metrics.widthPixels,metrics.heightPixels,displayGeneration.get(),d.state==Display.STATE_ON,
            d.supportedModes.joinToString { it.physicalWidth.toString()+"x"+it.physicalHeight+"@"+it.refreshRate })
    }.getOrNull()
    private fun matches(mode:Mode,o:Output?):Boolean =
        o!=null && o.on && AuraDisplayPolicy.physicalMatches(mode,o.timing.width,o.timing.height)
    private fun report(state:AuraDisplayPolicy.State,sw:String,generation:Long):String {
        val now=manager.refresh()
        val o=output()
        val imu=XrealImuClient.diagnostics(this)
        return "USB generation="+generation+" (current="+now.generation+")\nHardware="+state.mode+", anchor="+(state.anchor ?: "unknown")+
            "\nTCP SW="+sw+"; OSD (user reported)="+prefs.getString("osd","unknown")+
            "\nUVC VideoStreaming descriptor="+now.uvc+" (not proof of decoded frames)"+
            "\nIMU="+imu.phase+", valid sample rate="+(imu.hz?.let { "%.1f".format(it) } ?: "unknown")+" Hz"+
            "\nNative anchor is not host position tracking."+
            (o?.let { "\nDisplay events="+it.generation+"; Android mode="+it.timing.width+"x"+it.timing.height+"@"+it.timing.hz+
                "\nAndroid metrics="+it.logicalWidth+"x"+it.logicalHeight+"; supported="+it.supported+
                (if(it.timing.width==3840 && it.logicalWidth<3840)
                    "\nDeX logical width is capped: check MultiStar high resolutions and existing size reset trial."
                else "") } ?: "\nNo unique Aura display observed")
    }
    private fun stopImuMeasurement() {
        imuFinish?.let(handler::removeCallbacks);imuFinish=null
        imuClient?.stop();imuClient=null
    }

    private fun startImuMeasurement() {
        if(!resumed || busy || pending!=null || imuClient!=null)return
        val state=runCatching { manager.refresh() }.getOrNull()
        if(state==null || !state.attached || state.routes.count { it.address.kind==AuraLinkPolicy.Kind.NCM }!=1) {
            status.text="Aura NCM 연결이 확인되지 않았습니다.";return
        }
        val epoch=AuraHardwareGate.modeEpoch.get()
        val token=lifecycleEpoch
        val before=output()?.timing
        val start=System.nanoTime()
        val measure=com.raphael.handmouse.imu.AuraImuMeasurement(start)
        val client=XrealImuClient(this,{ measure.failure() }) { sample,local ->
            measure.sample(sample,local,System.nanoTime())
        }
        imuClient=client
        status.text="5초 IMU 측정 중 · 안경을 정지 상태로 두세요. 기존 IMU reader 공유."
        refreshButtons()
        val finish=Runnable {
            if(imuClient!==client)return@Runnable
            stopImuMeasurement()
            if(!resumed || token!=lifecycleEpoch)return@Runnable
            val same=runCatching { manager.refresh().generation==state.generation }.getOrDefault(false) &&
                AuraHardwareGate.modeEpoch.get()==epoch && output()?.timing==before
            if(!same) status.text="측정 중 연결 또는 출력 모드 변경: 결과 폐기."
            else {
                val r=measure.result(System.nanoTime())
                fun f(v:Double?)=v?.takeIf { it.isFinite() }?.let { String.format(java.util.Locale.ROOT,"%.3f",it) } ?: "unknown"
                status.text="IMU ${r.samples} samples / ${f(r.seconds)} s; failures=${r.failures}; discontinuity=${r.discontinuity}"+
                    "\nHost observed valid rate: ${f(r.rate)} Hz; device timestamp rate: ${f(r.deviceRate)} Hz"+
                    "\nDevice interval mean/max: ${f(r.gapMeanMs)} / ${f(r.gapMaxMs)} ms"+
                    "\nEstimated mapped-clock callback age mean/max: ${f(r.arrivalAgeMeanMs)} / ${f(r.arrivalAgeMaxMs)} ms"+
                    "\nNegative estimator ages: ${r.negativeAge}"+
                    "\nMean raw gyro X/Y/Z: ${r.gyroDegPerSec?.joinToString("/") { f(it) } ?: "unknown"} deg/s"+
                    "\nMean accel norm: ${f(r.accelerationNorm)} m/s²"+
                    "\nStationary bias lead only; no calibrated axis, absolute TCP latency, optical drift or motion-to-photon claim."
            }
            refreshButtons()
        }
        imuFinish=finish
        try {
            client.start()
            handler.postDelayed(finish,5000)
        } catch(_:Exception) {
            stopImuMeasurement()
            status.text="IMU measurement unavailable."
            refreshButtons()
        }
    }

    private fun start(action:Action,pauseRecovery:Boolean=false) {
        if((!resumed && !pauseRecovery) || busy || imuClient!=null) return
        if(pauseRecovery && (action!=Action.UNDO || pending==null || !ownsDisplay)) return
        val saved=pending
        if(saved!=null && action!=Action.KEEP && action!=Action.UNDO) return
        if(saved==null && (action==Action.KEEP || action==Action.UNDO)) return
        if(action==Action.KEEP && saved!=null && !AuraDisplayPolicy.beforeDeadline(SystemClock.elapsedRealtime(),saved.deadline)) {
            start(Action.UNDO); return
        }
        val writing=action.mode!=null || action.anchor!=null || action==Action.UNDO || action==Action.RESTORE_FOLLOW ||
            (action.optical && !action.reading)
        val kind=if(route.selectedItemPosition==0) AuraLinkPolicy.Kind.NCM else AuraLinkPolicy.Kind.ECM
        if(writing && (kind!=AuraLinkPolicy.Kind.NCM || !experimental.isChecked)) {
            status.text="NCM and explicit experimental permission required."; return
        }
        if(writing && !ownsDisplay) {
            if(HandMouseAccessibilityService.instance?.canStartAuraHardwareTrial()==false ||
                !AuraHardwareGate.displayBusy.compareAndSet(false,true)) { status.text="DeX operation busy."; return }
            ownsDisplay=true
        }
        if(!AuraHardwareGate.controlBusy.compareAndSet(false,true)) {
            status.text="Another hardware/camera control operation is active."
            if(saved==null || action==Action.UNDO) { pending=null; releaseDisplay(); refreshButtons() }
            return
        }
        val connection=runCatching { manager.refresh() }.getOrNull()
        if(connection==null || !connection.attached || saved!=null &&
            !AuraDisplayPolicy.sameTrial(connection.generation,saved.generation,AuraHardwareGate.modeEpoch.get(),saved.hardwareEpoch)) {
            AuraHardwareGate.controlBusy.set(false); pending=null; releaseDisplay()
            status.text="USB generation changed or Aura unavailable. "+manualNote(); refreshButtons(); return
        }
        busy=true; refreshButtons()
        AuraDiagnostics.hardware(this,action.name,connection.generation,action.mode,null,AuraDiagnostics.Outcome.REQUEST)
        status.text="Reading hardware state before "+action.name
        val token=lifecycleEpoch
        Thread({
            val result=try {
                AuraHardwareSession(manager,kind,{ pauseRecovery || resumed && lifecycleEpoch==token },connection.generation).use { session ->
                    execute(action,saved,session)
                }
            } catch(e:Exception) {
                AuraDiagnostics.hardware(this,action.name,connection.generation,action.mode,null,AuraDiagnostics.Outcome.UNVERIFIED)
                Result("UNVERIFIED: "+e.javaClass.simpleName+". No automatic retry. "+manualNote())
            } finally { AuraHardwareGate.controlBusy.set(false) }
            runOnUiThread {
                busy=false
                pending=if(!pauseRecovery && resumed && lifecycleEpoch==token && !isDestroyed) result.pending else null
                if(pending==null) releaseDisplay()
                if(!isDestroyed) {
                    status.text=if(pauseRecovery || lifecycleEpoch==token) result.message else "Interrupted. "+manualNote()
                    refreshButtons()
                }
            }
        },"AuraHardwareTrial").start()
    }
    private fun beginWrite(session:AuraHardwareSession,change:AuraDisplayPolicy.Change) {
        check(session.current())
        val key=if(change.command==com.raphael.handmouse.capture.AuraControlWire.Command.SPATIAL_ANCHOR_SET)
            "manualAnchor" else "manual2d"
        check(prefs.edit().putBoolean(key,true).commit()) { "Recovery note not saved" }
        AuraHardwareGate.modeEpoch.incrementAndGet()
        session.mutate(change)
    }
    private fun execute(action:Action,saved:Pending?,session:AuraHardwareSession):Result {
        val sw=session.version()
        val before=session.state()
        AuraDiagnostics.hardware(this,action.name,session.generation,action.mode,before.mode,AuraDiagnostics.Outcome.READBACK)
        val baseline=output()
        val summary=report(before,sw,session.generation)
        if(action==Action.READ) return Result(summary+"\n"+manualNote())
        if(action==Action.READ_DISPLAY_DETAIL) {
            val space=runCatching { session.readSpace() }.getOrNull()
            val duty=runCatching { session.readDuty() }.getOrNull()
            val edid=runCatching { session.readEdidIndex() }.getOrNull()
            val again=runCatching { session.state() }.getOrNull()
            val actual=output()
            val stable=session.current() && again?.mode==before.mode && actual?.timing==baseline?.timing &&
                matches(before.mode,actual)
            if(stable && before.mode==Mode.FLAT && space==AuraDisplayPolicy.Space.FOLLOW &&
                again?.anchor==false && session.readSpace()==space)
                prefs.edit().putBoolean("manualFollow",false).commit()
            return Result(summary+"\nSpace="+(if(stable) space ?: "unknown" else "unverified")+
                "\nPanel duty="+(if(stable && duty!=null) "$duty%" else "unknown")+
                " (not brightness)\nEDID index="+(if(stable) edid ?: "unknown" else "unknown")+
                " (read only)\n"+manualNote())
        }
        if(action==Action.RESTORE_FOLLOW) {
            val space=session.readSpace()
            if(!AuraDisplayPolicy.canRestoreFollow(before,space,matches(Mode.FLAT,baseline)))
                return Result("Follow recovery requires verified 2D, anchor off and actual Hover readback. No write.\n"+summary)
            val confirmed=session.state()
            check(session.current() && confirmed==before && output()?.timing==baseline?.timing &&
                session.readSpace()==space)
            check(prefs.edit().putBoolean("manualFollow",true).commit())
            AuraHardwareGate.modeEpoch.incrementAndGet()
            session.restoreFollow()
            // Upstream observed a blank output when another mode request followed too soon.
            // Keep the same display mutation gate for a conservative five-second settling window.
            Thread.sleep(5000)
            val first=session.state()
            val firstOutput=output()
            val firstSpace=session.readSpace()
            Thread.sleep(300)
            val second=session.state()
            val secondOutput=output()
            val ok=session.current() && first.mode==Mode.FLAT && second.mode==Mode.FLAT &&
                first.anchor==false && second.anchor==false &&
                firstSpace==AuraDisplayPolicy.Space.FOLLOW && session.readSpace()==firstSpace &&
                matches(Mode.FLAT,firstOutput) && matches(Mode.FLAT,secondOutput) &&
                firstOutput?.timing==secondOutput?.timing
            if(ok) prefs.edit().putBoolean("manualFollow",false).commit()
            AuraDiagnostics.hardware(this,action.name,session.generation,Mode.FLAT,second.mode,
                if(ok) AuraDiagnostics.Outcome.VERIFIED else AuraDiagnostics.Outcome.UNVERIFIED)
            return Result(if(ok) "2D Follow readback verified. Confirm the picture and tracking in the glasses."
                else "Follow recovery unverified. No retry. "+manualNote())
        }
        if(action.optical) return executeOptical(action,session,before,baseline,summary)
        if(action==Action.KEEP) {
            check(saved!=null && saved.generation==session.generation && before.mode==saved.mode &&
                matches(saved.mode,baseline) && baseline?.timing==saved.timing)
            // A pre-deadline click is not sufficient when TCP readback completed late.
            if(!AuraDisplayPolicy.beforeDeadline(SystemClock.elapsedRealtime(),saved.deadline)) {
                AuraDiagnostics.hardware(this,action.name,session.generation,saved.mode,before.mode,AuraDiagnostics.Outcome.EXPIRED)
                return Result("Keep expired during readback; same-generation 2D recovery will be attempted.",saved)
            }
            check(session.current())
            check(prefs.edit().putBoolean("manual2d",false).commit()) { "Confirmation journal not saved" }
            AuraDiagnostics.hardware(this,action.name,session.generation,saved.mode,before.mode,AuraDiagnostics.Outcome.CONFIRMED)
            return Result("User confirmed optical picture; fresh hardware/timing readback matched.\n"+summary)
        }
        if(action.anchor!=null) {
            val change=AuraDisplayPolicy.anchorChange(before,action.anchor)
                ?: return Result("No safe anchor change (unknown, unchanged or SBS).\n"+summary)
            beginWrite(session,change)
            val after=session.state()
            val verified=after.anchor==action.anchor && after.mode==before.mode
            if(verified) prefs.edit().putBoolean("manualAnchor",false).apply()
            return Result((if(verified) "Anchor readback matched; optical 6DoF not measured." else "Anchor unverified. "+manualNote())+
                "\n"+report(after,sw,session.generation))
        }
        val requested=action.mode ?: Mode.FLAT
        if(requested!=Mode.FLAT && before.mode!=requested &&
            !AuraDisplayPolicy.canEnterWide(before,requested,matches(Mode.FLAT,baseline),
                prefs.getBoolean("manual2d",false) || prefs.getBoolean("manualFollow",false)))
            return Result("Wide mode trial requires verified 2D, Spatial Anchor off, and no unresolved recovery.\n"+summary+"\n"+manualNote())
        if(requested==Mode.FLAT && before.mode==Mode.ULTRAWIDE && before.anchor!=false)
            return Result("Turn Spatial Anchor off and verify it before leaving Ultrawide. No write.\n"+summary+"\n"+manualNote())
        if(requested==Mode.SBS && before.mode==Mode.FLAT) {
            // Do not issue SBS immediately after Ultrawide left its own hover mode enabled.
            // A missing getter is not proof of Follow; stay conservative.
            if(session.readSpace()!=AuraDisplayPolicy.Space.FOLLOW)
                return Result("SBS requires verified Follow in 2D. Use explicit Follow recovery if Hover is reported.\n"+summary)
        }
        val change=if(action==Action.UNDO) {
            check(saved!=null)
            if(before.mode==Mode.FLAT && matches(Mode.FLAT,baseline)) {
                prefs.edit().putBoolean("manual2d",false).apply()
                return Result("Already 2D; no write.\n"+summary)
            }
            AuraDisplayPolicy.recovery(session.generation,saved.generation,before.mode,saved.mode)
        } else AuraDisplayPolicy.change(before.mode,requested)
        if(change==null) {
            if(requested==Mode.FLAT && before.mode==Mode.FLAT && matches(Mode.FLAT,baseline))
                prefs.edit().putBoolean("manual2d",false).apply()
            return Result("No mode write: unchanged/unknown or return to 2D first.\n"+summary+"\n"+manualNote())
        }
        beginWrite(session,change)
        val verified=waitForMode(session,requested)
        if(verified!=null) {
            val (state,actual)=verified
            AuraDiagnostics.hardware(this,action.name,session.generation,requested,state.mode,AuraDiagnostics.Outcome.VERIFIED)
            val detail=report(state,sw,session.generation)
            if(requested==Mode.FLAT) {
                prefs.edit().putBoolean("manual2d",false).apply()
                return Result("2D readback and Android timing matched. Optical confirmation still required.\n"+detail)
            }
            val trial=Pending(session.generation,requested,actual.timing,SystemClock.elapsedRealtime()+15_000,
                AuraHardwareGate.modeEpoch.get())
            return Result("Wide mode readback and stable Android timing matched. Confirm the visible picture within 15 seconds. "+
                "If no confirmation, one same-USB-generation 2D recovery is attempted.\n"+detail,trial)
        }
        val current=session.state()
        val recovery=AuraDisplayPolicy.recovery(session.generation,session.generation,current.mode,requested)
        if(recovery!=null) {
            beginWrite(session,recovery)
            if(waitForMode(session,Mode.FLAT)!=null) {
                prefs.edit().putBoolean("manual2d",false).apply()
                return Result("Wide timing never verified; one 2D recovery matched. No retry.")
            }
        }
        val finalState=session.state()
        if(finalState.mode==Mode.FLAT && matches(Mode.FLAT,output())) {
            prefs.edit().putBoolean("manual2d",false).apply()
            return Result("Wide mode not applied or dropped to 2D. No retry.")
        }
        AuraDiagnostics.hardware(this,action.name,session.generation,requested,finalState.mode,AuraDiagnostics.Outcome.UNVERIFIED)
        return Result("Mode/timing unverified. "+manualNote())
    }
    private fun executeOptical(action:Action,session:AuraHardwareSession,before:AuraDisplayPolicy.State,
                               baseline:Output?,summary:String):Result {
        if(action==Action.READ_OPTICS) {
            val film=runCatching { session.readFilm() }.getOrNull()
            val size=runCatching { session.readSize() }.getOrNull()
            check(session.current())
            return Result(summary+"\nFilm: "+(film?.let { "${it.current} / ${it.count-1}" } ?: "unknown")+
                "\nOptical size: "+(size?.let { "${it.current} [${it.min} – ${it.max}]" } ?: "unknown")+
                "\n"+manualNote())
        }
        if(before.mode==Mode.UNKNOWN || !matches(before.mode,baseline))
            return Result("Verified current hardware mode/timing required. No write.\n"+summary)
        // Never overwrite an unresolved optical recovery note with another speculative write.
        if((action==Action.FILM_CLEARER || action==Action.FILM_DARKER) && prefs.contains("manualFilm") ||
            (action==Action.SCREEN_SMALLER || action==Action.SCREEN_LARGER) && prefs.contains("manualScreen"))
            return Result("Previous optical change unverified. Confirm the physical OSD and clear the recovery note first.\n"+manualNote())
        fun stillSameMode():Boolean {
            val now=session.state()
            val actual=output()
            return session.current() && now.mode==before.mode && matches(before.mode,actual) &&
                actual?.timing==baseline?.timing
        }
        fun outcome(ok:Boolean) {
            AuraDiagnostics.hardware(this,action.name,session.generation,before.mode,before.mode,
                if(ok) AuraDiagnostics.Outcome.VERIFIED else AuraDiagnostics.Outcome.UNVERIFIED)
        }
        return when(action) {
            Action.FILM_CLEARER,Action.FILM_DARKER -> {
                val old=session.readFilm() ?: return Result("Film count/level unknown. No write.\n"+summary)
                val next=AuraOpticalPolicy.next(old,if(action==Action.FILM_CLEARER) -1 else 1)
                    ?: return Result("Film already at reported limit: ${old.current}")
                check(stillSameMode())
                check(prefs.edit().putString("manualFilm","Previous level ${old.current} of ${old.count}").commit())
                session.setFilm(next)
                val after=session.readFilm()
                val ok=after!=null && after.count==old.count && after.current==next && stillSameMode()
                if(ok) prefs.edit().remove("manualFilm").apply()
                outcome(ok)
                Result(if(ok) "Film readback: $next / ${old.count-1}. Check actual transmittance."
                    else "Film readback unverified. No retry. "+manualNote())
            }
            Action.SCREEN_SMALLER,Action.SCREEN_LARGER -> {
                val old=session.readSize() ?: return Result("Screen size/range unknown. No write.\n"+summary)
                val next=AuraOpticalPolicy.next(old,if(action==Action.SCREEN_SMALLER) -1 else 1)
                    ?: return Result("Screen already at reported limit: ${old.current}")
                check(stillSameMode())
                check(prefs.edit().putString("manualScreen","Previous size ${old.current} in ${before.mode}").commit())
                AuraHardwareGate.modeEpoch.incrementAndGet()
                session.setSize(next)
                val after=session.readSize()
                val ok=after!=null && AuraOpticalPolicy.matches(old,after,next) && stillSameMode()
                if(ok) prefs.edit().remove("manualScreen").apply()
                outcome(ok)
                Result(if(ok) "Optical size readback: ${after?.current}. Check visible size."
                    else "Screen size readback unverified. No retry. "+manualNote())
            }
            Action.RECENTER -> {
                if(before.mode!=Mode.ULTRAWIDE) return Result("Native recenter is limited to verified Ultrawide.")
                check(stillSameMode())
                session.recenter()
                check(stillSameMode())
                // Acknowledgement is not a measured pose or optical recenter result.
                Result("Recenter acknowledged; actual optical position is not measured. Confirm in the glasses.")
            }
            else -> error("Not an optical action")
        }
    }

    private fun waitForMode(session:AuraHardwareSession,mode:Mode):Pair<AuraDisplayPolicy.State,Output>? {
        val end=SystemClock.elapsedRealtime()+8_000
        while(session.current() && AuraDisplayPolicy.beforeDeadline(SystemClock.elapsedRealtime(),end)) {
            val state=session.state()
            val actual=output()
            if(state.mode==mode && matches(mode,actual) && actual!=null &&
                AuraDisplayPolicy.beforeDeadline(SystemClock.elapsedRealtime(),end)) {
                Thread.sleep(300)
                if(!session.current() || !AuraDisplayPolicy.beforeDeadline(SystemClock.elapsedRealtime(),end)) return null
                val secondState=session.state()
                val second=output()
                if(session.current() && second!=null && AuraDisplayPolicy.verifiedMode(mode,state.mode,secondState.mode,
                    matches(mode,actual),matches(mode,second),second.timing==actual.timing,
                    SystemClock.elapsedRealtime(),end)) return secondState to second
            }
            Thread.sleep(200)
        }
        return null
    }
}
