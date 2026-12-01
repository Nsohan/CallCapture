package com.nhs.callcapture.bootstrap

import android.content.Context
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbPairingRequiredException
import io.github.muntashirakon.adb.LocalServices
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.TimeUnit

sealed class AdbExecOutcome {
    data class Success(val result: ShellExecResult) : AdbExecOutcome()
    data object PairingRequired : AdbExecOutcome()
    data class Error(val message: String) : AdbExecOutcome()
}

class AdbShell private constructor(private val appContext: Context) : AbsAdbConnectionManager() {

    private val privateKeyObj: PrivateKey
    private val certificateObj: Certificate

    init {
        val (key, cert) = loadOrCreateCredentials(appContext)
        privateKeyObj = key
        certificateObj = cert
        setApi(Build.VERSION.SDK_INT)
        setHostAddress("127.0.0.1")
        setTimeout(10, TimeUnit.SECONDS)
        setThrowOnUnauthorised(true)
    }

    override fun getPrivateKey(): PrivateKey = privateKeyObj

    override fun getCertificate(): Certificate = certificateObj

    override fun getDeviceName(): String = "CallCapture-${Build.MODEL}"

    suspend fun exec(script: String): AdbExecOutcome {
        try {
            if (!isConnected) {
                val connected = tryConnect()
                if (!connected) {
                    return AdbExecOutcome.Error("Could not connect to local ADB daemon (enable Wireless Debugging)")
                }
            }
            val stream = openStream(LocalServices.SHELL, "sh")
            stream.openOutputStream().use { os ->
                os.write(script.toByteArray(StandardCharsets.UTF_8))
                if (!script.endsWith("\n")) {
                    os.write('\n'.code)
                }
                os.write("exit\n".toByteArray(StandardCharsets.UTF_8))
                os.flush()
            }
            val output = stream.openInputStream().bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            runCatching { stream.close() }
            return AdbExecOutcome.Success(ShellExecResult(0, output))
        } catch (_: AdbPairingRequiredException) {
            return AdbExecOutcome.PairingRequired
        } catch (t: Throwable) {
            val msg = t.message ?: t.javaClass.simpleName
            if (msg.contains("pairing", ignoreCase = true) ||
                msg.contains("unauthori", ignoreCase = true) ||
                msg.contains("SSLHandshake", ignoreCase = true)
            ) {
                return AdbExecOutcome.PairingRequired
            }
            return AdbExecOutcome.Error(msg)
        }
    }

    suspend fun pairAndConnect(host: String, port: Int, code: String): Boolean {
        val paired = pair(host, port, code.trim())
        if (!paired) return false
        return tryConnect()
    }

    private suspend fun tryConnect(): Boolean {
        // 1. Try mDNS connect service on loopback first, then advertised IP
        val discovered = MdnsDiscovery.discoverConnect(appContext, 3500L)
        if (discovered != null) {
            if (runCatching { connect("127.0.0.1", discovered.port) }.getOrDefault(false)) {
                return true
            }
            if (discovered.host != "127.0.0.1" &&
                runCatching { connect(discovered.host, discovered.port) }.getOrDefault(false)
            ) {
                return true
            }
        }
        // 2. Fallback to libadb-android autoConnect (TLS -> TCP)
        if (runCatching { connectTls(appContext, 3500L) }.getOrDefault(false)) {
            return true
        }
        return runCatching { autoConnect(appContext, 3500L) }.getOrDefault(false)
    }

    companion object {
        @Volatile
        private var instance: AdbShell? = null

        fun getInstance(context: Context): AdbShell =
            instance ?: synchronized(this) {
                instance ?: AdbShell(context.applicationContext).also { instance = it }
            }

        private fun loadOrCreateCredentials(context: Context): Pair<PrivateKey, Certificate> {
            val keyFile = File(context.noBackupFilesDir, "adb_client.pk8")
            val certFile = File(context.noBackupFilesDir, "adb_client.der")
            if (keyFile.exists() && certFile.exists()) {
                val loaded = runCatching {
                    val keyBytes = keyFile.readBytes()
                    val kf = KeyFactory.getInstance("RSA")
                    val priv = kf.generatePrivate(PKCS8EncodedKeySpec(keyBytes))
                    val cf = CertificateFactory.getInstance("X.509")
                    val cert = cf.generateCertificate(ByteArrayInputStream(certFile.readBytes()))
                    priv to cert
                }.getOrNull()
                if (loaded != null) return loaded
            }

            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048, SecureRandom())
            val kp = kpg.generateKeyPair()

            val now = System.currentTimeMillis()
            val subject = X500Name("CN=CallCapture,O=NHS,C=US")
            val notBefore = Date(now - 86_400_000L)
            val notAfter = Date(now + 10L * 365L * 86_400_000L)
            val serial = BigInteger(64, SecureRandom()).abs().add(BigInteger.ONE)

            val builder = JcaX509v3CertificateBuilder(
                subject,
                serial,
                notBefore,
                notAfter,
                subject,
                kp.public
            )
            val signer = JcaContentSignerBuilder("SHA256withRSA").build(kp.private)
            val holder = builder.build(signer)
            val cert = JcaX509CertificateConverter().getCertificate(holder)

            keyFile.writeBytes(kp.private.encoded)
            certFile.writeBytes(cert.encoded)
            return kp.private to cert
        }
    }
}
