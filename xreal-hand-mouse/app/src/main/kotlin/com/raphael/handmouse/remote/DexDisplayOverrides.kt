package com.raphael.handmouse.remote

/** wm size/density are logical overrides, not new EDID modes. Never target display 0. */
internal object DexDisplayOverrides {
    data class Size(val width:Int,val height:Int) { override fun toString()="${width}x${height}" }
    data class Snapshot(val baseSize:Size,val size:Size?,val baseDpi:Int,val dpi:Int?) {
        fun description()="wm 기본 ${baseSize} / override ${size ?: "없음"} · DPI $baseDpi / override ${dpi ?: "없음"}"
    }
    enum class Preset(val label:String,val resolution:Boolean,val size:Size?=null,val dpi:Int?=null) {
        RESET_SIZE("DeX 해상도 override 해제",true),
        SIZE_1200("1920×1200 논리 해상도 (실험)",true,Size(1920,1200)),
        DPI_200("가독성 · DPI 200",false,dpi=200),
        DPI_180("균형 · DPI 180",false,dpi=180),
        DPI_176("멀티태스킹 · DPI 176",false,dpi=176),
        DPI_172("멀티태스킹 · DPI 172",false,dpi=172),
        DPI_160("고밀도 · DPI 160",false,dpi=160),
        RESET_DPI("DPI override 해제",false)
    }
    fun query(id:Int):Array<String> {
        require(id>0)
        return arrayOf("/system/bin/sh","-c","wm size -d $id && wm density -d $id")
    }
    fun parse(text:String):Snapshot? {
        if(text.contains("error",true) || text.contains("exception",true)) return null
        fun size(label:String):Size? {
            val m=Regex("(?m)^"+label+":\\s*(\\d+)x(\\d+)\\s*$").findAll(text).toList().singleOrNull() ?: return null
            val w=m.groupValues[1].toIntOrNull() ?: return null
            val h=m.groupValues[2].toIntOrNull() ?: return null
            return Size(w,h).takeIf { w in 1..16384 && h in 1..16384 }
        }
        fun dpi(label:String):Int? = Regex("(?m)^"+label+":\\s*(\\d+)\\s*$").findAll(text).toList()
            .singleOrNull()?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..2000 }
        val base=size("Physical size") ?: return null
        val density=dpi("Physical density") ?: return null
        val overrideSize=size("Override size")
        val overrideDpi=dpi("Override density")
        if(("Override size" in text && overrideSize==null) || ("Override density" in text && overrideDpi==null)) return null
        return Snapshot(base,overrideSize,density,overrideDpi)
    }
    fun command(id:Int,p:Preset,before:Snapshot?=null):Array<String> {
        require(id>0)
        val value=if(p.resolution) (if(before!=null) before.size else p.size)?.toString()
            else (if(before!=null) before.dpi else p.dpi)?.toString()
        return arrayOf("/system/bin/wm",if(p.resolution) "size" else "density",value ?: "reset","-d",id.toString())
    }
    fun matches(p:Preset,s:Snapshot)=if(p.resolution) s.size==p.size else s.dpi==p.dpi
    fun sameField(p:Preset,a:Snapshot,b:Snapshot)=if(p.resolution) a.size==b.size else a.dpi==b.dpi
}
