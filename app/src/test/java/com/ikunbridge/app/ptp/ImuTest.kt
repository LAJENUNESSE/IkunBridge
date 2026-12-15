package com.ikunbridge.app.ptp
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking

class ImuTest {
    private val fixture=javaClass.getResourceAsStream("/imu-batch.bin")!!.use { it.readBytes() }
    private fun info()=ByteBuffer.allocate(17).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(11,1).putShort(15,0x9fe0.toShort()).array()
    @Test fun cFixture(){
        val b=ImuProtocol.decode(fixture,2)
        assertEquals(32,b.samples.size)
        assertEquals(4L,b.lost)
        assertEquals(-2,b.samples.first().axes.first())
        assertEquals(155000L,b.samples.last().us-b.samples.first().us)
        for(i in 0 until fixture.size)assertTrue(runCatching { ImuProtocol.decode(fixture.copyOf(i),2) }.isFailure)
        assertTrue(runCatching { ImuProtocol.decode(fixture,0) }.isFailure)
    }
    @Test fun stockLevels(){
        for((len,pos) in listOf(384 to 52,512 to 404,1024 to 840)){
            val d=ByteBuffer.allocate(len).putShort((len/512).toShort()).putInt(pos,-65536).putInt(pos+4,-1).array()
            assertEquals(listOf(-1.0,null,0.0),ImuProtocol.level(d,len,len!=384))
            assertNull(ImuProtocol.level(d,len-1,len!=384))
        }
    }
    @Test fun noProbeOnStock()=runBlocking {
        val m=ImuStreamManager()
        m.visible=true
        val ops=mutableListOf<Int>()
        repeat(5){m.poll { {a,_->ops.add(a);ByteArray(20)} }}
        assertEquals(listOf(-1),ops)
        assertFalse(m.view().ready)
    }
    @Test fun lifecycle()=runBlocking {
        val m=ImuStreamManager()
        val ops=mutableListOf<Int>()
        val call:suspend (Int,Int)->ByteArray={a,_->
            ops.add(a)
            when(a){
                -1->info()
                2->fixture
                else->ByteBuffer.wrap(fixture.copyOf(32)).order(ByteOrder.LITTLE_ENDIAN)
                    .putShort(6,a.toShort()).putInt(8,if(a==1)1 else 0).putInt(28,0).array()
            }
        }
        m.visible=true
        repeat(2){m.poll {call}}
        assertTrue(m.view().ready)
        m.target=200
        repeat(2){m.poll {call}}
        assertTrue(m.csv().contains(",4,1,-2,"))
        m.header(ByteArray(384),384,false,1000000,3000000)
        assertTrue(m.csv().trim().lines().all { it.split(",").size==17 })
        m.visible=false
        m.poll {call}
        m.close()
        assertEquals(listOf(-1,0,1,2,3),ops)
    }
    @Test fun clock(){
        val c=CameraClockSynchronizer()
        c.observe(1000,1200,100)
        c.observe(2000,2010,1000)
        assertEquals(1005L,c.offset)
        assertEquals(5L,c.uncertainty)
    }
    @Test fun yawAndGap(){
        val e=OrientationEstimator()
        fun sample(t:Long)=ImuSample(0,1,t,listOf(0,0,5895,0,0,0),-1)
        for(i in 0..200)e.add(sample(i*5000L),false)
        assertEquals(90.0,e.angles()[1],.01)
        e.add(sample(5000000),true)
        assertEquals(90.0,e.angles()[1],.01)
        assertEquals(1,e.gaps)
    }
}
