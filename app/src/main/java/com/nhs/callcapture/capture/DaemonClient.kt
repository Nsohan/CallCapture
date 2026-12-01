package com.nhs.callcapture.capture

import android.content.Context
import com.nhs.callcapture.CallCaptureApp
import com.nhs.callcapture.Prefs
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class DaemonPing(
    val version: Int,
    val uid: Int,
    val pid: Int,
    val state: String,
    val telephonyState: String,
    val telephonyCallback: Boolean,
    val audioMode: Int,
    val managedCall: String,
    val autoEnabled: Boolean,
    val recording: Boolean,
    val activeId: String,
    val voiceCallDiag: String,
    val audioPolicyDiag: String,
    val micDiag: String,
    val activeVoip: String
)

data class DaemonStatus(
    val state: String,
    val telephonyState: String,
    val audioMode: Int,
    val managedCall: String,
    val autoEnabled: Boolean,
    val recording: Boolean,
    val activeId: String,
    val recMode: String,
    val pkg: String,
    val durationSec: Long
)

data class StagedRecording(
    val id: String,
    val mode: String,
    val pkg: String,
    val format: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val createdAtMs: Long
)

class DaemonClient(
    private val context: Context,
    private val prefs: Prefs = (context.applicationContext as? CallCaptureApp)?.prefs ?: Prefs(context)
) {

    fun ping(): DaemonPing? = runCatching {
        withSession { reader, out ->
            writeLine(out, "PING")
            val resp = readLineUtf8(reader) ?: return@withSession null
            if (!resp.startsWith("OK ")) return@withSession null
            val kv = parseKv(resp.removePrefix("OK "))
            DaemonPing(
                version = kv["version"]?.toIntOrNull() ?: 1,
                uid = kv["uid"]?.toIntOrNull() ?: -1,
                pid = kv["pid"]?.toIntOrNull() ?: -1,
                state = kv["state"] ?: "UNKNOWN",
                telephonyState = kv["tel"] ?: "IDLE",
                telephonyCallback = kv["telCallback"]?.toBooleanStrictOrNull() ?: false,
                audioMode = kv["audioMode"]?.toIntOrNull() ?: 0,
                managedCall = kv["managed"] ?: "null",
                autoEnabled = kv["autoEnabled"]?.toBooleanStrictOrNull() ?: false,
                recording = kv["recording"]?.toBooleanStrictOrNull() ?: false,
                activeId = kv["activeId"] ?: "none",
                voiceCallDiag = percentDecode(kv["voiceCall"] ?: "unknown"),
                audioPolicyDiag = percentDecode(kv["audioPolicy"] ?: "unknown"),
                micDiag = percentDecode(kv["mic"] ?: "unknown"),
                activeVoip = percentDecode(kv["activeVoip"] ?: "")
            )
        }
    }.getOrNull()

    fun status(): DaemonStatus? = runCatching {
        withSession { reader, out ->
            writeLine(out, "STATUS")
            val resp = readLineUtf8(reader) ?: return@withSession null
            if (!resp.startsWith("OK ")) return@withSession null
            val kv = parseKv(resp.removePrefix("OK "))
            DaemonStatus(
                state = kv["state"] ?: "IDLE",
                telephonyState = kv["tel"] ?: "IDLE",
                audioMode = kv["audioMode"]?.toIntOrNull() ?: 0,
                managedCall = kv["managed"] ?: "null",
                autoEnabled = kv["autoEnabled"]?.toBooleanStrictOrNull() ?: false,
                recording = kv["recording"]?.toBooleanStrictOrNull() ?: false,
                activeId = kv["activeId"] ?: "none",
                recMode = kv["recMode"] ?: "none",
                pkg = percentDecode(kv["pkg"] ?: "none"),
                durationSec = kv["duration"]?.toLongOrNull() ?: 0L
            )
        }
    }.getOrNull()

    fun syncConfig(): Boolean = runCatching {
        withSession { reader, out ->
            val component = "${context.packageName}/.capture.CallMonitorService"
            val pkgs = prefs.enabledVoipPackages.joinToString(",")
            val cmd = buildString {
                append("CONFIG")
                append(" enabled=").append(prefs.autoEnabled)
                append(" format=").append(prefs.audioFormat.ext)
                append(" dropSilent=").append(prefs.dropSilent)
                append(" packages=").append(percentEncode(pkgs))
                append(" appComponent=").append(percentEncode(component))
                append(" launchToken=").append(percentEncode(prefs.getLaunchToken()))
            }
            writeLine(out, cmd)
            val resp = readLineUtf8(reader) ?: return@withSession false
            resp.startsWith("OK")
        }
    }.getOrDefault(false)

    fun startRecording(mode: String = "auto", pkg: String = ""): Result<String> = runCatching {
        withSession { reader, out ->
            val cmd = if (pkg.isBlank()) "START $mode" else "START $mode ${percentEncode(pkg)}"
            writeLine(out, cmd)
            val resp = readLineUtf8(reader) ?: throw IOException("EOF from daemon")
            if (!resp.startsWith("OK ")) {
                throw IOException(percentDecode(resp.removePrefix("ERR ")))
            }
            val kv = parseKv(resp.removePrefix("OK "))
            kv["id"] ?: throw IOException("Missing recording id")
        }
    }

    fun stopRecording(): Result<Unit> = runCatching {
        withSession { reader, out ->
            writeLine(out, "STOP")
            val resp = readLineUtf8(reader) ?: throw IOException("EOF from daemon")
            if (!resp.startsWith("OK")) {
                throw IOException(percentDecode(resp.removePrefix("ERR ")))
            }
        }
    }

    fun listRecordings(): List<StagedRecording> = runCatching {
        withSession { reader, out ->
            writeLine(out, "LIST")
            val header = readLineUtf8(reader) ?: return@withSession emptyList()
            if (!header.startsWith("OK ")) return@withSession emptyList()
            val count = header.removePrefix("OK ").trim().toIntOrNull() ?: 0
            val outList = ArrayList<StagedRecording>(count)
            repeat(count) {
                val line = readLineUtf8(reader) ?: return@repeat
                val parts = line.split('|')
                if (parts.size >= 7) {
                    outList.add(
                        StagedRecording(
                            id = parts[0],
                            mode = parts[1],
                            pkg = percentDecode(parts[2]),
                            format = parts[3],
                            sizeBytes = parts[4].toLongOrNull() ?: 0L,
                            durationMs = parts[5].toLongOrNull() ?: 0L,
                            createdAtMs = parts[6].toLongOrNull() ?: 0L
                        )
                    )
                }
            }
            outList
        }
    }.getOrDefault(emptyList())

    fun fetchRecording(id: String, destFile: File): Boolean = runCatching {
        withSession(timeoutMs = 60_000) { input, out ->
            writeLine(out, "FETCH $id")
            val header = readLineUtf8(input) ?: return@withSession false
            if (!header.startsWith("OK ")) return@withSession false
            val expectedBytes = header.removePrefix("OK ").trim().toLongOrNull() ?: return@withSession false
            if (expectedBytes < 0L) return@withSession false

            destFile.parentFile?.mkdirs()
            val buf = ByteArray(16384)
            var remaining = expectedBytes
            FileOutputStream(destFile).use { fos ->
                while (remaining > 0) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n < 0) throw IOException("Truncated FETCH stream ($remaining bytes left)")
                    fos.write(buf, 0, n)
                    remaining -= n
                }
                fos.flush()
            }
            true
        }
    }.getOrDefault(false)

    fun deleteRecording(id: String): Boolean = runCatching {
        withSession { reader, out ->
            writeLine(out, "DELETE $id")
            val resp = readLineUtf8(reader) ?: return@withSession false
            resp.startsWith("OK")
        }
    }.getOrDefault(false)

    fun shutdownDaemon(): Boolean = runCatching {
        withSession { reader, out ->
            writeLine(out, "SHUTDOWN")
            val resp = readLineUtf8(reader) ?: return@withSession false
            resp.startsWith("OK")
        }
    }.getOrDefault(false)

    private fun <T> withSession(
        timeoutMs: Int = 8_000,
        block: (BufferedInputStream, OutputStream) -> T
    ): T {
        val secret = prefs.getOrCreateDaemonToken()
        val socket = openConnectedSocket(timeoutMs)
        return socket.use { s ->
            val input = BufferedInputStream(s.getInputStream())
            val out = BufferedOutputStream(s.getOutputStream())

            val hello = readLineUtf8(input) ?: throw IOException("No HELLO from daemon")
            val helloParts = hello.trim().split(Regex("\\s+"))
            if (helloParts.size < 3 || helloParts[0] != "HELLO") {
                throw IOException("Unexpected greeting: $hello")
            }
            val serverNonce = helloParts[2]
            val clientNonce = randomHex(16)
            val clientMac = hmacSha256Hex(secret, "CLIENT|$serverNonce|$clientNonce")
            writeLine(out, "AUTH $clientNonce $clientMac")

            val authResp = readLineUtf8(input) ?: throw IOException("No AUTH response")
            if (!authResp.startsWith("OK ")) {
                throw IOException("Daemon auth failed: $authResp")
            }
            val serverMacProvided = hexToBytes(authResp.removePrefix("OK ").trim())
                ?: throw IOException("Malformed server MAC")
            val expectedServerMac = hmacSha256(secret, "SERVER|$clientNonce|$serverNonce")
            if (!MessageDigest.isEqual(expectedServerMac, serverMacProvided)) {
                throw SecurityException("Daemon server HMAC mismatch")
            }

            try {
                block(input, out)
            } finally {
                runCatching { writeLine(out, "QUIT") }
            }
        }
    }

    private fun openConnectedSocket(timeoutMs: Int): Socket {
        val preferred = prefs.daemonPort
        val candidates = LinkedHashSet<Int>().apply {
            add(preferred)
            for (p in 47832..47840) add(p)
        }
        var lastErr: IOException? = null
        for (port in candidates) {
            val s = Socket()
            try {
                s.connect(InetSocketAddress("127.0.0.1", port), 1_500)
                s.soTimeout = timeoutMs
                if (port != preferred) {
                    prefs.daemonPort = port
                }
                return s
            } catch (e: IOException) {
                lastErr = e
                runCatching { s.close() }
            }
        }
        throw lastErr ?: IOException("Daemon not listening on loopback")
    }

    companion object {
        private val RNG = SecureRandom()

        private fun writeLine(out: OutputStream, line: String) {
            out.write((line + "\n").toByteArray(StandardCharsets.UTF_8))
            out.flush()
        }

        private fun readLineUtf8(input: InputStream): String? {
            var buf = ByteArray(256)
            var len = 0
            while (true) {
                val b = input.read()
                if (b < 0) {
                    return if (len == 0) null else String(buf, 0, len, StandardCharsets.UTF_8)
                }
                if (b == '\n'.code) {
                    return String(buf, 0, len, StandardCharsets.UTF_8)
                }
                if (b == '\r'.code) continue
                if (len == buf.size) {
                    if (len >= 65536) throw IOException("Line too long")
                    buf = buf.copyOf(buf.size * 2)
                }
                buf[len++] = b.toByte()
            }
        }

        private fun parseKv(raw: String): Map<String, String> {
            val map = LinkedHashMap<String, String>()
            for (token in raw.trim().split(Regex("\\s+"))) {
                val eq = token.indexOf('=')
                if (eq > 0) {
                    map[token.substring(0, eq)] = token.substring(eq + 1)
                }
            }
            return map
        }

        private fun hmacSha256(secret: String, msg: String): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
            return mac.doFinal(msg.toByteArray(StandardCharsets.UTF_8))
        }

        private fun hmacSha256Hex(secret: String, msg: String): String =
            bytesToHex(hmacSha256(secret, msg))

        private fun randomHex(byteCount: Int): String {
            val bytes = ByteArray(byteCount)
            RNG.nextBytes(bytes)
            return bytesToHex(bytes)
        }

        private fun bytesToHex(bytes: ByteArray): String {
            val hex = CharArray(bytes.size * 2)
            val digits = "0123456789abcdef"
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                hex[i * 2] = digits[v ushr 4]
                hex[i * 2 + 1] = digits[v and 0x0F]
            }
            return String(hex)
        }

        private fun hexToBytes(hex: String): ByteArray? {
            if ((hex.length and 1) != 0) return null
            val out = ByteArray(hex.length / 2)
            for (i in out.indices) {
                val hi = Character.digit(hex[i * 2], 16)
                val lo = Character.digit(hex[i * 2 + 1], 16)
                if (hi < 0 || lo < 0) return null
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }

        private fun percentEncode(s: String): String {
            if (s.isEmpty()) return ""
            val sb = StringBuilder(s.length)
            for (c in s) {
                if (c == '%' || c <= ' ' || c == '=') {
                    sb.append('%')
                    sb.append(String.format("%02X", c.code and 0xFF))
                } else {
                    sb.append(c)
                }
            }
            return sb.toString()
        }

        private fun percentDecode(s: String): String {
            if (!s.contains('%')) return s
            val sb = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '%' && i + 2 < s.length) {
                    val code = s.substring(i + 1, i + 3).toIntOrNull(16)
                    if (code != null) {
                        sb.append(code.toChar())
                        i += 3
                        continue
                    }
                }
                sb.append(c)
                i++
            }
            return sb.toString()
        }
    }
}
