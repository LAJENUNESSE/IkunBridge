package com.ikunbridge.app.ptp

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

internal data class ImuSample(val seq: Long, val flags: Int, val us: Long, val axes: List<Int>, val age: Int)
internal data class Batch(val state: Int,val hz: Int,val us: Long,val lost: Long,val samples: List<ImuSample>)
internal object ImuProtocol {
    const val magic = 0x31554d49
    fun advertised(data: ByteArray): Boolean {
        if (data.size < 15) return false
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val offset = 11 + 2*(data[8].toInt() and 255)
        if (offset > data.size-4) return false
        b.position(offset)
        val n = b.int
        return n in 1..min(4096,b.remaining()/2) && (0 until n).any { (b.short.toInt() and 65535)==PtpIp.OP_Imu }
    }
    fun decode(data: ByteArray, action: Int): Batch {
        require(data.size in 32..1056)
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        require(b.int==magic && b.short.toInt()==1 && b.short.toInt()==action)
        val state=b.int
        val hz=b.int
        val us=b.long
        val lost=b.int.toLong() and 0xffffffffL
        val n=b.int
        require(state in 0..4 && hz in listOf(0,100,200) && us>=0 && n in 0..32 &&
            (action==2 || n==0) && b.remaining()==32*n)
        return Batch(state,hz,us,lost,List(n) {
            ImuSample(b.int.toLong() and 0xffffffffL,b.int,b.long,List(6){ b.short.toInt() },b.int)
                .also { require(it.us>=0 && it.flags in 0..7 && (it.flags and 4==0 || it.flags and 2!=0)) }
        })
    }
    fun level(d:ByteArray, jpeg:Int, ex:Boolean):List<Double?>? {
        if(jpeg !in 2..d.size)return null
        val b=ByteBuffer.wrap(d)
        val pos=when {
            !ex && jpeg==384 -> 52
            ex && jpeg==512 && b.short.toInt()==1 -> 404
            ex && jpeg==1024 && b.short.toInt()==2 -> 840
            else -> return null
        }
        return List(3){ b.getInt(pos+4*it).takeUnless { raw -> raw == -1 }?.div(65536.0) }
    }
}

internal class CameraClockSynchronizer {
    private val bounds=ArrayDeque<Pair<Long,Long>>()
    var offset=0L
    var uncertainty=0L
    fun observe(start:Long,end:Long,us:Long){
        require(end>=start)
        bounds.addLast((end-start) to (start+(end-start)/2-us))
        if(bounds.size>40)bounds.removeFirst()
        val best=bounds.minBy { it.first }
        offset=best.second
        uncertainty=best.first/2
    }
}

internal class OrientationEstimator {
    var q=doubleArrayOf(1.0,0.0,0.0,0.0)
    private var last=-1L
    private val bias=DoubleArray(3)
    // Adapted from Wonder Lantern gyro_evr.c integrate(), MIT (docs/LICENSE.WL).
    // Reject moving windows rather than accepting a least-bad window.
    private val sums=DoubleArray(3)
    private val squares=DoubleArray(3)
    private var duration=0.0
    private var calibrated=false
    private var still=0
    private fun resetWindow(){
        duration=0.0
        sums.fill(0.0)
        squares.fill(0.0)
        still=0
    }
    private fun calibrate(g:DoubleArray,dt:Double){
        if(calibrated)return
        if(g.any{abs(it)>0.035}){resetWindow();return}
        for(i in 0..2){
            sums[i]+=g[i]*dt
            squares[i]+=g[i]*g[i]*dt
        }
        duration+=dt
        if(duration>=0.5){
            val mean=DoubleArray(3){sums[it]/duration}
            if((0..2).all{ squares[it]/duration-mean[it]*mean[it] <= (2*PI/180).pow(2) }){
                mean.copyInto(bias)
                calibrated=true
            }
            resetWindow()
        }
    }
    var gaps=0
    fun add(s:ImuSample, gap:Boolean){
        val dt=(s.us-last)*1e-6
        val valid=s.flags and 1!=0
        val skip=gap || !valid || last<0 || dt !in 0.0005..0.035
        if(skip && last>=0)gaps++
        last=if(valid)s.us else -1
        if(skip){resetWindow();return}
        val g=DoubleArray(3){s.axes[it]/65.5*PI/180}
        calibrate(g,dt)
        val a=DoubleArray(3){s.axes[it+3]/16384.0}
        val norm=sqrt(a.sumOf{it*it})
        val (w,x,y,z)=q
        val correction=DoubleArray(3)
        if(s.flags and 6==6 && norm in 0.92..1.08){
            val u=2*(x*z-w*y)
            val v=2*(y*z+w*x)
            val h=1-2*(x*x+y*y)
            correction[0]=(a[1]*h-a[2]*v)/norm*0.08
            correction[1]=(a[2]*u-a[0]*h)/norm*0.08
            correction[2]=(a[0]*v-a[1]*u)/norm*0.08
            if(g.all { abs(it)<0.018 }) {
                if(++still>=8)for(i in 0..2)bias[i]+=0.03*(g[i]-bias[i])
            } else still=0
        } else if(s.flags and 4!=0 || g.any{abs(it)>0.018})still=0
        val (i,j,k)=DoubleArray(3){((g[it]-bias[it])*dt+correction[it])/2}
        q=doubleArrayOf(w-x*i-y*j-z*k,x+w*i+y*k-z*j,y+w*j+z*i-x*k,z+w*k+x*j-y*i)
        val length=sqrt(q.sumOf{it*it})
        for(t in q.indices)q[t]/=length
    }
    fun angles():List<Double>{
        val (w,x,y,z)=q
        return listOf(asin((2*(w*y-z*x)).coerceIn(-1.0,1.0)),
            atan2(2*(w*z+x*y),1-2*(y*y+z*z)),atan2(2*(w*x+y*z),1-2*(x*x+y*y))).map { it*180/PI }
    }
}
