package com.minirender.app

import android.content.Context
import android.system.Os
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class RuntimeManager(private val context: Context) {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val runningProcesses = ConcurrentHashMap<String, Process>()
        private val appStartTimes = ConcurrentHashMap<String, Long>()
    private val alpineDir = File(context.filesDir, "alpine")
    private val appsDbFile = File(context.filesDir, "apps.json")
    private val prootBinary = File(context.applicationInfo.nativeLibraryDir, "libproot.so")
    private val prootLoader = File(context.applicationInfo.nativeLibraryDir, "libproot_loader.so")
    private val cloudflaredBinary = File(context.applicationInfo.nativeLibraryDir, "libcloudflared.so")
        private var tunnelProcess: Process? = null
    private val logBuffer = ArrayDeque<String>(300)

    var onLog: ((String) -> Unit)? = null
    var onAppsChanged: (() -> Unit)? = null

    fun log(msg: String) {
        synchronized(logBuffer) {
            if (logBuffer.size >= 300) logBuffer.removeFirst()
            logBuffer.addLast(msg)
        }
        onLog?.invoke(msg)
    }

    fun getLogsText(): String = synchronized(logBuffer) { logBuffer.joinToString("\n") }

    fun clearLogs() = synchronized(logBuffer) { logBuffer.clear() }

    fun getRuntimeStatusJson(): String {
        val prootReady = prootBinary.exists() && prootBinary.canExecute()
        val rootfsReady = File(alpineDir, "bin/sh").exists()
        val nodeReady = File(alpineDir, "usr/bin/node").exists()
        return JSONObject().apply {
            put("prootReady", prootReady)
            put("rootfsReady", rootfsReady)
            put("nodeReady", nodeReady)
            put("ready", prootReady && rootfsReady && nodeReady)
        }.toString()
    }

    fun setupRuntime() {
        scope.launch {
            if (!prootBinary.exists()) {
                log("[ERROR] libproot.so missing! app/src/main/jniLibs/arm64-v8a/libproot.so add karein aur APK rebuild karein.")
                return@launch
            }
            try {
                if (!File(alpineDir, "bin/sh").exists()) {
                    log("[SETUP] Downloading Alpine Linux ARM64 rootfs (~3 MB)...")
                    alpineDir.mkdirs()
                    val tarFile = File(context.cacheDir, "alpine-rootfs.tar.gz")
                    val url = URL("https://dl-cdn.alpinelinux.org/alpine/v3.20/releases/aarch64/alpine-minirootfs-3.20.3-aarch64.tar.gz")
                    url.openStream().use { input ->
                        FileOutputStream(tarFile).use { output -> input.copyTo(output) }
                    }
                    log("[SETUP] Extracting Alpine Linux...")
                    extractTarGz(tarFile, alpineDir)
                    tarFile.delete()
                    File(alpineDir, "etc/resolv.conf").writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
                    log("[SETUP] Alpine Linux extracted!")
                }

                log("[SETUP] Installing Node.js, npm & Git inside Alpine...")
                val exit = runProotCommand("apk update && apk add --no-cache nodejs npm git")
                if (exit == 0) {
                    log("[READY] Linux + Node.js + Git setup complete!")
                } else {
                    log("[ERROR] Package install failed (code $exit).")
                }
            } catch (e: Exception) {
                log("[ERROR] Runtime setup failed: ${e.message}")
            }
        }
    }

    private fun extractTarGz(tarGzFile: File, destDir: File) {
        TarArchiveInputStream(GzipCompressorInputStream(BufferedInputStream(tarGzFile.inputStream()))).use { tis ->
            var entry = tis.nextTarEntry
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                if (!outFile.canonicalPath.startsWith(destDir.canonicalPath)) {
                    entry = tis.nextTarEntry
                    continue
                }
                when {
                    entry.isDirectory -> outFile.mkdirs()
                    entry.isSymbolicLink -> {
                        outFile.parentFile?.mkdirs()
                        if (outFile.exists()) outFile.delete()
                        try { Os.symlink(entry.linkName, outFile.absolutePath) } catch (_: Exception) {}
                    }
                    else -> {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { out -> tis.copyTo(out) }
                        if ((entry.mode and 0b001001001) != 0) {
                            outFile.setExecutable(true, false)
                        }
                    }
                }
                entry = tis.nextTarEntry
            }
        }
    }

    private fun buildProotProcess(shellCmd: String, extraEnv: Map<String, String> = emptyMap()): ProcessBuilder {
        val tmpDir = File(context.cacheDir, "proot-tmp").apply { mkdirs() }
    val pb = ProcessBuilder(
                    prootBinary.absolutePath,
                                "--link2symlink",
                                            "-r", alpineDir.absolutePath,
                                                        "-0",
                                                                    "-w", "/root",
                                                                                "-b", "/dev",
                                                                                            "-b", "/proc",
                                                                                                        "-b", "/sys",
                                                                                                                    "/bin/sh", "-c", shellCmd
    )
            pb.environment()["PROOT_TMP_DIR"] = tmpDir.absolutePath
                    pb.environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
                            if (prootLoader.exists()) {
                                            pb.environment()["PROOT_LOADER"] = prootLoader.absolutePath
                            }
                            
        pb.environment()["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        pb.environment()["HOME"] = "/root"
        extraEnv.forEach { (k, v) -> pb.environment()[k] = v }
        pb.redirectErrorStream(true)
        return pb
    }

    private fun runProotCommand(cmd: String): Int {
        val process = buildProotProcess(cmd).start()
        BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                log(line!!)
            }
        }
        return process.waitFor()
    }

    private fun findFreePort(startPort: Int = 4001): Int {
        for (p in startPort..4100) {
            try {
                ServerSocket(p).use { return p }
            } catch (_: Exception) {}
        }
        return startPort
    }

    @Synchronized
    fun loadApps(): JSONArray {
        if (!appsDbFile.exists()) return JSONArray()
        return try { JSONArray(appsDbFile.readText()) } catch (_: Exception) { JSONArray() }
    }

    @Synchronized
    private fun saveApps(arr: JSONArray) {
        appsDbFile.writeText(arr.toString(2))
        onAppsChanged?.invoke()
    }
