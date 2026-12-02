package com.raphael.handmouse.remote

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.raphael.handmouse.service.HandMouseAccessibilityService

/** Handset-only settings. The preview is a drawing of rectangles, never a second XR scene. */
class FovZoneSettingsActivity : AppCompatActivity() {
    private lateinit var mode: Spinner
    private lateinit var width: EditText
    private lateinit var height: EditText
    private lateinit var overlap: EditText
    private lateinit var manual: CheckBox
    private lateinit var clipTop: CheckBox
    private lateinit var preview: View
    private lateinit var status: TextView
    private lateinit var estimate: TextView
    private lateinit var previewCount: Spinner
    private lateinit var applyButton: Button
    private lateinit var restoreButton: Button
    private lateinit var saveButton: Button
    private var lastCount: Int? = null
    private lateinit var tuneChoice: Spinner
    private lateinit var tuneStatus: TextView
    private lateinit var tuneRead: Button
    private lateinit var tuneTry: Button
    private lateinit var tuneKeep: Button
    private lateinit var tuneUndo: Button
    private val tuneListener:(DexTuneUiState.State)->Unit={ state ->
        if(::tuneStatus.isInitialized) {
            tuneStatus.text=state.message
            val free=!state.busy && !state.confirming && !FovZoneUiState.value.busy
            tuneRead.isEnabled=free
            tuneTry.isEnabled=free
            tuneChoice.isEnabled=free
            tuneKeep.isEnabled=state.confirming && !state.busy
            tuneUndo.isEnabled=state.canUndo && !state.busy && !FovZoneUiState.value.busy
            applyButton.isEnabled=free
            restoreButton.isEnabled=free
            refreshPreview()
        }
    }
    private val stateListener: (FovZoneUiState.State)->Unit = { state ->
        if (::status.isInitialized) {
            status.text = state.message
            val free = !state.busy && !DexTuneUiState.value.busy && !DexTuneUiState.value.confirming
            applyButton.isEnabled = free
            restoreButton.isEnabled = free
            tuneListener(DexTuneUiState.value)
            saveButton.isEnabled = !state.busy
            mode.isEnabled = !state.busy
            width.isEnabled = !state.busy
            height.isEnabled = !state.busy
            overlap.isEnabled = !state.busy
            manual.isEnabled = !state.busy
            clipTop.isEnabled = !state.busy
            val count = state.taskCount
            if (count != null && count != lastCount && count in 1..8) previewCount.setSelection(count-1)
            lastCount = count
            refreshPreview()
        }
    }
    private val labels = listOf("가운데 비우기", "상단 + 가운데 비우기", "상단 + 가운데 + 하단 비우기")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val v = FovZonePrefs.read(this)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16*resources.displayMetrics.density).toInt()
            setPadding(pad,pad,pad,pad)
        }
        body.addView(TextView(this).apply { textSize = 23f; text = "DeX FOV Zones" })
        body.addView(TextView(this).apply {
            text = "리모트 버튼 안내\n에어: 탭 켜기/끄기 · 길게 리센터\n뒤로: 탭 뒤로 · 길게 홈\n창 크기: 탭 전체 크기/복원 · 길게 재정렬\n⋯ 메뉴: FOV 설정 · 닫기(길게)\n모서리 화살표: 휴대폰 터치패드 크기 변경"
        })
        body.addView(TextView(this).apply {
            text = "실제 DeX 창 배치 · 창 선택 후 최대화 버튼 길게 눌러 재정렬. ⋯ 메뉴: 설정. " +
                "배경은 DeX에서 직접 검은색으로 설정하고 Black Lift/디밍은 필요에 따라 끄세요. " +
                "가로형 창 우선. 좌우는 중앙 높이와 독립적으로 균등 분할하며, 최소 크기에 맞지 않으면 실행하지 않습니다."
        })
        mode = Spinner(this).apply {
            adapter = ArrayAdapter(this@FovZoneSettingsActivity, android.R.layout.simple_spinner_dropdown_item, labels)
            setSelection(v.mode.ordinal)
        }
        body.addView(mode)
        fun number(label: String, min: Int, max: Int, value: Int): EditText {
            body.addView(TextView(this).apply { text = label })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val field = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(value.toString()); setSingleLine() }
            val bar = SeekBar(this).apply { this.max = max-min; progress = value-min }
            var updating = false
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar, p: Int, fromUser: Boolean) {
                    if (!fromUser || updating) return
                    updating = true; field.setText((p+min).toString()); updating = false; refreshPreview()
                }
                override fun onStartTrackingTouch(b: SeekBar) = Unit
                override fun onStopTrackingTouch(b: SeekBar) = Unit
            })
            field.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (updating) return
                    val n = s?.toString()?.toIntOrNull()
                    if (n != null && n in min..max) {
                        field.error = null; updating = true; bar.progress = n-min; updating = false
                    } else field.error = "$min~$max"
                    refreshPreview()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
            row.addView(bar,LinearLayout.LayoutParams(0,-2,1f))
            row.addView(field,LinearLayout.LayoutParams((76*resources.displayMetrics.density).toInt(),-2))
            body.addView(row)
            return field
        }
        width = number("중앙 너비 (%)",20,65,v.centerWidth)
        height = number("가운데 행 높이 (%)",25,75,v.centerHeight)
        overlap = number("상단바 최대 겹침 (실제 DeX px)",0,120,v.overlapPx)
        manual = CheckBox(this).apply {
            text = "상단바 프레임을 못 읽으면 수동 겹침값 사용 (콘텐츠 가림 가능)"
            isChecked = v.manualOverlap
        }
        body.addView(manual)
        clipTop = CheckBox(this).apply {
            text = "최상단 캡션을 화면 밖으로 밀기 (실험, 최대화에도 적용)"
            isChecked = v.clipTopCaption
            setOnCheckedChangeListener { _,_ -> refreshPreview() }
        }
        body.addView(clipTop)
        body.addView(TextView(this).apply { text = "실측 캡션만 화면 위로 이동. DeX가 제한하면 정상 배치 유지 또는 원복합니다. 노출 캡션 가리기는 디밍 설정에서 선택하세요." })
        body.addView(TextView(this).apply { text = "미리보기 창 수 (실제 적용은 현재 DeX 창 수 기준)" })
        previewCount = Spinner(this).apply {
            adapter = ArrayAdapter(this@FovZoneSettingsActivity,android.R.layout.simple_spinner_dropdown_item,
                (1..8).map { "$it 창" })
            setSelection(3)
        }
        body.addView(previewCount)
        preview = object : View(this) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas: Canvas) {
                val cfg = config() ?: return
                canvas.drawColor(Color.BLACK)
                val state = FovZoneUiState.value
                val work = state.work ?: DexTasks.Bounds(0,0,1920,1024)
                val layout = FovZones.layout(work,cfg,previewCount.selectedItemPosition+1,state.minimum)
                val clear = FovZones.clearArea(work,cfg)
                val scale = minOf(this.width.toFloat()/work.width,this.height.toFloat()/work.height)
                canvas.save()
                canvas.translate((this.width-work.width*scale)/2,(this.height-work.height*scale)/2)
                canvas.translate(-work.left*scale,-work.top*scale)
                val sx = scale
                val sy = scale
                for (slot in layout.slots) {
                    val b = slot.content
                    p.color = Color.rgb(42,76,105)
                    canvas.drawRect(b.left*sx+2,b.top*sy+2,b.right*sx-2,b.bottom*sy-2,p)
                    val above = layout.slots.any { it.column==slot.column && it.content.bottom==b.top &&
                        it.content.left==b.left && it.content.right==b.right }
                    val estimatedCaption = (60f*state.minimum.height/456).toInt().coerceIn(12,120)
                    val hidden = if (above || (cfg.clipTopCaption && work.top==0 && b.top==0))
                        minOf(cfg.overlapPx,estimatedCaption) else 0
                    p.color = Color.rgb(112,144,167)
                    val exposed = estimatedCaption-hidden
                    if (exposed>0) canvas.drawRect(b.left*sx+2,b.top*sy+2,b.right*sx-2,
                        minOf(b.bottom,b.top+exposed)*sy,p)
                    p.color = Color.WHITE; p.textAlign = Paint.Align.CENTER; p.textSize = 12*resources.displayMetrics.scaledDensity
                    canvas.drawText(slot.cell,(b.left+b.right)*sx/2,(b.top+b.bottom)*sy/2,p)
                }
                p.color = Color.rgb(105,204,164); p.style = Paint.Style.STROKE; p.strokeWidth = 2f
                canvas.drawRect(clear.left*sx+1,clear.top*sy+1,clear.right*sx-1,clear.bottom*sy-1,p)
                p.style = Paint.Style.FILL
                canvas.restore()
            }
        }
        body.addView(preview,LinearLayout.LayoutParams(-1,(190*resources.displayMetrics.density).toInt()))
        estimate = TextView(this)
        body.addView(estimate)
        status = TextView(this)
        body.addView(status)
        val selectionListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { refreshPreview() }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        mode.onItemSelectedListener = selectionListener
        previewCount.onItemSelectedListener = selectionListener
        applyButton = Button(this).apply {
            text = "저장 및 재정렬"
            setOnClickListener {
                val cfg = config()
                if (cfg == null) { status.text = "숫자 범위를 확인하세요."; return@setOnClickListener }
                FovZonePrefs.save(this@FovZoneSettingsActivity,cfg)
                val service = HandMouseAccessibilityService.instance
                if (service == null) FovZoneUiState.update { it.copy(message="적용 실패: 접근성 서비스 필요",busy=false) }
                else service.requestFovZones(false)
            }
        }
        body.addView(applyButton)
        restoreButton = Button(this).apply {
            text = "현재 연결에서 원래 창 위치 복원"
            setOnClickListener {
                val service = HandMouseAccessibilityService.instance
                if (service == null) FovZoneUiState.update { it.copy(message="복원 실패: 접근성 서비스 필요",busy=false) }
                else service.requestFovZones(true)
            }
        }
        body.addView(restoreButton)
        saveButton = Button(this).apply {
            text = "저장만 하고 닫기"
            setOnClickListener {
                val cfg = config()
                if (cfg == null) status.text = "숫자 범위를 확인하세요."
                else { FovZonePrefs.save(this@FovZoneSettingsActivity,cfg); finish() }
            }
        }
        body.addView(saveButton)
        body.addView(TextView(this).apply { textSize=20f; text="DeX 해상도 / DPI 최적화 (실험)" })
        body.addView(TextView(this).apply {
            text="Aura 직결 외부 화면만. 한 번에 하나의 override를 시험합니다. 1200p는 논리 해상도이며 실제 출력 모드와 다릅니다. 연결/프로세스/권한이 사라지면 자동 원복을 보장할 수 없습니다."
        })
        tuneChoice=Spinner(this).apply {
            adapter=ArrayAdapter(this@FovZoneSettingsActivity,android.R.layout.simple_spinner_dropdown_item,
                DexDisplayOverrides.Preset.values().map { it.label })
        }
        body.addView(tuneChoice)
        fun tuneButton(label:String,action:(HandMouseAccessibilityService)->Unit):Button=Button(this).apply {
            text=label
            setOnClickListener {
                val svc=HandMouseAccessibilityService.instance
                if(svc==null) tuneStatus.text="접근성 서비스 연결 필요"
                else action(svc)
            }
        }
        tuneRead=tuneButton("현재 출력 및 override 조회") { it.requestDexTune(null) }
        tuneTry=tuneButton("선택한 프리셋 15초 시험") {
            val p=DexDisplayOverrides.Preset.values()[tuneChoice.selectedItemPosition]
            it.requestDexTune(p)
        }
        tuneKeep=tuneButton("변경 유지") { it.keepDexTune() }
        tuneUndo=tuneButton("이전 override 복원") { it.undoDexTune() }
        for(b in listOf(tuneRead,tuneTry,tuneKeep,tuneUndo)) body.addView(b)
        tuneStatus=TextView(this)
        body.addView(tuneStatus)
        setContentView(ScrollView(this).apply { addView(body) })
        refreshPreview()
    }

    override fun onStart() {
        super.onStart()
        FovZoneUiState.observe(stateListener)
        DexTuneUiState.observe(tuneListener)
        HandMouseAccessibilityService.instance?.showDexTuneRecovery()
    }
    override fun onStop() {
        DexTuneUiState.remove(tuneListener)
        FovZoneUiState.remove(stateListener)
        super.onStop()
    }

    private fun config(): FovZones.Config? {
        if (!::width.isInitialized || !::height.isInitialized || !::overlap.isInitialized || !::manual.isInitialized || !::clipTop.isInitialized) return null
        return FovZones.Config(
            FovZones.Mode.values().getOrNull(mode.selectedItemPosition) ?: return null,
            width.text.toString().toIntOrNull() ?: return null,
            height.text.toString().toIntOrNull() ?: return null,
            overlap.text.toString().toIntOrNull() ?: return null,manual.isChecked,clipTop.isChecked,
        ).takeIf { it.valid() }
    }
    private fun refreshPreview() {
        if (!::preview.isInitialized || !::estimate.isInitialized || !::previewCount.isInitialized) return
        preview.invalidate()
        val cfg = config() ?: run { estimate.text = "숫자 범위를 확인하세요."; return }
        val state = FovZoneUiState.value
        val work = state.work ?: DexTasks.Bounds(0,0,1920,1024)
        val layout = FovZones.layout(work,cfg,previewCount.selectedItemPosition+1,state.minimum)
        val lines = layout.slots.map { s ->
            val b = s.content
            val ratio = String.format(java.util.Locale.US,"%.2f",s.ratio)
            val above = layout.slots.any { it.column == s.column && it.content.bottom == b.top }
            val potential = if (above || (cfg.clipTopCaption && work.top==0 && b.top==0))
                minOf(cfg.overlapPx,b.height/3) else 0
            val extra = if (potential > 0) " · 겹침 적용 시 요청 높이 최대 ${b.height+potential}px" else ""
            "${s.cell}: ${b.width}×${b.height}px · $ratio:1" +
                (if (s.landscape) " 가로형" else " 세로형") + extra
        }
        val actualCount = state.taskCount?.let { " · 마지막 조회 $it 창" }.orEmpty()
        val base = "${if (state.work == null) "참고" else "DeX"} ${work.width}×${work.height}px · 최소 계획 ${state.minimum.width}×${state.minimum.height}px\n" +
            "가능 창 수 ${layout.capacity}$actualCount (폭 하한은 보수적 기준)\n" +
            "슬롯 비율 기준; 캡션 그림은 겹침/화면 밖 이동 성공을 가정한 예상이며 실측 아님.\n"
        estimate.text = base + if (layout.feasible) lines.joinToString("\n") else layout.failure()
    }
}
