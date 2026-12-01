package com.nhs.callcapture.bootstrap

import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

object ShizukuShell {

    fun isAvailable(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean {
        if (!isAvailable()) return false
        return runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    fun requestPermission(requestCode: Int = 9001) {
        if (!isAvailable() || hasPermission()) return
        runCatching { Shizuku.requestPermission(requestCode) }
    }

    fun exec(script: String): ShellExecResult {
        val binder = Shizuku.getBinder()
            ?: return ShellExecResult(-1, "Shizuku binder unavailable")
        val service = IShizukuService.Stub.asInterface(binder)
            ?: return ShellExecResult(-1, "IShizukuService unavailable")

        val proc = service.newProcess(arrayOf("sh", "-s"), null, null)
            ?: return ShellExecResult(-1, "Shizuku newProcess returned null")

        return try {
            ParcelFileDescriptor.AutoCloseOutputStream(proc.outputStream).use { os ->
                os.write(script.toByteArray(StandardCharsets.UTF_8))
                if (!script.endsWith("\n")) os.write('\n'.code)
                os.write("exit\n".toByteArray(StandardCharsets.UTF_8))
                os.flush()
            }
            val stdout = ParcelFileDescriptor.AutoCloseInputStream(proc.inputStream).use { ins ->
                BufferedReader(InputStreamReader(ins, StandardCharsets.UTF_8)).readText()
            }
            val stderr = ParcelFileDescriptor.AutoCloseInputStream(proc.errorStream).use { ins ->
                BufferedReader(InputStreamReader(ins, StandardCharsets.UTF_8)).readText()
            }
            val exitCode = proc.waitFor()
            val combined = buildString {
                if (stdout.isNotEmpty()) append(stdout)
                if (stderr.isNotEmpty()) {
                    if (isNotEmpty()) append('\n')
                    append(stderr)
                }
            }
            ShellExecResult(exitCode, combined)
        } finally {
            runCatching { proc.destroy() }
        }
    }
}
