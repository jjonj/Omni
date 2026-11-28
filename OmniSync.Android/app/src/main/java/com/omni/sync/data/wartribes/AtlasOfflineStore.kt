package com.omni.sync.data.wartribes

import android.content.Context
import android.util.AtomicFile
import android.webkit.CookieManager
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * An immutable local Atlas snapshot: a complete, validated archive becomes visible
 * in one atomic pointer update. Downloads never mutate the snapshot a reader is using.
 * The only network access is [sync], and it is never needed to open [current].
 */
class AtlasOfflineStore(context: Context) {
    private val root = File(context.filesDir, "wartribes-atlas")
    private val snapshots = File(root, "snapshots")
    private val pointer = File(root, "current.json")
    private val readers = mutableSetOf<String>()

    init { snapshots.mkdirs() }

    data class Snapshot(val id: String, val directory: File, val savedAt: Long, val etag: String?)

    @Synchronized fun pin(snapshot: Snapshot) { readers += snapshot.id }
    @Synchronized fun unpin(snapshot: Snapshot) { readers -= snapshot.id }

    @Synchronized fun clear() {
        // Open readers may still have file streams; callers should switch tabs first.
        root.deleteRecursively()
        snapshots.mkdirs()
    }

    @Synchronized
    fun current(): Snapshot? {
        return runCatching {
            val json = JSONObject(AtomicFile(pointer).openRead().bufferedReader().use { it.readText() })
            val id = json.getString("id")
            if (!id.matches(Regex("[a-f0-9-]{36}"))) return null
            val dir = File(snapshots, id)
            if (!isComplete(dir)) return null
            Snapshot(id, File(dir, "atlas"), json.getLong("savedAt"),
                json.optString("etag").takeIf { it.isNotEmpty() })
        }.getOrNull()
    }

    /**
     * Migrate an already downloaded read-through cache without requiring Internet.
     * This allows people who saved Atlas in earlier Android builds to open it after upgrading.
     */
    @Synchronized
    fun importLegacy(hubBase: String): Snapshot? {
        current()?.let { return it }
        val legacy = File(root.parentFile, "wartribes-cache")
        if (!legacy.isDirectory) return null
        val prefix = toolBase(hubBase) + "DevelopmentDashboard/atlas/"
        val stage = File(snapshots, UUID.randomUUID().toString())
        var imported = 0
        try {
            legacy.listFiles { f -> f.name.endsWith(".json") }?.forEach { meta ->
                val url = runCatching { JSONObject(meta.readText()).optString("url") }.getOrNull() ?: return@forEach
                if (!url.startsWith(prefix)) return@forEach
                val relative = url.removePrefix(prefix)
                if (!validPath(relative)) return@forEach
                val body = File(legacy, meta.name.removeSuffix(".json") + ".bin")
                if (!body.isFile || body.length() > MAX_FILE) return@forEach
                val out = File(stage, "atlas/$relative")
                out.parentFile?.mkdirs()
                body.copyTo(out, overwrite = true)
                imported++
            }
            if (imported < 40 || !isComplete(stage)) {
                stage.deleteRecursively()
                return null
            }
            return commit(stage, null)
        } catch (_: IOException) {
            stage.deleteRecursively()
            return null
        }
    }

