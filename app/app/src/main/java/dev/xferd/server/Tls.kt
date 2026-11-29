package dev.xferd.server

import android.content.Context
import android.util.Log
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.math.BigInteger
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager

/**
 * Self-signed TLS for LAN serving: modern Chrome/Edge hard-block fetches
 * from http://<private-ip> origins ("Local Network Access"), which kills the
 * SPA's API + media requests on tablet/desktop Chromium. Serving over HTTPS
 * (self-signed, user accepts the interstitial once) makes the origin secure,
 * so Chromium permits same-network subresource/fetch access.
 *
 * Zero third-party deps: EC keypair via JCA, certificate DER hand-encoded
 * (RFC 5280 subset), signature via SHA256withECDSA.
 */
object Tls {

    private const val TAG = "xferd-tls"
    private const val ALIAS = "xferd"

    fun sslContextFor(app: Context): SSLContext? = try {
        val dir = File(app.filesDir, "tls").apply { mkdirs() }
        val certF = File(dir, "cert.der")
        val keyF = File(dir, "key.der")
        val ips = lanIPv4s()
        if (!certF.isFile || !keyF.isFile || !sanCovers(certF, ips)) {
            val (keyDer, certDer) = selfSign(ips)
            keyF.writeBytes(keyDer)
            certF.writeBytes(certDer)
            Log.i(TAG, "generated self-signed cert for ${ips.size} interface(s)")
        }
        val cf = CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(FileInputStream(certF)) as X509Certificate
        val kf = KeyFactory.getInstance("RSA")
        val key = kf.generatePrivate(PKCS8EncodedKeySpec(keyF.readBytes()))
        val km = object : X509KeyManager {
            override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String>? = null
            override fun chooseClientAlias(
                keyType: Array<out String>?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?
            ): String? = null
            override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String>? = arrayOf(ALIAS)
            override fun chooseServerAlias(
                keyType: String?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?
            ): String? = ALIAS
            override fun getCertificateChain(alias: String?): Array<java.security.cert.X509Certificate> = arrayOf(cert)
            override fun getPrivateKey(alias: String?): java.security.PrivateKey = key
        }
        val trustAll = arrayOf<javax.net.ssl.TrustManager>(object : X509TrustManager {
            // Client certs are never requested (no mTLS by design); accept-all
            // only guards against a client spontaneously sending a chain.
            override fun checkClientTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
            override fun checkServerTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
            override fun getAcceptedIssuers() = arrayOf<java.security.cert.X509Certificate>()
        })
        val ssl = SSLContext.getInstance("TLS")
        ssl.init(arrayOf(km), trustAll, SecureRandom())
        ssl
    } catch (t: Throwable) {
        Log.w(TAG, "TLS setup failed: ${t.message}")
        null
    }

    private fun lanIPv4s(): List<ByteArray> = try {
        val out = ArrayList<ByteArray>()
        out.add(byteArrayOf(127, 0, 0, 1))
        for (nif in NetworkInterface.getNetworkInterfaces()) {
            for (ia in nif.inetAddresses) {
                if (ia is Inet4Address && !ia.isLoopbackAddress &&
                    !ia.isLinkLocalAddress && !ia.isMulticastAddress) {
                    out.add(ia.address)
                }
            }
        }
        out
    } catch (t: Throwable) {
        listOf(byteArrayOf(127, 0, 0, 1))
    }

    private fun ipBytes(b: ByteArray) = b.joinToString(".") { (it.toInt() and 255).toString() }

    private fun sanCovers(certF: File, ips: List<ByteArray>): Boolean = try {
        val cf = CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(FileInputStream(certF)) as X509Certificate
        val sans = cert.subjectAlternativeNames?.map { it[1] }?.toSet() ?: emptySet()
        ips.all { sans.contains(ipBytes(it)) }
    } catch (t: Throwable) {
        false
    }

    // ---------------------------------------------------------------- self-sign

    private fun selfSign(ips: List<ByteArray>): Pair<ByteArray, ByteArray> {
        val kg = KeyPairGenerator.getInstance("RSA")
        kg.initialize(2048)
        val kp = kg.generateKeyPair()
        val priv = kp.private

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 3600_000L)
        val notAfter = Date(now + 3650L * 86_400_000L)
        val serial = BigInteger(1, ByteArray(8).also { SecureRandom().nextBytes(it) }).setBit(63)
        val name = dn("xferd LAN server")

        val spki = kp.public.encoded                  // X.509 SubjectPublicKeyInfo DER (RSA)

        val alg = seq(oid("1.2.840.113549.1.1.11"), nullTlv())   // sha256WithRSAEncryption + NULL params