fun getAppsJson(): String {
            val arr = loadApps()
                    for (i in 0 until arr.length()) {
                                    val obj = arr.getJSONObject(i)
                                                val id = obj.getString("id")
                                                            val proc = runningProcesses[id]
                                                                        val alive = proc != null && proc.isAlive
                                                                                    obj.put("status", if (alive) "RUNNING" else "STOPPED")
                                                                                                obj.put("startedAt", if (alive) (appStartTimes[id] ?: 0L) else 0L)
                    }
                            return arr.toString()
}

    fun deployApp(name: String, repoUrl: String, startCmd: String, envVars: String = "") {
                scope.launch {
                                if (!prootBinary.exists() || !File(alpineDir, "usr/bin/node").exists()) {
                                                    log("[ERROR] Pehle Server tab se Runtime Setup complete karein (libproot.so + Node.js required).")
                                                                    return@launch
                                }
                                            val id = UUID.randomUUID().toString().take(8)
                                                        val safeName = name.ifBlank { "app-$id" }.replace(Regex("[^a-zA-Z0-9_-]"), "-")
                                                                    val port = findFreePort(4001)
                                                                                val cmdToRun = startCmd.ifBlank { "npm start" }

                                                                                            val record = JSONObject().apply {
                                                                                                                put("id", id)
                                                                                                                                put("name", safeName)
                                                                                                                                                put("repoUrl", repoUrl.trim())
                                                                                                                                                                put("startCmd", cmdToRun)
                                                                                                                                                                                put("envVars", envVars.trim())
                                                                                                                                                                                                put("port", port)
                                                                                                                                                                                                                put("status", "BUILDING")
                                                                                            }
                                                                                            
                                
            

                
                                                                            
            val all = loadApps().apply { put(record) }
            saveApps(all)

            log("[$safeName] Cloning $repoUrl ...")
            val appDirInLinux = "/root/apps/$id"
            val buildCmd = "mkdir -p /root/apps && rm -rf $appDirInLinux && git clone --depth 1 '${repoUrl.trim()}' $appDirInLinux && cd $appDirInLinux && if [ -f package.json ]; then npm install --omit=dev; fi"
            val exit = runProotCommand(buildCmd)

            if (exit != 0) {
                log("[$safeName] Deploy failed (exit $exit).")
                updateAppStatus(id, "FAILED")
                return@launch
            }

            log("[$safeName] Build success! Starting on port $port...")
            startExistingApp(id)
        }
    }
