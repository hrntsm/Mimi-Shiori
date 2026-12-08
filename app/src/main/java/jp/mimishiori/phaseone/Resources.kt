package jp.mimishiori.phaseone

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.PowerManager
import java.util.Locale
import kotlin.math.roundToInt

internal data class ResourceUsage(
    val appMemoryMb: Long,
    val cpuCores: Float?,
    val cpuPercent: Int?,
    val freeMemoryMb: Long,
    val thermal: Int,
)

internal data class CpuSample(val cpuMs: Long, val wallMs: Long)

internal fun cpuCores(previous: CpuSample, current: CpuSample): Float? {
    val wallMs = current.wallMs - previous.wallMs
    if (wallMs <= 0L) return null
    return (current.cpuMs - previous.cpuMs).toFloat() / wallMs
}

internal fun cpuPercent(cores: Float, processors: Int): Int =
    if (processors <= 0) 0 else (cores * 100f / processors).roundToInt()

internal fun readResourceUsage(context: Context, previous: CpuSample?, sample: CpuSample): ResourceUsage {
    val cores = previous?.let { cpuCores(it, sample) }
    val memory = ActivityManager.MemoryInfo()
    context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
    return ResourceUsage(
        appMemoryMb = Debug.getPss().toLong() / 1024,
        cpuCores = cores,
        cpuPercent = cores?.let { cpuPercent(it, Runtime.getRuntime().availableProcessors()) },
        freeMemoryMb = memory.availMem / (1024L * 1024L),
        thermal = context.getSystemService(PowerManager::class.java).currentThermalStatus,
    )
}

internal fun memoryLabel(mb: Long): String =
    if (mb >= 1024) String.format(Locale.ROOT, "%.1f GB", mb / 1024.0) else "$mb MB"

internal fun thermalLabel(status: Int): String = when (status) {
    PowerManager.THERMAL_STATUS_NONE -> "正常"
    PowerManager.THERMAL_STATUS_LIGHT -> "やや高い"
    PowerManager.THERMAL_STATUS_MODERATE -> "高い"
    PowerManager.THERMAL_STATUS_SEVERE -> "非常に高い"
    PowerManager.THERMAL_STATUS_CRITICAL -> "危険"
    PowerManager.THERMAL_STATUS_EMERGENCY -> "緊急"
    PowerManager.THERMAL_STATUS_SHUTDOWN -> "停止"
    else -> "不明"
}

internal fun resourceLabel(usage: ResourceUsage): String {
    val cpu = if (usage.cpuCores != null && usage.cpuPercent != null) {
        String.format(Locale.ROOT, "CPU %d%%（%.1fコア）", usage.cpuPercent, usage.cpuCores)
    } else {
        "CPU —"
    }
    return "メモリ ${memoryLabel(usage.appMemoryMb)}・$cpu・空き ${memoryLabel(usage.freeMemoryMb)}・熱 ${thermalLabel(usage.thermal)}"
}
