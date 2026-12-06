package com.minirender.app

import android.app.ActivityManager
import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface

object SystemStats {

    fun getLocalIpAddress(): String {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addresses = nif.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return addr.hostAddress ?: "127.0.0.1"
                    }
                }
            }
            "127.0.0.1"
        } catch (e: Exception) {
            "127.0.0.1"
        }
    }

    fun getStatsJson(context: Context): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        val totalRamMb = memInfo.totalMem / (1024 * 1024)
        val freeRamMb = memInfo.availMem / (1024 * 1024)
        val usedRamMb = totalRamMb - freeRamMb

        val statFs = StatFs(Environment.getDataDirectory().path)
        val freeStorageGb = (statFs.availableBlocksLong * statFs.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
        val totalStorageGb = (statFs.blockCountLong * statFs.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)

        val uptimeSec = SystemClock.elapsedRealtime() / 1000
        val cores = Runtime.getRuntime().availableProcessors()

        return JSONObject().apply {
            put("ip", getLocalIpAddress())
            put("port", ServerController.currentPort)
            put("running", ServerController.isRunning)
            put("totalRamMb", totalRamMb)
            put("freeRamMb", freeRamMb)
            put("usedRamMb", usedRamMb)
            put("freeStorageGb", String.format("%.2f", freeStorageGb))
            put("totalStorageGb", String.format("%.2f", totalStorageGb))
            put("cores", cores)
            put("uptimeSec", uptimeSec)
        }.toString()
    }
}
