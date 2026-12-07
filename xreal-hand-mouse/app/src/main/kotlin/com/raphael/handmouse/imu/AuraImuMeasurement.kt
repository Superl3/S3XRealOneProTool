package com.raphael.handmouse.imu

import kotlin.math.sqrt

/** Bounded aggregates of the existing stream. No raw samples, orientation, optical pose or
 * absolute transport-latency claim. Mapped local timestamps are the clock estimator's result. */
internal class AuraImuMeasurement(private val startNs:Long) {
    data class Result(val samples:Int,val seconds:Double,val rate:Double?,val deviceRate:Double?,
        val gapMeanMs:Double?,val gapMaxMs:Double?,val arrivalAgeMeanMs:Double?,val arrivalAgeMaxMs:Double?,
        val negativeAge:Int,val gyroDegPerSec:List<Double>?,val accelerationNorm:Double?,
        val failures:Int,val discontinuity:Boolean)

    private var count=0
    private var firstDevice:Long?=null
    private var lastDevice:Long?=null
    private var gapSum=0.0
    private var gapMax=0.0
    private var gapCount=0
    private var ageSum=0.0
    private var ageMax=0.0
    private var ageCount=0
    private var negative=0
    private var gx=0.0
    private var gy=0.0
    private var gz=0.0
    private var acceleration=0.0
    private var errors=0
    private var broken=false

    @Synchronized fun failure(){errors=(errors+1).coerceAtMost(1000)}
    @Synchronized fun sample(s:ImuSample,mappedLocalNs:Long,observedNs:Long) {
        if(count>=50_000 || observedNs<startNs || observedNs-startNs>10_000_000_000L)return
        if(s.deviceTimeNs<0 || !s.gx.isFinite() || !s.gy.isFinite() || !s.gz.isFinite() ||
            !s.ax.isFinite() || !s.ay.isFinite() || !s.az.isFinite()) {broken=true;return}
        val old=lastDevice
        if(old!=null) {
            if(s.deviceTimeNs<=old){broken=true;return}
            val gap=(s.deviceTimeNs-old)/1e6
            gapSum+=gap;gapMax=maxOf(gapMax,gap);gapCount++
            if(gap>1000)broken=true
        }
        if(firstDevice==null)firstDevice=s.deviceTimeNs
        lastDevice=s.deviceTimeNs
        // Difference to the existing estimated local clock, including subscriber dispatch.
        // Negative values are counted separately, not presented as physical negative latency.
        val age=observedNs.toDouble()-mappedLocalNs.toDouble()
        if(age<0)negative++
        else if(age<=10_000_000_000.0){ageSum+=age/1e6;ageMax=maxOf(ageMax,age/1e6);ageCount++}
        val factor=180.0/Math.PI
        gx+=s.gx*factor;gy+=s.gy*factor;gz+=s.gz*factor
        val ax=s.ax.toDouble();val ay=s.ay.toDouble();val az=s.az.toDouble()
        acceleration+=sqrt(ax*ax+ay*ay+az*az)
        count++
    }
    @Synchronized fun result(endNs:Long):Result {
        val duration=((endNs.toDouble()-startNs)/1e9).coerceAtLeast(0.0)
        val span=firstDevice?.let { first -> lastDevice?.let { last -> (last-first)/1e9 } }
        return Result(count,duration,(count/duration).takeIf { count>0 && duration>0 },
            if(!broken && count>1 && span!=null && span>0) (count-1)/span else null,
            (gapSum/gapCount).takeIf { gapCount>0 && !broken },gapMax.takeIf { gapCount>0 },
            (ageSum/ageCount).takeIf { ageCount>0 },ageMax.takeIf { ageCount>0 },
            negative,if(count>0)listOf(gx/count,gy/count,gz/count) else null,
            (acceleration/count).takeIf { count>0 },errors,broken)
    }
}
