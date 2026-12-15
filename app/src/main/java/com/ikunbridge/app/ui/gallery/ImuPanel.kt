package com.ikunbridge.app.ui.gallery

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ikunbridge.app.ptp.ImuStreamManager
import kotlinx.coroutines.*
import kotlin.math.*

@Composable
internal fun ImuPanel(manager:ImuStreamManager,fps:Int,close:()->Unit){
    val resolver=LocalContext.current.contentResolver
    val scope=rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if(uri!=null)scope.launch {
            message=withContext(Dispatchers.IO){
                runCatching { checkNotNull(resolver.openOutputStream(uri,"wt")).bufferedWriter().use{it.write(manager.csv())} }
                    .fold({"已导出"},{"导出失败"})
            }
        }
    }
    var view by remember { mutableStateOf(manager.view()) }
    var level by remember { mutableStateOf(manager.level) }
    DisposableEffect(manager){
        manager.visible=true
        onDispose { manager.visible=false;manager.target=0 }
    }
    LaunchedEffect(manager){while(isActive){view=manager.view();level=manager.level;delay(150)}}
    Dialog(close,properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxWidth(.9f).heightIn(max=360.dp),shape=MaterialTheme.shapes.large,
            color=Color(0xeb11151b),contentColor=Color.White){
            Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp)){
                Row(Modifier.horizontalScroll(rememberScrollState())){
                    Text("USB · $fps fps",Modifier.padding(12.dp))
                    for(rate in listOf(100,200)) TextButton({ manager.target=rate },enabled=view.ready&&!view.active){ Text("$rate Hz") }
                    TextButton({manager.target=0},enabled=view.active){Text("停止")}
                    TextButton({save.launch("IkunBridge-imu.csv")}){Text("导出 CSV")}
                    TextButton(close){Text("关闭")}
                    Text(message)
                }
                Text("原厂候选 Angle / Pitching / Yawing   $level",color=Color(0xffffd467))
                Row {
                    Text(view.text,Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                    view.angles?.let{ angles ->
                        Canvas(Modifier.size(118.dp)){
                            val (p,y,r)=angles.map{it*PI/180}
                            fun project(i:Int):Offset{
                                val x=if(i and 1==0)-1.0 else 1.0
                                val h=if(i and 2==0)-.65 else .65
                                val d=if(i and 4==0)-.4 else .4
                                val a=h*cos(r)-d*sin(r)
                                val b=h*sin(r)+d*cos(r)
                                val u=x*cos(p)+b*sin(p)
                                val z=b*cos(p)-x*sin(p)
                                val k=(size.width*.31/(1+z*.18)).toFloat()
                                return center+Offset((u*cos(y)-a*sin(y)).toFloat(),(u*sin(y)+a*cos(y)).toFloat())*k
                            }
                            for(i in 0..7)for(bit in listOf(1,2,4))if(i and bit==0)
                                drawLine(if(i<4)Color(0xffffd467) else Color.White,project(i),project(i+bit),3f)
                        }
                    }
                }
                Text("姿态为传感器相对值，航向会漂移。关闭面板停止采集。",style=MaterialTheme.typography.labelSmall)
            }
        }
    }
}
