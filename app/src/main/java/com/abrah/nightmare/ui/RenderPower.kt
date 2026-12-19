package com.abrah.nightmare.ui

import android.os.BatteryManager
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.abrah.nightmare.PowerMonitor
import com.abrah.nightmare.BatteryHeat
import kotlinx.coroutines.delay

@Composable
internal fun RenderPower(settings:Boolean=false) {
    val ctx=LocalContext.current
    val prefs=PowerMonitor.settings(ctx)
    var line by remember { mutableStateOf("") }
    var manual by remember { mutableStateOf(PowerMonitor.manual(ctx)) }
    LaunchedEffect(ctx,settings) {
        while(true){
            manual=PowerMonitor.manual(ctx)
            val isActive=PowerMonitor.active
            if(isActive || settings || manual){
                val percent=if(isActive)PowerMonitor.charge else PowerMonitor.percent(ctx)
                val temp=BatteryHeat.celsius(ctx)
                val state=if(PowerMonitor.charging)"charging" else "on battery"
                val eta=if(settings && PowerMonitor.charging)
                    ctx.getSystemService(BatteryManager::class.java)?.computeChargeTimeRemaining() ?: -1 else -1
                val reason=if(isActive)PowerMonitor.reasons else if(manual)"Manual hold" else ""
                val job=if(isActive)PowerMonitor.progress else prefs.getString("checkpoint","").orEmpty()
                line=listOf(if(percent>=0)"$percent% $state" else "Charge unknown",
                    temp?.let{"${BatteryHeat.format(it)} °C"}.orEmpty(),
                    if(eta>0)"${(eta+59999)/60000} min to full" else "",
                    reason,if(PowerMonitor.pending)"Waiting for backend" else "",job)
                    .filter{it.isNotBlank()}.joinToString(" · ")
            }else line=""
            delay(if(settings)3000 else 1000)
        }
    }
    if(line.isNotEmpty())Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),
        verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
        Text(line,modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
        if(PowerMonitor.active||manual)TextButton(onClick={
            manual=!PowerMonitor.manual(ctx)
            prefs.edit().putBoolean("manual",manual).apply()
        }){Text(if(manual)"Resume" else "Pause")}
    }
}
