package jp.mimishiori.phaseone

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal fun writeCrashReport(context: Context, runs: File, zip: ZipOutputStream) {
    val manager = context.getSystemService(ActivityManager::class.java)
    val exit = manager.getHistoricalProcessExitReasons(context.packageName, 0, 16)
        .firstOrNull { it.processName == context.packageName && it.reason in abnormalExits }
    val metadata = JSONObject()
        .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
        .put("android", Build.VERSION.RELEASE)
        .put("os_build", Build.DISPLAY)
    if (exit == null) {
        metadata.put("exit", JSONObject.NULL)
    } else {
        metadata.put("exit", JSONObject()
            .put("timestamp_ms", exit.timestamp)
            .put("pid", exit.pid)
            .put("reason", exit.reason)
            .put("status", exit.status)
            .put("description", exit.description ?: JSONObject.NULL)
            .put("pss_kib", exit.pss)
            .put("rss_kib", exit.rss))
    }
    zip.putNextEntry(ZipEntry("exit.json"))
    zip.write(metadata.toString(2).encodeToByteArray())
    zip.closeEntry()

    val progress = runs.listFiles().orEmpty().asSequence()
        .filter { exit == null || (it.name.substringBefore('-').toLongOrNull() ?: Long.MAX_VALUE) <= exit.timestamp }
        .sortedByDescending(File::getName)
        .map { File(it, "progress.txt") }
        .filter(File::isFile)
        .firstOrNull { file ->
            exit == null || file.bufferedReader().use { it.readLine()?.endsWith(" pid=${exit.pid}") } == true
        }
    progress?.let {
        zip.putNextEntry(ZipEntry("progress.txt"))
        it.inputStream().use { input -> input.copyTo(zip) }
        zip.closeEntry()
    }
    if (exit?.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
        runCatching { exit.traceInputStream }.getOrNull()?.use { trace ->
            zip.putNextEntry(ZipEntry("tombstone.pb"))
            trace.copyTo(zip)
            zip.closeEntry()
        }
    }
}

private val abnormalExits = setOf(
    ApplicationExitInfo.REASON_CRASH,
    ApplicationExitInfo.REASON_CRASH_NATIVE,
    ApplicationExitInfo.REASON_LOW_MEMORY,
    ApplicationExitInfo.REASON_SIGNALED,
    ApplicationExitInfo.REASON_ANR,
    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
)
