package com.nhs.callcapture.bootstrap

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class ShellExecResult(
    val exitCode: Int,
    val output: String
)

object RootShell {

    fun isAvailable(): Boolean = runCatching {
        val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
        val finished = p.waitFor(3, TimeUnit.SECONDS)
        if (!finished) {
            p.destroyForcibly()
            return false
        }
        val out = p.inputStream.bufferedReader().readText()
        p.exitValue() == 0 && out.contains("uid=0")
    }.getOrDefault(false)

    fun exec(script: String, timeoutSec: Long = 15L): ShellExecResult {
        val process = ProcessBuilder("su").redirectErrorStream(true).start()
        OutputStreamWriter(process.outputStream, StandardCharsets.UTF_8).use { writer ->
            writer.write(script)
            if (!script.endsWith("\n")) writer.write("\n")
            writer.write("exit\n")
            writer.flush()
        }
        val output = StringBuilder()
        BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                output.appendLine(line)
            }
        }
        val done = process.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!done) {
            process.destroyForcibly()
            return ShellExecResult(-1, output.toString() + "\n[RootShell] timed out")
        }
        return ShellExecResult(process.exitValue(), output.toString())
    }
}