        val sanNames = ArrayList<ByteArray>()
        sanNames.add(tlv(0x82, "localhost".toByteArray()))
        for (ip in ips) sanNames.add(tlv(0x87, ip))
        val exts = seq(
            seq(oid("2.5.29.19"), bool(true), octet(seq())),                      // basicConstraints
            seq(oid("2.5.29.15"), bool(true), octet(tlv(0x03, byteArrayOf(7, 0x80.toByte())))), // keyUsage: digitalSignature
            seq(oid("2.5.29.37"), octet(seq(oid("1.3.6.1.5.5.7.3.1")))),          // extKeyUsage: serverAuth
            seq(oid("2.5.29.17"), octet(seq(*sanNames.toArray(arrayOf<ByteArray>()))))        // subjectAltName
        )
        val tbs = seq(
            ctx(0, int(BigInteger.TWO)),
            int(serial),
            alg,
            name,
            seq(utc(notBefore), utc(notAfter)),
            name,
            spki,
            ctx(3, exts)
        )
        val sig = Signature.getInstance("SHA256withRSA").apply {
            initSign(priv)
            update(tbs)
        }.sign()
        val certDer = seq(tbs, alg, bitString(sig))
        return priv.encoded to certDer
    }

    private fun nullTlv() = tlv(0x05, byteArrayOf())

    // ---------------------------------------------------------------- DER wire

    private fun readTlv(b: ByteArray, start: Int): Triple<Int, ByteArray, Int> {
        var p = start
        val tag = b[p++].toInt() and 255
        var len = b[p++].toInt() and 255
        if (len and 0x80 != 0) {
            val n = len and 0x7F
            len = 0
            repeat(n) { len = (len shl 8) or (b[p++].toInt() and 255) }
        }
        return Triple(tag, b.copyOfRange(p, p + len), p + len)
    }

    private fun lenBytes(n: Int): ByteArray {
        if (n < 0x80) return byteArrayOf(n.toByte())
        var b = BigInteger.valueOf(n.toLong()).toByteArray()
        if (b[0] == 0.toByte()) b = b.copyOfRange(1, b.size)
        return byteArrayOf((0x80 + b.size).toByte()) + b
    }

    private fun tlv(tag: Int, content: ByteArray): ByteArray =
        byteArrayOf(tag.toByte()) + lenBytes(content.size) + content

    private fun cat(parts: Array<out ByteArray>): ByteArray {
        val n = parts.sumOf { it.size }
        val out = ByteArray(n)
        var p = 0
        for (b in parts) { b.copyInto(out, p); p += b.size }
        return out
    }

    private fun seq(vararg c: ByteArray) = tlv(0x30, cat(c))
    private fun set(vararg c: ByteArray) = tlv(0x31, cat(c))
    private fun ctx(tag: Int, v: ByteArray) = tlv(0xA0 + tag, v)
    private fun int(v: BigInteger) = tlv(0x02, v.toByteArray())
    private fun octet(v: ByteArray) = tlv(0x04, v)
    private fun bitString(v: ByteArray, pad: Int = 0) = tlv(0x03, byteArrayOf(pad.toByte()) + v)
    // DER mandates 0xFF for TRUE (any non-zero byte is legal BER, canonical DER = FF).
    // Writing 0x01 yields non-canonical DER -> BoringSSL X509_STRICT rejects the cert at
    // parse time -> Chrome shows NET::ERR_CERT_INVALID (no Proceed link).
    private fun bool(b: Boolean) = tlv(0x01, byteArrayOf(if (b) 0xFF.toByte() else 0))
    private fun utf8(s: String) = tlv(0x0C, s.toByteArray(Charsets.UTF_8))
    private fun dn(cn: String) =
        seq(set(seq(oid("2.5.4.3"), utf8(cn))))

    private fun utc(d: Date): ByteArray {
        // UTCTime (RFC 5280: 2-digit years, valid 1950-2049). Android's strict-DER
        // verifier (BoringSSL X509_STRICT) canonicalizes GeneralizedTime<2050 to
        // UTCTime and rejects the cert on byte-mismatch -> use UTCTime directly.
        val f = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return tlv(0x17, f.format(d).toByteArray())
    }

    private fun oid(s: String): ByteArray {
        val p = s.split('.').map { it.toInt() }
        val out = ArrayList<Byte>()
        out.add((40 * p[0] + p[1]).toByte())
        for (i in 2 until p.size) {
            var v = p[i]
            val chunk = ArrayList<Byte>()
            chunk.add((v and 0x7F).toByte())
            v = v ushr 7
            while (v > 0) { chunk.add(((v and 0x7F) or 0x80).toByte()); v = v ushr 7 }
            out.addAll(chunk.asReversed())
        }
        return tlv(0x06, out.toByteArray())
    }
}
