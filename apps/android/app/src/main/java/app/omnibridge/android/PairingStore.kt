package app.omnibridge.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import okhttp3.CertificatePinner
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Proxy
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

// Never stringify a pairing or put it in saved Compose state. Only the verifier lives on the PC.
internal class Pairing private constructor(
    val host: String,
    private val cert: String,
    val secret: String,
) {
    companion object {
        fun parse(text: String, invitation: Boolean): Pairing {
            require(text.length <= 2048)
            val value = JSONObject(text)
            require(value.getInt("v") == 1)
            val host = value.getString("host")
            val octets = host.split('.')
            require(octets.size == 4 && octets.all { it.toIntOrNull() in 0..255 })
            val ip = InetAddress.getByAddress(octets.map { it.toInt().toByte() }.toByteArray())
            require(ip is Inet4Address && ip.isSiteLocalAddress && ip.hostAddress == host)
            val field = if (invitation) "token" else "credential"
            return Pairing(host, value.getString("cert"), checked(value.getString(field)))
        }

        private fun checked(value: String): String {
            require(Base64.getDecoder().decode(value).size == 32)
            return value
        }
    }

    fun approved(credential: String) = Pairing(host, cert, checked(credential))

    fun encode(): ByteArray = JSONObject().put("v", 1).put("host", host)
        .put("cert", cert).put("credential", secret).toString().toByteArray()

    fun client(): OkHttpClient {
        val der = Base64.getDecoder().decode(cert)
        val anchor = CertificateFactory.getInstance("X.509")
            .generateCertificate(der.inputStream()) as X509Certificate
        anchor.checkValidity()
        anchor.verify(anchor.publicKey)
        // Trust only the certificate received optically. Keep OkHttp's IP/SAN verification
        // and also pin its public key so even another certificate it signs cannot substitute.
        val roots = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("desktop", anchor)
        }
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(roots)
        val manager = factory.trustManagers.filterIsInstance<X509TrustManager>().single()
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }
        return OkHttpClient.Builder()
            .sslSocketFactory(tls.socketFactory, manager)
            .certificatePinner(CertificatePinner.Builder().add(host, CertificatePinner.pin(anchor)).build())
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }
}

internal class PairingStore(context: Context) {
    private val prefs = context.getSharedPreferences("status-link", Context.MODE_PRIVATE)
    private val alias = "omnibridge.status.v1"
    val paired get() = prefs.contains("sealed")
    var paused: Boolean
        get() = prefs.getBoolean("paused", false)
        set(value) { prefs.edit().putBoolean("paused", value).apply() }

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun save(pairing: Pairing) {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, generator.generateKey())
        val sealed = cipher.iv + cipher.doFinal(pairing.encode())
        check(prefs.edit().putString("sealed", Base64.getEncoder().encodeToString(sealed))
            .putBoolean("paused", false).commit())
    }

    fun load(): Pairing {
        val sealed = Base64.getDecoder().decode(requireNotNull(prefs.getString("sealed", null)))
        val key = store().getKey(alias, null) as SecretKey
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, 12))
        return Pairing.parse(cipher.doFinal(sealed, 12, sealed.size - 12).decodeToString(), false)
    }

    fun forget() {
        store().deleteEntry(alias)
        check(prefs.edit().clear().commit())
    }
}