fun redeployApp(id: String) {
            scope.launch {
                            val obj = findAppById(id) ?: return@launch
                                        val name = obj.getString("name")
                                                    stopAppInternal(id)
                                                                updateAppStatus(id, "BUILDING")
                                                                            log("[$name] Pulling latest commit from GitHub...")
                                                                                        val cmd = "cd /root/apps/$id && git pull && if [ -f package.json ]; then npm install --omit=dev; fi"
                                                                                                    val exit = runProotCommand(cmd)
                                                                                                                if (exit != 0) {
                                                                                                                                    log("[$name] Redeploy failed (exit $exit).")
                                                                                                                                                    updateAppStatus(id, "FAILED")
                                                                                                                                                                    return@launch
                                                                                                                }
                                                                                                                            log("[$name] Updated! Restarting...")
                                                                                                                                        startExistingApp(id)
            }
}

    fun startExistingApp(id: String) {
                scope.launch {
                                stopAppInternal(id)
                                            val obj = findAppById(id) ?: return@launch
                                                        val name = obj.getString("name")
                                                                    val port = obj.getInt("port")
                                                                                val startCmd = obj.getString("startCmd")
                                                                                            val envString = obj.optString("envVars", "")
                                                                                                        val oldDbUri = obj.optString("dbUri", "")

                                                                                                                    try {
                                                                                                                                        val envMap = mutableMapOf("PORT" to port.toString())
                                                                                                                                                        if (oldDbUri.isNotEmpty()) {
                                                                                                                                                                                envMap["MONGO_URI"] = oldDbUri
                                                                                                                                                                                                    envMap["DATABASE_URL"] = oldDbUri
                                                                                                                                                        }
                                                                                                                                                                        if (envString.isNotEmpty()) {
                                                                                                                                                                                                envString.lines().forEach { line ->
                                                                                                                                                                                                                        val clean = line.trim()
                                                                                                                                                                                                                                                if (clean.isNotEmpty() && !clean.startsWith("#") && clean.contains("=")) {
                                                                                                                                                                                                                                                                                val key = clean.substringBefore("=").trim()
                                                                                                                                                                                                                                                                                                            val value = clean.substringAfter("=").trim()
                                                                                                                                                                                                                                                                                                                                        if (key.isNotEmpty()) envMap[key] = value
                                                                                                                                                                                                                                                }
                                                                                                                                                                                                }
                                                                                                                                                                        }

                                                                                                                                                                                        val cmd = "cd /root/apps/$id && PORT=$port $startCmd"
                                                                                                                                                                                                        val proc = buildProotProcess(cmd, envMap).start()

                                                                                                                                                                                                                        runningProcesses[id] = proc
                                                                                                                                                                                                                                        appStartTimes[id] = System.currentTimeMillis()
                                                                                                                                                                                                                                                        updateAppStatus(id, "RUNNING")
                                                                                                                                                                                                                                                                        log("[$name] Live on http://${SystemStats.getLocalIpAddress()}:$port")

                                                                                                                                                                                                                                                                                        BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                                                                                                                                                                                                                                                                                                            var line: String?
                                                                                                                                                                                                                                                                                                                                while (reader.readLine().also { line = it } != null) {
                                                                                                                                                                                                                                                                                                                                                            log("[$name] $line")
                                                                                                                                                                                                                                                                                                                                }
                                                                                                                                                                                                                                                                                        }
                                                                                                                                                                                                                                                                                                        proc.waitFor()
                                                                                                                                                                                                                                                                                                                        runningProcesses.remove(id)
                                                                                                                                                                                                                                                                                                                                        appStartTimes.remove(id)
                                                                                                                                                                                                                                                                                                                                                        updateAppStatus(id, "STOPPED")
                                                                                                                                                                                                                                                                                                                                                                        log("[$name] Stopped.")
                                                                                                                    } catch (e: Exception) {
                                                                                                                                        runningProcesses.remove(id)
                                                                                                                                                        appStartTimes.remove(id)
                                                                                                                                                                        updateAppStatus(id, "STOPPED")
                                                                                                                                                                                        log("[$name] Error: ${e.message}")
                                                                                                                    }
                }
    }
    fun stopApp(id: String) {
        scope.launch {
            stopAppInternal(id)
            updateAppStatus(id, "STOPPED")
            log("[APP $id] Stopped by user.")
        }
    }

    private fun stopAppInternal(id: String) {
                appStartTimes.remove(id)
                        runningProcesses.remove(id)?.let { proc ->
                                    try { proc.destroy() } catch (_: Exception) {}
                                                try { proc.destroyForcibly() } catch (_: Exception) {}
                        }
    }                                             
    fun deleteApp(id: String) {
        scope.launch {
            stopAppInternal(id)
            File(alpineDir, "root/apps/$id").deleteRecursively()
            val arr = loadApps()
            val updated = JSONArray()
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                if (item.getString("id") != id) updated.put(item)
            }
            saveApps(updated)
            log("[APP $id] Deleted.")
        }
    }

