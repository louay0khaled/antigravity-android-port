package com.louay.agyport

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * Downloads, verifies and runs the official Google Antigravity CLI
 * android_arm64 build (Bionic) directly on the phone — no Termux, no proot.
 *
 * The binary only links against liblog/libc/libm/libdl, all present on every
 * ARM64 Android device. Verified against the official manifest + SHA-512.
 */
object AgyEngine {
    private const val TAG = "AgyEngine"

    const val MANIFEST_URL =
        "https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/android_arm64.json"
    const val DASHBOARD_URL = "https://antigravity.google.com"

    private const val PREFS = "agyport"
    private const val KEY_VERSION = "engine_version"

    data class ReleaseInfo(val version: String, val url: String, val sha512: String)

    fun engineDir(context: Context): File = File(context.filesDir, "bin").apply { mkdirs() }
    fun engineFile(context: Context): File = File(engineDir(context), "antigravity")
    fun homeDir(context: Context): File = File(context.filesDir, "home").apply { mkdirs() }

    fun workspaceDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "workspace").apply { mkdirs() }
    }

    fun logFile(context: Context): File = File(context.filesDir, "agy.log")

    fun isInstalled(context: Context): Boolean =
        engineFile(context).let { it.exists() && it.canExecute() }

    fun installedVersion(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_VERSION, null)

    fun appendLog(context: Context, line: String) {
        try {
            val f = logFile(context)
            if (f.exists() && f.length() > 1024 * 1024) {
                val bytes = f.readBytes()
                f.writeBytes(bytes.copyOfRange(maxOf(0, bytes.size - 512 * 1024), bytes.size))
            }
            val ts = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
                .format(java.util.Date())
            f.appendText("[$ts] $line\n")
        } catch (e: Exception) {
            Log.w(TAG, "log write failed", e)
        }
    }

    fun readLogTail(context: Context, maxLines: Int = 200): String {
        return try {
            val f = logFile(context)
            if (!f.exists()) return "(empty log)"
            f.readLines().takeLast(maxLines).joinToString("\n")
        } catch (e: Exception) {
            "Could not read log: ${e.message}"
        }
    }

    @Throws(IOException::class)
    fun fetchManifest(): ReleaseInfo {
        val conn = URL(MANIFEST_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = 20000
        conn.readTimeout = 20000
        conn.connect()
        if (conn.responseCode != 200) throw IOException("Manifest HTTP ${conn.responseCode}")
        val json = JSONObject(conn.inputStream.bufferedReader().readText())
        return ReleaseInfo(
            version = json.getString("version"),
            url = json.getString("url"),
            sha512 = json.getString("sha512")
        )
    }

    /** Downloads the official engine, verifies SHA-512, extracts it. Returns version. */
    @Throws(IOException::class)
    fun installEngine(context: Context, onProgress: (String) -> Unit): String {
        onProgress("Fetching release manifest…")
        val release = fetchManifest()
        onProgress("Latest engine: ${release.version}")
        val tmp = File(context.cacheDir, "agy.tar.gz")
        downloadFile(release.url, tmp, onProgress)
        onProgress("Verifying SHA-512…")
        val actual = sha512Hex(tmp)
        if (!actual.equals(release.sha512, ignoreCase = true)) {
            tmp.delete()
            throw IOException("SHA-512 mismatch! Download rejected.")
        }
        onProgress("Checksum OK. Extracting…")
        extractTarGz(tmp, engineDir(context))
        tmp.delete()
        val bin = engineFile(context)
        try {
            android.system.Os.chmod(bin.absolutePath, 493) // 0755
        } catch (e: Exception) {
            Runtime.getRuntime().exec(arrayOf("chmod", "755", bin.absolutePath)).waitFor()
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_VERSION, release.version).apply()
        appendLog(context, "Engine ${release.version} installed.")
        return release.version
    }

    private fun downloadFile(url: String, dest: File, onProgress: (String) -> Unit) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20000
        conn.readTimeout = 60000
        conn.connect()
        if (conn.responseCode != 200) throw IOException("Download HTTP ${conn.responseCode}")
        val total = conn.contentLengthLong
        var read = 0L
        var lastPct = -1
        conn.inputStream.use { input ->
            FileOutputStream(dest).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    read += n
                    if (total > 0) {
                        val pct = (read * 100 / total).toInt()
                        if (pct != lastPct && pct % 5 == 0) {
                            lastPct = pct
                            onProgress("Downloading… $pct% (${read / 1024 / 1024} MB)")
                        }
                    }
                }
            }
        }
    }

    fun sha512Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-512")
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Process builder with a proper HOME/TMPDIR and the workspace as cwd. */
    fun processBuilder(context: Context, args: List<String>): ProcessBuilder {
        val pb = ProcessBuilder(listOf(engineFile(context).absolutePath) + args)
        val env = pb.environment()
        env["HOME"] = homeDir(context).absolutePath
        env["TMPDIR"] = context.cacheDir.absolutePath
        env["TERM"] = "xterm-256color"
        pb.directory(workspaceDir(context))
        pb.redirectErrorStream(true)
        return pb
    }

    /** Runs a short command and returns (exitCode, output). -1 exit = timeout. */
    fun runShort(context: Context, args: List<String>, timeoutMs: Long = 30000): Pair<Int, String> {
        val proc = processBuilder(context, args).start()
        val out = StringBuilder()
        val reader = Thread {
            try {
                proc.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(out) { out.appendLine(line) }
                }
            } catch (_: Exception) {
            }
        }
        reader.isDaemon = true
        reader.start()
        // Manual wait loop (waitFor(timeout, unit) needs API 26+; minSdk is 24).
        val deadline = System.currentTimeMillis() + timeoutMs
        var finished = false
        while (System.currentTimeMillis() < deadline) {
            try {
                proc.exitValue()
                finished = true
                break
            } catch (_: IllegalThreadStateException) {
                Thread.sleep(100)
            }
        }
        if (!finished) {
            proc.destroy()
            return -1 to out.toString()
        }
        reader.join(2000)
        return proc.exitValue() to out.toString()
    }

    // ---- minimal tar.gz extraction ----

    @Throws(IOException::class)
    fun extractTarGz(archive: File, destDir: File) {
        GZIPInputStream(FileInputStream(archive).buffered()).use { gz ->
            val header = ByteArray(512)
            var pendingLongName: String? = null
            while (true) {
                var off = 0
                while (off < 512) {
                    val n = gz.read(header, off, 512 - off)
                    if (n < 0) return
                    off += n
                }
                if (header.all { it == 0.toByte() }) return // end of archive
                val name = pendingLongName ?: readCString(header, 0, 100)
                pendingLongName = null
                val sizeStr = readCString(header, 124, 12).trim()
                val size = if (sizeStr.isEmpty()) 0L else sizeStr.toLong(8)
                val type = header[156].toInt().toChar()
                val dataBlocks = ((size + 511) / 512).toInt()
                val dataBytes = dataBlocks * 512L
                when (type) {
                    'L' -> {
                        val nameBytes = ByteArray(size.toInt())
                        readFully(gz, nameBytes)
                        pendingLongName = String(nameBytes, Charsets.UTF_8).trimEnd('\u0000')
                        skipBytes(gz, dataBytes - size)
                    }
                    'x', 'g' -> skipBytes(gz, dataBytes)
                    '5' -> {
                        File(destDir, safeName(name)).mkdirs()
                        skipBytes(gz, dataBytes)
                    }
                    '0', '\u0000' -> {
                        val out = File(destDir, safeName(name))
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { fos ->
                            copyBounded(gz, fos, size)
                        }
                        skipBytes(gz, dataBytes - size)
                    }
                    else -> skipBytes(gz, dataBytes)
                }
            }
        }
    }

    private fun readCString(buf: ByteArray, off: Int, len: Int): String {
        var end = off
        while (end < off + len && buf[end] != 0.toByte()) end++
        return String(buf, off, end - off, Charsets.UTF_8)
    }

    private fun readFully(input: InputStream, buf: ByteArray) {
        var off = 0
        var remaining = buf.size
        while (remaining > 0) {
            val n = input.read(buf, off, remaining)
            if (n < 0) throw EOFException("Unexpected end of archive")
            off += n
            remaining -= n
        }
    }

    private fun skipBytes(input: InputStream, count: Long) {
        var remaining = count
        val buf = ByteArray(8192)
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) return
            remaining -= n
        }
    }

    private fun copyBounded(input: InputStream, out: FileOutputStream, size: Long) {
        var remaining = size
        val buf = ByteArray(64 * 1024)
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) throw EOFException("Unexpected end of archive")
            out.write(buf, 0, n)
            remaining -= n
        }
    }

    private fun safeName(name: String): String =
        name.trimStart('/').split('/')
            .filter { it != ".." && it.isNotEmpty() }
            .joinToString("/")
}
