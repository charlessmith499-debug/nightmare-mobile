package com.abrah.nightmare.bridge

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.abrah.nightmare.CpuFeatures
import java.io.File

/** Report OS capabilities without selecting a backend or downloading weights. */
internal object StudioHardware {
    fun describe(context:Context):String {
        val cpu=runCatching { File("/proc/cpuinfo").readText() }.getOrNull()
        val flags=if(cpu!=null && cpu.lineSequence().any{it.trimStart().startsWith("Features")})
            listOf("asimd","asimddp","i8mm","sve","sve2").filter{CpuFeatures.allCoresHave(cpu,it)}
                .joinToString(", ").ifEmpty{"none reported"}
            else "unknown"
        val version=runCatching {
            context.packageManager.systemAvailableFeatures.firstOrNull {
                it.name==PackageManager.FEATURE_VULKAN_HARDWARE_VERSION
            }?.version
        }.getOrNull()
        val vulkan=if(version!=null && version>0)
            "${version ushr 22}.${(version ushr 12) and 1023}" else "unreported"
        val soc=if(Build.VERSION.SDK_INT>=31)Build.SOC_MODEL else Build.HARDWARE
        return "${Build.MODEL} · $soc · ${Runtime.getRuntime().availableProcessors()} CPU threads · $flags · Android Vulkan $vulkan"
    }
}
