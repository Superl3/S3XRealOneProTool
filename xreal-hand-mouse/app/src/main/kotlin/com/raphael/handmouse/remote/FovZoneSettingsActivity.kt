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
    private lateinit var preview: View
    private lateinit var status: TextView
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
            text = "실제 DeX 창 배치 · 창 선택 후 최대화 버튼 길게 눌러 재정렬. 리센터 길게: 설정. " +
                "배경은 DeX에서 직접 검은색으로 설정하고 Black Lift/디밍은 필요에 따라 끄세요. " +
                "현재 보이는 앱 창을 작업 ID 순서로 좌/우에 배치하며, 중앙 허용 셀은 7~8번째 창에 사용합니다."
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
        preview = object : View(this) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas: Canvas) {
                val cfg = config() ?: return
                canvas.drawColor(Color.BLACK)
                val work = DexTasks.Bounds(0,0,1920,1080)
                val clear = FovZones.clearArea(work,cfg)
                val sx = this.width.toFloat()/1920
                val sy = this.height.toFloat()/1080
                for (slot in FovZones.slots(work,cfg,cfg.capacity)) {
                    val b = slot.content
                    p.color = Color.rgb(42,76,105)
                    canvas.drawRect(b.left*sx+2,b.top*sy+2,b.right*sx-2,b.bottom*sy-2,p)
                    p.color = Color.rgb(112,144,167)
                    canvas.drawRect(b.left*sx+2,b.top*sy+2,b.right*sx-2,minOf(b.bottom,b.top+60)*sy,p)
                    p.color = Color.WHITE; p.textAlign = Paint.Align.CENTER; p.textSize = 12*resources.displayMetrics.scaledDensity
                    canvas.drawText(slot.cell,(b.left+b.right)*sx/2,(b.top+b.bottom)*sy/2,p)
                }
                p.color = Color.rgb(105,204,164); p.style = Paint.Style.STROKE; p.strokeWidth = 2f
                canvas.drawRect(clear.left*sx+1,clear.top*sy+1,clear.right*sx-1,clear.bottom*sy-1,p)
                p.style = Paint.Style.FILL
            }
        }
        body.addView(preview,LinearLayout.LayoutParams(-1,(190*resources.displayMetrics.density).toInt()))
        status = TextView(this).apply { text = "미리보기는 1920×1080 / 최대 창 수 기준. 실제 작업 영역과 최소 크기는 실행 시 검사." }
        body.addView(status)
        mode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { refreshPreview() }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        body.addView(Button(this).apply {
            text = "저장 및 재정렬"
            setOnClickListener {
                val cfg = config()
                if (cfg == null) { status.text = "숫자 범위를 확인하세요."; return@setOnClickListener }
                FovZonePrefs.save(this@FovZoneSettingsActivity,cfg)
                val started = HandMouseAccessibilityService.instance?.requestFovZones(false) == true
                if (started) finish() else status.text = "저장됨. Aura/DeX/접근성/Shizuku 확인 후 최대화 버튼을 길게 누르세요."
            }
        })
        body.addView(Button(this).apply {
            text = "현재 연결에서 원래 창 위치 복원"
            setOnClickListener {
                if (HandMouseAccessibilityService.instance?.requestFovZones(true) == true) finish()
                else status.text = "활성 DeX 연결 및 권한이 필요합니다."
            }
        })
        body.addView(Button(this).apply {
            text = "저장만 하고 닫기"
            setOnClickListener {
                val cfg = config()
                if (cfg == null) status.text = "숫자 범위를 확인하세요."
                else { FovZonePrefs.save(this@FovZoneSettingsActivity,cfg); finish() }
            }
        })
        setContentView(ScrollView(this).apply { addView(body) })
    }
    private fun config(): FovZones.Config? {
        if (!::width.isInitialized || !::height.isInitialized || !::overlap.isInitialized || !::manual.isInitialized) return null
        return FovZones.Config(
            FovZones.Mode.values().getOrNull(mode.selectedItemPosition) ?: return null,
            width.text.toString().toIntOrNull() ?: return null,
            height.text.toString().toIntOrNull() ?: return null,
            overlap.text.toString().toIntOrNull() ?: return null,manual.isChecked,
        ).takeIf { it.valid() }
    }
    private fun refreshPreview() { if (::preview.isInitialized) preview.invalidate() }
}
