package com.ikunbridge.app.ptp

import kotlinx.coroutines.CancellationException
import kotlin.math.*
import java.util.Locale

internal data class ImuView(val text:String,val ready:Boolean,val active:Boolean,val angles:List<Double>?)
internal class ImuStreamManager {
    @Volatile var visible=false
    @Volatile var target=0
    @Volatile var level="等待匹配帧头"
    private var transport:(suspend (Int,Int)->ByteArray)?=null
    @Volatile private var stage=-1
    @Volatile private var status="等待 USB 能力检测"
    @Volatile private var active=false
    private var next=0L
    @Volatile private var stats=Stats()
    private val log=ArrayDeque<String>()
    private fun now()=System.nanoTime()/1000
    private fun record(line:String)=synchronized(log){
        if(log.size>=18000)log.removeFirst()
        log.addLast(line)
    }
    fun csv()=synchronized(log){ log.toList() }.joinToString("\n",
        "kind,host_us,camera_us,seq,flags,gx,gy,gz,ax,ay,az,age_us,offset_us,rtt_us,angle,pitching,yawing\n")
    fun header(d:ByteArray,offset:Int,ex:Boolean,requestNs:Long,receiveNs:Long){
        if(!visible)return
        val a=ImuProtocol.level(d,offset,ex)
        level=a?.joinToString(" / "){it?.let { v -> "%.3f".format(Locale.US,v) }?:"—"}?:"未匹配帧头 ($offset)"
        val fields=a?.joinToString(","){it?.toString()?:""} ?: ",,"
        record("frame,${receiveNs/1000},,,,,,,,,,,,${(receiveNs-requestNs)/1000},$fields")
    }
    suspend fun poll(factory:()->suspend (Int,Int)->ByteArray){
        if(!visible)target=0
        if(!active && (!visible || stage==9 || stage==1 && target==0))return
        val start=now()
        if(start<next && !(active && target==0))return
        try{
            val call=transport?:factory().also { transport=it }
            if(stage==-1){
                stage=if(ImuProtocol.advertised(call(-1,0)))0 else 9
                status=if(stage==9)"未声明 IMU 扩展 · 仅观察原厂字段" else "检查协议版本"
                return
            }
            val rate=target
            val action=when {
                stage==4 -> 4
                stage==0 -> 0
                !active -> 1
                rate==0 -> 3
                else -> 2
            }
            if(action==1){stats=Stats();active=true;record("start${rate},$start"+",".repeat(15))}
            val batch=ImuProtocol.decode(call(action,if(action==1)rate else 0),action)
            val end=now()
            if(action==3)record("stop,$end"+",".repeat(15))
            if(action==4){
                if(batch.state==0){ stage=1;status="已停止" }
                else { next=end+250000;status="等待恢复 · 状态 ${batch.state}" }
            }else if(action==0){
                check(batch.state==0){"机身非空闲，稍后重新打开监看"}
                stage=1;status="IMU v1 · 就绪"
            }else if(action==3){
                active=false;target=0;status="停止已请求，核对状态";stage=4
            }else{
                check(batch.state in 1..2 && batch.hz==rate){"采集异常 · 状态 ${batch.state}"}
                status=if(batch.state==1)"等待传感器" else "采集中 · $rate Hz"
                if(action==2){
                    stats.accept(start,end,batch,::record)
                    next=start+max(50000L,(end-start)*8).coerceAtMost(100000L)
                }
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            if(active)record("stop,${now()}"+",".repeat(15))
            status="IMU 暂停 · ${e.message}"
            target=0;stage=9
            if(active)runCatching { transport?.invoke(3,0) }
            active=false
        }
    }
    suspend fun close(){
        try { if(active){ record("stop,${now()}"+",".repeat(15));transport?.invoke(3,0) } }
        finally { active=false;target=0;stage=-1;transport=null;next=0;status="等待 USB 能力检测" }
    }
    fun view()=stats.view(status,stage==1,active)

    private class Stats {
        val clock=CameraClockSynchronizer()
        val estimator=OrientationEstimator()
        val times=ArrayDeque<Long>()
        var first=-1L
        var last:ImuSample?=null
        var count=0L
        var accel=0L
        var reads=0L
        var missing=0L
        var repeats=0L
        var lost=0L
        var total=0L
        var elapsed=0L
        var acceleration="—"
        @Synchronized fun accept(start:Long,end:Long,b:Batch,record:(String)->Unit){
            if(first<0)first=start
            elapsed=end-first
            reads++;total+=end-start
            if(times.size>=256)times.removeFirst()
            times.addLast(end-start)
            lost=b.lost
            if(last==null && b.samples.isNotEmpty())missing=b.samples.first().seq
            clock.observe(start,end,b.us)
            record("read,$end,${b.us}"+",".repeat(10)+"${clock.offset},${end-start},,,")
            for(s in b.samples){
                record("imu,$end,${s.us},${s.seq},${s.flags},${s.axes.joinToString(",")},${s.age},${clock.offset},${end-start},,,")
                val delta=last?.let { (s.seq-it.seq) and 0xffffffffL }?:1L
                if(delta==0L||delta>0x7fffffffL){repeats++;continue}
                missing+=delta-1
                count++
                if(s.flags and 2!=0)acceleration=s.axes.drop(3).joinToString("  "){"%.3f".format(it/16384.0)}
                if(s.flags and 4!=0)accel++
                estimator.add(s,delta>1)
                last=s
            }
        }
        @Synchronized fun view(status:String,ready:Boolean,active:Boolean):ImuView {
            val seconds=max(elapsed,1L)*1e-6
            val p95=times.sorted().getOrNull(ceil(times.size*.95).toInt()-1)?:0L
            val a=if(count>1)estimator.angles() else null
            val text=buildString{
                appendLine(status)
                if(reads>0){
                    appendLine("陀螺样本 %.1f Hz · 加计新样本 %.1f Hz · USB %.1f Hz".format(count/seconds,accel/seconds,reads/seconds))
                    appendLine("PTP 均值 %.2f ms · P95 %.2f ms · 同步半程 %.2f ms".format(total/1000.0/reads,p95/1000.0,clock.uncertainty/1000.0))
                    appendLine("缺失 %.2f%% · 重复/乱序 %.2f%% · 覆盖 $lost · 中断 ${estimator.gaps}".format(100.0*missing/max(1L,count+missing),100.0*repeats/max(1L,count+repeats)))
                    appendLine("°/s   "+(last?.takeIf{it.flags and 1!=0}?.axes?.take(3)?.joinToString("  "){"%.2f".format(it/65.5)}?:"—"))
                    appendLine("g   $acceleration")
                    if(a!=null){
                        appendLine("Pitch / Yaw / Roll   "+a.joinToString("  "){"%.1f°".format(it)})
                        append("q   "+estimator.q.joinToString("  "){"%.3f".format(it)})
                    }
                }
            }
            return ImuView(text,ready,active,a)
        }
    }
}
