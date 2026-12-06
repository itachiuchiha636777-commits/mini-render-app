package com.minirender.app

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class StaticServer(
    private val context: Context,
    port: Int
) : NanoHTTPD(port) {

    @Volatile
    var sharedTreeUri: Uri? = null

    override fun serve(session: IHTTPSession): Response {
        val uriPath = session.uri ?: "/"

        // 1. Health check endpoint
        if (uriPath == "/api/health") {
            return newFixedLengthResponse(Response.Status.OK, "application/json", """{"status":"ok","engine":"MiniRender"}""")
        }

        // 2. Built-in Reverse Proxy: /proxy/<port>/... -> http://127.0.0.1:<port>/...
        if (uriPath.startsWith("/proxy/")) {
            return handleReverseProxy(session, uriPath)
        }

        // 3. Static Folder / Files Sharing
        val treeUri = sharedTreeUri
        if (treeUri != null) {
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
            if (rootDoc != null && rootDoc.exists()) {
                return serveDocumentTree(rootDoc, uriPath)
            }
        }

        // 4. Default Local Sites folder fallback
        val defaultDir = File(context.filesDir, "sites").apply { mkdirs() }
        val indexFile = File(defaultDir, "index.html")
        if (!indexFile.exists()) {
            indexFile.writeText(
                """<!DOCTYPE html><html><body style="background:#0a0f14;color:#10b981;font-family:monospace;padding:24px;">
                <h2>Mini-Render Mobile Server Active</h2>
                <p style="color:#cbd5e1;">Files tab se koi bhi folder publish karein ya Deploy tab se Node.js app chalayein.</p>
                </body></html>"""
            )
        }
        return serveLocalFile(defaultDir, uriPath)
    }

    private fun handleReverseProxy(session: IHTTPSession, uriPath: String): Response {
        val parts = uriPath.removePrefix("/proxy/").split("/", limit = 2)
        val targetPort = parts.getOrNull(0)?.toIntOrNull()
            ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, "text/plain", "Invalid proxy port")
        val subPath = "/" + (parts.getOrNull(1) ?: "")
        val query = session.queryParameterString?.let { "?$it" } ?: ""
        val targetUrl = "http://127.0.0.1:$targetPort$subPath$query"

        return try {
            val conn = URL(targetUrl).openConnection() as HttpURLConnection
            conn.requestMethod = session.method.name
            conn.connectTimeout = 5000
            conn.readTimeout = 10000
            conn.instanceFollowRedirects = false

            if (session.method == Method.POST || session.method == Method.PUT) {
                conn.doOutput = true
                val bodyMap = HashMap<String, String>()
                session.parseBody(bodyMap)
                val postData = bodyMap["postData"] ?: ""
                conn.outputStream.use { it.write(postData.toByteArray()) }
            }

            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else (conn.errorStream ?: ByteArrayInputStream(ByteArray(0)))
            val bytes = stream.readBytes()
            val contentType = conn.contentType ?: "text/html"
            val status = Response.Status.lookup(code) ?: Response.Status.OK
            newFixedLengthResponse(status, contentType, ByteArrayInputStream(bytes), bytes.size.toLong())
        } catch (e: Exception) {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", "App on port $targetPort unreachable: ${e.message}")
        }
    }

    private fun serveDocumentTree(root: DocumentFile, uriPath: String): Response {
        val cleanPath = uriPath.trim('/')
        var current: DocumentFile = root

        if (cleanPath.isNotEmpty()) {
            for (segment in cleanPath.split('/')) {
                val next = current.findFile(segment)
                if (next == null) {
                    return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "404 Not Found: $uriPath")
                }
                current = next
            }
        }

        if (current.isDirectory) {
            val idx = current.findFile("index.html")
            if (idx != null && idx.isFile) {
                return streamDocumentFile(idx)
            }
            val listHtml = StringBuilder(
                """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
                <style>body{background:#0a0f14;color:#e2e8f0;font-family:monospace;padding:16px}
                a{display:block;padding:12px;margin:6px 0;background:#111921;color:#38bdf8;text-decoration:none;border-radius:8px;border:1px solid #1e293b}
                </style></head><body><h3>Folder: /${cleanPath}</h3>"""
            )
            if (cleanPath.isNotEmpty()) {
                val parent = cleanPath.substringBeforeLast("/", "")
                listHtml.append("""<a href="/$parent">.. (Back)</a>""")
            }
            current.listFiles().sortedBy { it.name ?: "" }.forEach { child ->
                val name = child.name ?: return@forEach
                val href = if (cleanPath.isEmpty()) "/$name" else "/$cleanPath/$name"
                val tag = if (child.isDirectory) "[DIR] " else "[FILE] "
                listHtml.append("""<a href="$href">$tag$name</a>""")
            }
            listHtml.append("</body></html>")
            return newFixedLengthResponse(Response.Status.OK, "text/html", listHtml.toString())
        }

        return streamDocumentFile(current)
    }

    private fun streamDocumentFile(doc: DocumentFile): Response {
        val input = context.contentResolver.openInputStream(doc.uri)
            ?: return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", "Unable to read file")
        val ext = (doc.name ?: "").substringAfterLast('.', "").lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        return newChunkedResponse(Response.Status.OK, mime, input)
    }

    private fun serveLocalFile(root: File, uriPath: String): Response {
        val target = if (uriPath == "/" || uriPath.isEmpty()) File(root, "index.html") else File(root, uriPath.trimStart('/'))
        if (!target.exists() || !target.isFile) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "404 Not Found")
        }
        val ext = target.extension.lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "text/html"
        return newChunkedResponse(Response.Status.OK, mime, target.inputStream())
    }
}
