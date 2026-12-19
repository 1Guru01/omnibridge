package app.omnibridge.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import okhttp3.CertificatePinner
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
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
    private val discovered: AtomicReference<List<InetAddress>> = AtomicReference(emptyList()),
) {
    val fingerprint: String by lazy {
        MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(cert))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
    val servicePrefix get() = "OmniBridge-${fingerprint.take(24)}"
    // New QR codes use a certificate-covered .local name. Existing QR codes contained
    // an IP SAN, so derive a stable discovery name while retaining that IP for TLS checks.
    val serviceHost: String get() = when {
        host == "10.0.2.2" -> host
        isServiceHost(host) -> host
        else -> serviceHostFor(fingerprint)
    }
    val legacyHost: String? get() = host.takeIf { isPrivateIpv4(it) && it != "10.0.2.2" }
    val needsDiscovery: Boolean get() = serviceHost.endsWith(".local")
    val hasDiscoveredAddresses: Boolean get() = discovered.get().isNotEmpty()

    companion object {
        fun parse(text: String, invitation: Boolean): Pairing {
            require(text.length <= 2048)
            val value = JSONObject(text)
            require(value.getInt("v") == 1)
            val host = value.getString("host")
            require(isServiceHost(host) || isPrivateIpv4(host))
            val field = if (invitation) "token" else "credential"
            return Pairing(host, value.getString("cert"), checked(value.getString(field)))
        }

        private fun checked(value: String): String {
            require(Base64.getDecoder().decode(value).size == 32)
            return value
        }

        private fun isServiceHost(value: String) =
            Regex("omnibridge-[0-9a-f]{24}\\.local").matches(value)

        private fun serviceHostFor(fingerprint: String) = "omnibridge-${fingerprint.take(24)}.local"

        private fun isPrivateIpv4(value: String): Boolean {
            val octets = value.split('.')
            if (octets.size != 4 || octets.any { it.toIntOrNull() !in 0..255 }) return false
            val ip = InetAddress.getByAddress(octets.map { it.toInt().toByte() }.toByteArray())
            return ip is Inet4Address && ip.isSiteLocalAddress && ip.hostAddress == value
        }

        private fun hasIpSubjectAlternativeName(certificate: X509Certificate, host: String): Boolean {
            val expected = host.split('.').map { it.toInt().toByte() }.toByteArray()
            return runCatching { certificate.subjectAlternativeNames.orEmpty() }
                .getOrDefault(emptyList())
                .any { san ->
                    if (san.size < 2 || san[0] != 7) return@any false
                    when (val value = san[1]) {
                        is String -> value == host
                        is ByteArray -> value.contentEquals(expected)
                        is InetAddress -> value.address.contentEquals(expected)
                        else -> false
                    }
                }
        }
    }

    fun approved(credential: String) = Pairing(host, cert, checked(credential), discovered)

    fun updateDiscovered(addresses: List<InetAddress>): Boolean {
        val privateIpv4 = addresses.filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .distinctBy { it.hostAddress }
            .sortedBy { it.hostAddress }
        return discovered.getAndSet(privateIpv4) != privateIpv4
    }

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
        val systemManager = factory.trustManagers.filterIsInstance<X509TrustManager>().single()
        // A public-key pin alone would also accept a different certificate made with
        // the same key. Require the exact certificate scanned from the QR.
        val manager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
                systemManager.checkClientTrusted(chain, authType)

            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                systemManager.checkServerTrusted(chain, authType)
                check(chain.isNotEmpty() && chain[0].encoded.contentEquals(anchor.encoded)) {
                    "The server certificate differs from the paired certificate"
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = systemManager.acceptedIssuers
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }
        return OkHttpClient.Builder()
            .sslSocketFactory(tls.socketFactory, manager)
            // Use a DNS name so OkHttp consults our current mDNS addresses after the
            // PC changes IP. Never send .local names to system DNS when unknown.
            .dns { hostname ->
                if (hostname == serviceHost && needsDiscovery) {
                    discovered.get().ifEmpty {
                        throw UnknownHostException("OmniBridge has not been discovered on this Wi-Fi network")
                    }
                } else Dns.SYSTEM.lookup(hostname)
            }
            // New pairings use the built-in verifier against the .local SAN. For old
            // IP-based pairings, verify the original QR IP SAN while connecting through
            // the derived mDNS name. Trust and public-key pinning still require the QR cert.
            .apply {
                val originalIp = legacyHost
                if (originalIp != null) {
                    hostnameVerifier { hostname, session ->
                        val peer = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }
                            .getOrNull()
                        hostname == serviceHost && peer?.encoded?.contentEquals(anchor.encoded) == true &&
                            hasIpSubjectAlternativeName(anchor, originalIp)
                    }
                }
            }
            .certificatePinner(CertificatePinner.Builder().add(serviceHost, CertificatePinner.pin(anchor)).build())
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
