package com.minirender.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.JavascriptInterface
import androidx.core.content.ContextCompat
import org.json.JSONObject

class NativeBridge(private val activity: MainActivity) {

    private val runtime = ServerController.getRuntime(activity)

    @JavascriptInterface
    fun getStats(): String = SystemStats.getStatsJson(activity)

    @JavascriptInterface
    fun startServer(port: Int) {
        val intent = Intent(activity, ServerService::class.java).apply {
            action = ServerService.ACTION_START
            putExtra(ServerService.EXTRA_PORT, port)
        }
        ContextCompat.startForegroundService(activity, intent)
    }

    @JavascriptInterface
    fun stopServer() {
        val intent = Intent(activity, ServerService::class.java).apply {
            action = ServerService.ACTION_STOP
        }
        activity.startService(intent)
        runtime.log("[SERVER] Stopped.")
    }

    @JavascriptInterface
    fun pickFolder() {
        activity.runOnUiThread { activity.openFolderPicker() }
    }

    @JavascriptInterface
    fun getSharedFolderInfo(): String {
        val uri = activity.getSharedPreferences("mini_render", Context.MODE_PRIVATE)
            .getString("shared_folder_uri", null)
        return JSONObject().apply {
            put("selected", uri != null)
            put("name", uri?.let { Uri.parse(it).lastPathSegment } ?: "Default (/files/sites)")
            put("url", "http://${SystemStats.getLocalIpAddress()}:${ServerController.currentPort}/")
        }.toString()
    }

    @JavascriptInterface
    fun getRuntimeStatus(): String = runtime.getRuntimeStatusJson()

    @JavascriptInterface
    fun setupRuntime() {
        runtime.setupRuntime()
    }

    @JavascriptInterface
   
    fun getApps(): String = runtime.getAppsJson()
    @JavascriptInterface
        fun deployApp(name: String, repoUrl: String, startCmd: String, envVars: String) {
                    runtime.deployApp(name, repoUrl, startCmd, envVars)
        }

            @JavascriptInterface
                fun redeployApp(id: String) {
                            runtime.redeployApp(id)
                }

                    @JavascriptInterface
                        fun getAppMetrics(): String = runtime.getAppMetricsJson()
                
        
        @JavascriptInterface
            fun startTunnel(port: Int) {
                        runtime.startTunnel(port)
            }

                @JavascriptInterface
                    fun stopTunnel() {
                                runtime.stopTunnel()
                    }
                
    @JavascriptInterface
    fun stopApp(id: String) {
        runtime.stopApp(id)
    }

    @JavascriptInterface
    fun restartApp(id: String) {
        runtime.startExistingApp(id)
    }

    @JavascriptInterface
    fun deleteApp(id: String) {
        runtime.deleteApp(id)
    }

    @JavascriptInterface
    fun getRecentLogs(): String = runtime.getLogsText()

    @JavascriptInterface
    fun clearLogs() {
        runtime.clearLogs()
    }

    @JavascriptInterface
    fun openUrl(url: String) {
        activity.runOnUiThread {
            try {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: Exception) {}
        }
    }

    @JavascriptInterface
    fun requestBatteryExemption() {
        activity.runOnUiThread { activity.requestBatteryOptimization() }
    }
}
