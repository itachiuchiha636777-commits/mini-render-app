package com.minirender.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat

object ServerController {
    private var server: StaticServer? = null
    private var runtime: RuntimeManager? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    var currentPort: Int = 8080
        private set

    fun getRuntime(context: Context): RuntimeManager {
        if (runtime == null) {
            runtime = RuntimeManager(context.applicationContext)
        }
        return runtime!!
    }

    fun startStaticServer(context: Context, port: Int = 8080) {
        stopStaticServer()
        currentPort = port
        val s = StaticServer(context.applicationContext, port)
        val savedUri = context.getSharedPreferences("mini_render", Context.MODE_PRIVATE)
            .getString("shared_folder_uri", null)
        if (savedUri != null) {
            s.sharedTreeUri = Uri.parse(savedUri)
        }
        s.start()
        server = s
        isRunning = true
        getRuntime(context).log("[SERVER] Started on http://${SystemStats.getLocalIpAddress()}:$port")
    }

    fun stopStaticServer() {
        try { server?.stop() } catch (_: Exception) {}
        server = null
        isRunning = false
    }

    fun updateSharedFolder(context: Context, uri: Uri) {
        context.getSharedPreferences("mini_render", Context.MODE_PRIVATE)
            .edit().putString("shared_folder_uri", uri.toString()).apply()
        server?.sharedTreeUri = uri
        getRuntime(context).log("[FILES] Published folder updated: ${uri.lastPathSegment}")
    }
}

class ServerService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    companion object {
        const val CHANNEL_ID = "mini_render_server_channel"
        const val NOTIF_ID = 101
        const val ACTION_START = "ACTION_START"
        const val ACTION_STOP = "ACTION_STOP"
        const val EXTRA_PORT = "EXTRA_PORT"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ServerController.stopStaticServer()
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val port = intent?.getIntExtra(EXTRA_PORT, 8080) ?: 8080
        createChannel()
        val notif = buildNotification("Server active on ${SystemStats.getLocalIpAddress()}:$port")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        acquireWakeLock()
        try {
            ServerController.startStaticServer(this, port)
        } catch (e: Exception) {
            ServerController.getRuntime(this).log("[ERROR] Failed to start server: ${e.message}")
        }
        return START_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "Mini-Render Server", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Mini-Render Mobile Server")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MiniRender::ServerLock")
        }
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire(10 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }
}
