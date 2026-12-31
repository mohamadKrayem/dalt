package io.github.mohamadkrayem.dalt

import android.annotation.SuppressLint
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.ssl.SSLSockets
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.RequiresApi
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/**
 * Dalt's way to this phone's own debugging service ("Wireless debugging"), which may do more than
 * an app: it can turn off other apps. The user pairs Dalt with it once. Every call connects,
 * does one thing and closes the connection again. Slow; not for the main thread.
 */
@RequiresApi(31)
object PhoneLink {
    /** Wireless debugging is off, or we couldn't find it. */
    class Unreachable : IOException("no debugging service")
    /** The phone doesn't know Dalt's key (any more). */
    class NotPaired(cause: Throwable) : IOException(cause)
    class WrongCode : IOException("wrong code")

    private const val KEY = "phone link"
    private const val CONNECT = "_adb-tls-connect._tcp"
    private const val PAIR = "_adb-tls-pairing._tcp"

    fun pair(context: Context, code: String) = withService(context, PAIR) { socket ->
        val tls = secure(socket)
        val secret = SSLSockets.exportKeyingMaterial(tls, "adb-label\u0000", null, 64) ?: throw IOException("no TLS secret")
        val input = DataInputStream(tls.inputStream)
        fun send(type: Int, data: ByteArray) = tls.outputStream.write(ByteBuffer.allocate(6 + data.size).put(1).put(type.toByte()).putInt(data.size).put(data).array())
        fun receive(type: Int): ByteArray {
            input.readByte() // Version
            val received = input.readByte().toInt()
            val size = input.readInt()
            if (received != type || size !in 1..2 * PEER_INFO) throw IOException("unexpected answer")
            return ByteArray(size).also(input::readFully)
        }

        val spake = Spake2(client = true, code.toByteArray() + secret)
        send(0, spake.message)
        val key = hkdf(spake.key(receive(0)) ?: throw WrongCode())
        fun cipher(mode: Int) = Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, ByteArray(12))) }
        // One byte says that a public key follows.
        send(1, cipher(Cipher.ENCRYPT_MODE).doFinal(ByteArray(1) + (publicKey(certificate().publicKey as RSAPublicKey) + " Dalt\u0000".toByteArray()).copyOf(PEER_INFO - 1)))
        // With a wrong code, the phone can't read ours and hangs up, or we can't read its answer.
        try {
            cipher(Cipher.DECRYPT_MODE).doFinal(receive(1))
        } catch (_: Exception) {
            throw WrongCode()
        }
        Unit
    }

    /** Runs one command as the debugging service and returns what it printed. */
    fun run(context: Context, command: String): String = withService(context, CONNECT) { plain ->
        Message(CNXN, VERSION, MAX_DATA, "host::\u0000".toByteArray()).send(plain.outputStream)
        if (Message.read(DataInputStream(plain.inputStream)).command != STLS) throw IOException("no TLS")
        Message(STLS, VERSION).send(plain.outputStream)
        val tls = try {
            // The phone checks our key only after its side of the handshake.
            secure(plain).also { if (Message.read(DataInputStream(it.inputStream)).command != CNXN) throw IOException("refused") }
        } catch (e: IOException) {
            throw NotPaired(e)
        }
        val (input, output) = DataInputStream(tls.inputStream) to tls.outputStream
        Message(OPEN, 1, 0, "exec:$command\u0000".toByteArray()).send(output)
        val text = StringBuilder()
        while (true) {
            val message = Message.read(input)
            when (message.command) {
                WRTE -> {
                    text.append(String(message.data))
                    Message(OKAY, 1, message.arg0).send(output)
                }
                CLSE -> break
            }
        }
        text.toString()
    }

    fun forget() = KeyStore.getInstance("AndroidKeyStore").run { load(null); deleteEntry(KEY) }

    // ---- Finding the service ----

    /** The service gets a new port each time, which it announces on the network. Uses only this phone's. */
    private fun <T> withService(context: Context, type: String, use: (Socket) -> T): T {
        val nsd = context.getSystemService(NsdManager::class.java)
        val found = LinkedBlockingQueue<NsdServiceInfo>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) { found += info }
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        }
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        try {
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
            while (true) {
                val info = found.poll(end - System.nanoTime(), TimeUnit.NANOSECONDS) ?: throw Unreachable()
                val port = resolve(nsd, info) ?: continue
                val socket = Socket()
                try {
                    socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
                } catch (_: IOException) {
                    continue // An old announcement.
                }
                return socket.use {
                    it.soTimeout = 30_000
                    it.tcpNoDelay = true
                    use(it)
                }
            }
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
    }

    @Suppress("DEPRECATION") // The replacement needs Android 14.
    private fun resolve(nsd: NsdManager, service: NsdServiceInfo): Int? {
        val answer = LinkedBlockingQueue<Int>()
        nsd.resolveService(service, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, error: Int) { answer += 0 }
            override fun onServiceResolved(info: NsdServiceInfo) {
                fun plain(address: String?) = address?.substringBefore('%')
                val ours = NetworkInterface.getNetworkInterfaces().asSequence().flatMap { it.inetAddresses.asSequence() }.any { plain(it.hostAddress) == plain(info.host?.hostAddress) }
                answer += if (ours) info.port else 0
            }
        })
        return answer.poll(4, TimeUnit.SECONDS)?.takeIf { it > 0 }
    }

    // ---- Keys and encryption ----

    /** Our key never leaves Android's key store. Android also makes the certificate for it. */
    private fun certificate(): X509Certificate {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias(KEY)) KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").run {
            initialize(
                KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PSS, KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(false)
                    .build()
            )
            generateKeyPair()
        }
        return store.getCertificate(KEY) as X509Certificate
    }

    private fun secure(socket: Socket): SSLSocket {
        val chain = arrayOf(certificate())
        val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(KEY, null) as PrivateKey
        val keys = object : X509ExtendedKeyManager() {
            override fun chooseClientAlias(types: Array<String>?, issuers: Array<Principal>?, socket: Socket?) = KEY
            override fun getCertificateChain(alias: String?) = chain
            override fun getPrivateKey(alias: String?) = key
            override fun getClientAliases(type: String?, issuers: Array<Principal>?) = arrayOf(KEY)
            override fun getServerAliases(type: String?, issuers: Array<Principal>?): Array<String>? = null
            override fun chooseServerAlias(type: String?, issuers: Array<Principal>?, socket: Socket?): String? = null
        }
        // The service has no certificate that anyone vouches for. We only ever connect to this phone itself.
        val trust = @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager") object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>?, type: String?) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>?, type: String?) = Unit
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }
        val tls = SSLContext.getInstance("TLSv1.3").apply { init(arrayOf(keys), arrayOf(trust), null) }
        return (tls.socketFactory.createSocket(socket, "127.0.0.1", socket.port, true) as SSLSocket).apply { startHandshake() }
    }

    private fun hkdf(secret: ByteArray): ByteArray {
        fun mac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
        return mac(mac(ByteArray(32), secret), "adb pairing_auth aes-128-gcm key".toByteArray() + 1).copyOf(16)
    }

    /** In the format of Android's debugging service. */
    private fun publicKey(key: RSAPublicKey): ByteArray {
        val word = BigInteger.ONE.shiftLeft(32)
        val out = ByteBuffer.allocate(12 + 2 * 256).order(ByteOrder.LITTLE_ENDIAN)
        fun put(n: BigInteger) = repeat(64) { out.putInt(n.shiftRight(32 * it).toInt()) }
        out.putInt(64).putInt(key.modulus.modInverse(word).negate().toInt())
        put(key.modulus)
        put(BigInteger.ONE.shiftLeft(2 * 2048).mod(key.modulus))
        out.putInt(key.publicExponent.toInt())
        return Base64.encode(out.array(), Base64.NO_WRAP)
    }

    // ---- Messages ----

    private class Message(val command: Int, val arg0: Int = 0, val arg1: Int = 0, val data: ByteArray = ByteArray(0)) {
        fun send(out: OutputStream) {
            val sum = data.sumOf { it.toInt() and 0xff }
            out.write(
                ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(command).putInt(arg0).putInt(arg1).putInt(data.size).putInt(sum).putInt(command.inv()).put(data).array()
            )
            out.flush()
        }

        companion object {
            fun read(input: DataInputStream): Message {
                val head = ByteBuffer.wrap(ByteArray(24).also(input::readFully)).order(ByteOrder.LITTLE_ENDIAN)
                val (command, arg0, arg1, size) = List(4) { head.getInt() }
                if (size !in 0..MAX_DATA) throw IOException("bad message")
                return Message(command, arg0, arg1, ByteArray(size).also(input::readFully))
            }
        }
    }

    private const val PEER_INFO = 8192
    private const val VERSION = 0x01000000
    private const val MAX_DATA = 256 * 1024
    // Four letters each, the first one in the lowest byte.
    private const val CNXN = 0x4e584e43
    private const val STLS = 0x534c5453
    private const val OPEN = 0x4e45504f
    private const val OKAY = 0x59414b4f
    private const val WRTE = 0x45545257
    private const val CLSE = 0x45534c43
}