    /**
     * Conditional download: the server returns 304 for an unchanged Atlas.
     * No destructive cache clears, and failed network/auth/ZIP requests retain
     * the previous fully readable snapshot.
     */
    @Synchronized
    fun sync(hubBase: String, progress: (String) -> Unit = {}): Result<Snapshot> = runCatching {
        val before = current()
        val conn = URL(toolBase(hubBase) + "dashboard/api/atlas-offline.zip")
            .openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 10_000
            conn.readTimeout = 90_000
            conn.setRequestProperty("Accept", "application/zip")
            before?.etag?.let { conn.setRequestProperty("If-None-Match", it) }
            CookieManager.getInstance().getCookie(conn.url.toString())?.let {
                conn.setRequestProperty("Cookie", it)
            }
            if (conn.responseCode == HttpURLConnection.HTTP_NOT_MODIFIED && before != null) return@runCatching before
            if (conn.responseCode != HttpURLConnection.HTTP_OK ||
                !conn.contentType.orEmpty().startsWith("application/zip", ignoreCase = true))
                throw IOException("Atlas download unavailable (HTTP ${conn.responseCode}). Sign in to the Hub online.")
            if (conn.contentLengthLong > MAX_TOTAL) throw IOException("Atlas download exceeds storage limit")

            val expectedFiles = conn.getHeaderField("X-Atlas-File-Count")?.toIntOrNull()?.minus(1)
            val stage = File(snapshots, UUID.randomUUID().toString())
            var files = 0
            var total = 0L
            try {
                ZipInputStream(conn.inputStream.buffered()).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val name = entry.name
                        if (entry.isDirectory) { zip.closeEntry(); continue }
                        // Archive includes DevelopmentDashboard/index.html for the legacy cache.
                        if (name == "DevelopmentDashboard/index.html") { zip.closeEntry(); continue }
                        val prefix = "DevelopmentDashboard/atlas/"
                        if (!name.startsWith(prefix)) throw IOException("Unexpected archive member")
                        val relative = name.removePrefix(prefix)
                        if (!validPath(relative)) throw IOException("Invalid Atlas archive path")
                        if (++files > MAX_FILES) throw IOException("Too many Atlas files")
                        val output = File(stage, "atlas/$relative")
                        output.parentFile?.mkdirs()
                        FileOutputStream(output).use { sink ->
                            val buffer = ByteArray(32 * 1024)
                            var fileBytes = 0L
                            while (true) {
                                val n = zip.read(buffer)
                                if (n < 0) break
                                fileBytes += n
                                total += n
                                if (fileBytes > MAX_FILE || total > MAX_TOTAL)
                                    throw IOException("Atlas archive exceeds storage limit")
                                sink.write(buffer, 0, n)
                            }
                        }
                        zip.closeEntry()
                        if (files % 40 == 0) progress("Saving Atlas: $files files")
                    }
                }
                if (files < 40 || !isComplete(stage) || (expectedFiles != null && files != expectedFiles))
                    throw IOException("Atlas archive is incomplete")
                progress("Atlas saved: $files files")
                commit(stage, conn.getHeaderField("ETag"))
            } catch (e: Exception) {
                stage.deleteRecursively()
                throw e
            }
        } finally { conn.disconnect() }
    }

    private fun commit(stage: File, etag: String?): Snapshot {
        val id = stage.name
        val now = System.currentTimeMillis()
        val content = JSONObject().put("id", id).put("savedAt", now)
            .put("etag", etag ?: "").toString().toByteArray(Charsets.UTF_8)
        val atomic = AtomicFile(pointer)
        val output = atomic.startWrite()
        try {
            output.write(content)
            atomic.finishWrite(output)
        } catch (e: Exception) {
            atomic.failWrite(output)
            throw IOException("Could not activate the Atlas snapshot", e)
        }
        // Keep the previous snapshot while any existing WebView can still be reading it.
        // Garbage collect old unused snapshots only on a later sync, never the active one.
        snapshots.listFiles()?.filter { it.isDirectory && it.name != id && it.name !in readers }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(2)?.forEach { it.deleteRecursively() }
        return Snapshot(id, File(stage, "atlas"), now, etag)
    }

    private fun isComplete(stage: File): Boolean = REQUIRED.all { File(stage, "atlas/$it").isFile }

    private fun validPath(path: String): Boolean =
        path.isNotBlank() && !path.startsWith("/") && '\\' !in path &&
        path.split('/').all { it.isNotEmpty() && it != "." && it != ".." && !it.startsWith(".") }

    companion object {
        private val REQUIRED = listOf("magazine.html", "map.html", "atlas.css",
            "engine/load.js", "engine/core.js", "chapters/index.js")
        private const val MAX_FILES = 2000
        private const val MAX_FILE = 40L * 1024 * 1024
        private const val MAX_TOTAL = 250L * 1024 * 1024
        fun toolBase(hubBase: String): String =
            hubBase.trimEnd('/') + "/gateway/tools/wartribes-development-dashboard/"
    }
}
