package com.raphael.handmouse.remote

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log

/** One explicit field trial at a time. A logical-size change can change DisplaySelection bounds;
 * use physical session identity rather than those bounds for the trial. Never apply/restore to a
 * reconnected/new display. Process death or loss of Shizuku may prevent rollback: retain recovery
 * instructions, not an automatic mutation for a future session. */
internal class DexDisplayTuner(context:Context,
    private val target:()->Target?,private val bridge:()->RemoteShellBridge,
    private val otherBusy:()->Boolean,private val modeInfo:()->String,
    private val onChanged:()->Unit,
) {
    data class Target(val id:Int,val usbDeviceId:Int,val name:String)
    private data class Trial(val target:Target,val preset:DexDisplayOverrides.Preset,
                             val before:DexDisplayOverrides.Snapshot)
    private val prefs=context.getSharedPreferences("dex_display_trial_recovery",Context.MODE_PRIVATE)
    private val handler=Handler(Looper.getMainLooper())
    private var generation=0
    private var trial:Trial?=null
    private var pending=false
    private var confirming=false
    private var expired=false
    private val timeout=object: Runnable {
        override fun run() {
            if(!confirming) return
            expired=true
            if(otherBusy()) {
                publish("확인 시간 종료 · 진행 중인 입력이 끝나면 이전 값 복원")
                handler.postDelayed(this,500L)
            } else undo()
        }
    }
    val busy get()=pending || confirming
    private fun publish(message:String) {
        val note=prefs.getString("manual",null)
        DexTuneUiState.publish(DexTuneUiState.State(message+(note?.let {"\n$it"} ?: ""),
            pending || (confirming && expired),confirming && !expired,trial!=null && !pending && !expired))
        Log.i("DexDisplayTune",message)
    }
    private fun matches(t:Target)=target()==t
    private fun recovery(t:Trial):String {
        val args=DexDisplayOverrides.command(t.target.id,t.preset,t.before)
        return "복구 명령 (현재 Aura ID 확인 후 마지막 ID 교체): adb shell "+args.drop(1).dropLast(1).joinToString(" ","wm ")+" <Aura ID>"
    }
    private fun retain(t:Trial) = prefs.edit().putString("manual",recovery(t)).commit()
    private fun forget() { trial=null; prefs.edit().remove("manual").apply() }
    private fun ready():Target? {
        if(busy || otherBusy()) { publish("다른 시험/창 제어 진행 중"); return null }
        val t=target()
        if(t==null || t.id<=0) { publish("Aura 직결 DeX 확인 불가"); return null }
        if(!bridge().permissionGranted) { publish(bridge().permissionHint()); return null }
        return t
    }
    private fun fail(message:String) {
        generation++; pending=false; confirming=false; expired=false; handler.removeCallbacks(timeout)
        publish(message)
        onChanged()
    }
    private fun exec(t:Target,args:Array<String>,next:(Int,String)->Unit) {
        if(!matches(t) || !bridge().permissionGranted) { fail("연결/권한 변경 · 자동 복원 중단"); return }
        val g=++generation
        handler.postDelayed({
            if(g==generation && pending) fail("셸 응답 시간 초과 · 적용/복원 미확인, 이전 값 안내 확인")
        },20_000L)
        bridge().runCommand(args) { code,out ->
            if(g!=generation) return@runCommand
            generation++
            if(!matches(t)) { fail("DeX 연결 변경 · 새 ID에는 명령하지 않음"); return@runCommand }
            try { next(code,out) } catch(e:Exception) {
                Log.e("DexDisplayTune","Trial callback error",e); fail("시험 오류 · 적용/복원 미확인")
            }
        }
    }
    private fun read(t:Target,next:(DexDisplayOverrides.Snapshot?)->Unit) =
        exec(t,DexDisplayOverrides.query(t.id)) { code,out ->
            next(if(code==0) DexDisplayOverrides.parse(out) else null)
        }
    fun inspect() {
        val t=ready() ?: return
        pending=true; publish("현재 해상도/DPI 조회 중")
        read(t) { s ->
            pending=false
            publish(if(s==null) "wm 상태를 정확히 읽지 못함" else modeInfo()+"\n"+s.description())
            onChanged()
        }
    }
    fun start(p:DexDisplayOverrides.Preset) {
        val t=ready() ?: return
        pending=true; publish("변경 전 override 저장 중")
        read(t) { before ->
            if(before==null) { fail("이전 override 확인 불가 · 변경하지 않음"); return@read }
            if(DexDisplayOverrides.matches(p,before)) { pending=false; publish("이미 해당 설정: "+before.description()); return@read }
            val a=Trial(t,p,before)
            if(!retain(a)) { fail("이전 값 저장 실패 · 변경하지 않음"); return@read }
            trial=a
            exec(t,DexDisplayOverrides.command(t.id,p)) { code,_ ->
                handler.postDelayed({
                    if(trial!=a || !pending) return@postDelayed
                    read(t) { actual ->
                        if(actual!=null && DexDisplayOverrides.matches(p,actual)) {
                            pending=false
                            if(code!=0) { publish("명령 오류이나 override 관측됨 · 원복 시도"); undo(); return@read }
                            confirming=true; expired=false
                            publish("15초 안에 유지 선택. 미확인 시 이전 값 복원.\n"+modeInfo()+"\n"+actual.description())
                            handler.removeCallbacks(timeout); handler.postDelayed(timeout,15_000L)
                            onChanged()
                        } else if(actual!=null && DexDisplayOverrides.sameField(p,before,actual)) {
                            forget(); fail("요청한 override 적용되지 않음 · 이전 값 유지")
                        } else fail("요청과 실제 값 불일치 · 추측 복원하지 않음")
                    }
                },600L)
            }
        }
    }
    fun keep() {
        if(!confirming || expired) return
        confirming=false; handler.removeCallbacks(timeout)
        publish("현재 override 유지 · 이전 값은 이 연결에서 원복 가능")
        onChanged()
    }
    fun undo() {
        val a=trial ?: run { publish("현재 연결에 복원할 시험 없음"); return }
        if(pending || otherBusy()) return
        handler.removeCallbacks(timeout); confirming=false; expired=false
        if(!matches(a.target) || !bridge().permissionGranted) {
            trial=null; fail("연결/권한 변경 · 이전 값 자동 복원 불가"); return
        }
        pending=true; publish("이전 override 확인 및 복원 중")
        read(a.target) { now ->
            if(now==null) { fail("복원 전 현재 값 확인 불가"); return@read }
            if(DexDisplayOverrides.sameField(a.preset,a.before,now)) {
                forget(); pending=false; publish("이전 값 유지 확인"); onChanged(); return@read
            }
            if(!DexDisplayOverrides.matches(a.preset,now)) {
                fail("다른 설정이 적용되어 자동 원복 중단"); return@read
            }
            exec(a.target,DexDisplayOverrides.command(a.target.id,a.preset,a.before)) { _,_ ->
                handler.postDelayed({
                    if(trial!=a || !pending) return@postDelayed
                    read(a.target) { result ->
                        if(result!=null && DexDisplayOverrides.sameField(a.preset,a.before,result)) {
                            forget(); pending=false; publish("이전 override 복원 확인\n"+result.description()); onChanged()
                        } else fail("이전 override 복원 미확인 · 복구 명령 확인")
                    }
                },600L)
            }
        }
    }
    fun detached() {
        if(trial==null && !busy) return
        trial=null
        fail("연결 종료 · 다른 디스플레이에 복원하지 않음")
    }
    fun showRecovery() {
        if(!busy && prefs.contains("manual")) publish("저장된 이전 값 안내")
    }
}