fun startTunnel(port: Int) {
            scope.launch {
                            stopTunnelInternal()
                                        if (!cloudflaredBinary.exists()) {
                                                            log("[TUNNEL] cloudflared binary missing in APK.")
                                                                            return@launch
                                        }
                                                    try {
                                                                        log("[TUNNEL] Starting Cloudflare public link for port $port...")
                                                                                        val resolvFile = File(context.cacheDir, "resolv.conf").apply {
                                                                                                                writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
                                                                                        }
                                                                                                        val pb = if (prootBinary.exists() && prootBinary.canExecute()) {
                                                                                                                                val tmpDir = File(context.cacheDir, "proot-tmp").apply { mkdirs() }
                                                                                                                                                    ProcessBuilder(
                                                                                                                                                                                prootBinary.absolutePath,
                                                                                                                                                                                                        "-b", "${resolvFile.absolutePath}:/etc/resolv.conf",
                                                                                                                                                                                                                                cloudflaredBinary.absolutePath,
                                                                                                                                                                                                                                                        "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:$port"
                                                                                                                                                    ).apply {
                                                                                                                                                            environment()["PROOT_TMP_DIR"] = tmpDir.absolutePath
                                                                                                                                                                environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
                                                                                                                                                                    if (prootLoader.exists()) {
                                                                                                                                                                                environment()["PROOT_LOADER"] = prootLoader.absolutePath
                                                                                                                                                                    }
                                                                                                                                                    }
                                                                                                                                                                    
                                                                                                                                                    
                                                                                                        } else {
                                                                                                                                ProcessBuilder(
                                                                                                                                                            cloudflaredBinary.absolutePath,
                                                                                                                                                                                    "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:$port"
                                                                                                                                )
                                                                                                        }
                                                                                                                        pb.redirectErrorStream(true)
                                                                                                                                        val proc = pb.start()
                                                                                                                                                        tunnelProcess = proc
                                                                                                                                                                        val urlRegex = Regex("https://[a-zA-Z0-9-]+\\.trycloudflare\\.com")

                                                                                                                                                                                        BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                                                                                                                                                                                                            var line: String?
                                                                                                                                                                                                                                while (reader.readLine().also { line = it } != null) {
                                                                                                                                                                                                                                                            val txt = line!!
                                                                                                                                                                                                                                                                                    val match = urlRegex.find(txt)
                                                                                                                                                                                                                                                                                                            if (match != null) {
                                                                                                                                                                                                                                                                                                                                            log("[PUBLIC_URL] ${match.value}")
                                                                                                                                                                                                                                                                                                            } else {
                                                                                                                                                                                                                                                                                                                                            log("[TUNNEL] $txt")
                                                                                                                                                                                                                                                                                                            }
                                                                                                                                                                                                                                }
                                                                                                                                                                                        }
                                                                                                                                                                                                        proc.waitFor()
                                                                                                                                                                                                                        tunnelProcess = null
                                                                                                                                                                                                                                        log("[TUNNEL] Public tunnel stopped.")
                                                    } catch (e: Exception) {
                                                                        tunnelProcess = null
                                                                                        log("[TUNNEL ERROR] ${e.message}")
                                                    }
            }
}

    fun stopTunnel() {
                scope.launch {
                                stopTunnelInternal()
                                            log("[PUBLIC_URL] OFF")
                                                        log("[TUNNEL] Stopped by user.")
                }
    }

        private fun stopTunnelInternal() {
                    tunnelProcess?.let { proc ->
                                try { proc.destroy() } catch (_: Exception) {}
                                            try { proc.destroyForcibly() } catch (_: Exception) {}
                                                    }
                                                            tunnelProcess = null
        }

            fun stopAll() {
                        stopTunnelInternal()
                                runningProcesses.keys.toList().forEach { stopAppInternal(it) }
            }
        
    

    private fun findAppById(id: String): JSONObject? {
        val arr = loadApps()
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            if (item.getString("id") == id) return item
        }
        return null
    }

    @Synchronized
    private fun updateAppStatus(id: String, status: String) {
        val arr = loadApps()
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            if (item.getString("id") == id) {
                item.put("status", status)
                break
            }
        }
        saveApps(arr)
    }
}
