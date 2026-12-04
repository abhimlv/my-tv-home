package com.mytvhome.adb

import android.content.Context
import android.util.Base64
import android.util.Log
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * Minimal client for the TV's own debugging port (adbd on 127.0.0.1:5555), used by TV Home's service for a
 * fixed set of commands. The first connection makes the TV show "Allow debugging?" with TV Home's key; once
 * allowed ("Always allow"), later connections are silent. Revoke any time: Developer options › Revoke
 * debugging authorisations. The private key stays in TV Home's private storage.
 */
class AdbKey private constructor(private val priv: PrivateKey, private val pub: RSAPublicKey) {
    /** adbd checks RSA_verify(NID_sha1, token): PKCS#1 v1.5 over SHA-1 DigestInfo || token. */
    fun sign(token: ByteArray): ByteArray = Signature.getInstance("NONEwithRSA").run {
        initSign(priv); update(SHA1_PREFIX); update(token); sign()
    }

    /** Android's RSAPublicKey struct, base64, plus a name, NUL-terminated. */
    fun publicKeyPayload(): ByteArray {
        val n = pub.modulus
        val words = 2048 / 32
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = r32.subtract(n.modInverse(r32)).toLong()
        val rr = BigInteger.ONE.shiftLeft(4096).mod(n)
        val b = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(words); b.putInt(n0inv.toInt()); b.put(le(n, 256)); b.put(le(rr, 256)); b.putInt(pub.publicExponent.toInt())
        return (Base64.encodeToString(b.array(), Base64.NO_WRAP) + " tv-home@tv\u0000").toByteArray()
    }

    private fun le(v: BigInteger, size: Int): ByteArray {
        val be = v.toByteArray()
        val out = ByteArray(size)
        for (i in 0 until minOf(size, be.size)) out[i] = be[be.size - 1 - i]
        return out
    }

    companion object {
        private val SHA1_PREFIX = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)

        @Synchronized
        fun load(ctx: Context): AdbKey {
            val dir = File(ctx.filesDir, "adb").apply { mkdirs() }
            val fPriv = File(dir, "key.pk8"); val fPub = File(dir, "key.pub")
            val kf = KeyFactory.getInstance("RSA")
            if (!fPriv.exists() || !fPub.exists()) {
                val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
                fPriv.writeBytes(kp.private.encoded); fPub.writeBytes(kp.public.encoded)
            }
            return AdbKey(kf.generatePrivate(PKCS8EncodedKeySpec(fPriv.readBytes())),
                kf.generatePublic(X509EncodedKeySpec(fPub.readBytes())) as RSAPublicKey)
        }
    }
}

class AdbException(val reason: Reason, msg: String) : IOException(msg) {
    enum class Reason { Unavailable, NotAllowed, Failed }
}

/** One authenticated connection carrying a single shell stream. */
class AdbStream private constructor(private val sock: Socket) {
    private val inp = DataInputStream(sock.getInputStream().buffered())
    private val out: OutputStream = sock.getOutputStream()
    private val localId = 1
    private var remoteId = 0
    @Volatile var closed = false; private set

    private class Msg(val cmd: Int, val a0: Int, val a1: Int, val data: ByteArray)

    private fun send(cmd: Int, a0: Int, a1: Int, data: ByteArray = ByteArray(0)) {
        val h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        h.putInt(cmd); h.putInt(a0); h.putInt(a1); h.putInt(data.size)
        h.putInt(data.fold(0) { s, b -> s + (b.toInt() and 0xff) }); h.putInt(cmd.inv())
        synchronized(out) { out.write(h.array()); out.write(data); out.flush() }
    }

    private fun read(): Msg {
        val h = ByteArray(24); inp.readFully(h)
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.int; val a0 = b.int; val a1 = b.int; val len = b.int
        if (len < 0 || len > 1 shl 20) throw IOException("bad adb packet")
        val d = ByteArray(len); inp.readFully(d)
        return Msg(cmd, a0, a1, d)
    }

    private fun handshake(key: AdbKey, approvalWaitMs: Int) {
        send(CNXN, VERSION, MAX_DATA, "host::\u0000".toByteArray())
        var signed = false
        while (true) {
            val m = read()
            when (m.cmd) {
                CNXN -> return
                AUTH -> if (m.a0 == AUTH_TOKEN) {
                    if (!signed) { signed = true; send(AUTH, AUTH_SIGNATURE, 0, key.sign(m.data)) }
                    else {
                        // Key not yet allowed: offer it; the TV shows "Allow debugging?" and waits for a button.
                        Log.i(TAG, "asking the TV to allow TV Home's debugging key")
                        sock.soTimeout = approvalWaitMs
                        send(AUTH, AUTH_RSAPUBLICKEY, 0, key.publicKeyPayload())
                    }
                }
                else -> throw IOException("unexpected adb packet")
            }
        }
    }

    private fun open(service: String) {
        send(OPEN, localId, 0, (service + "\u0000").toByteArray())
        while (true) {
            val m = read()
            when (m.cmd) {
                OKAY -> { remoteId = m.a0; return }
                CLSE -> throw AdbException(AdbException.Reason.Failed, "service refused")
            }
        }
    }

    /** Read until the stream closes; returns the output. */
    fun readAll(limit: Int = 64 * 1024): String {
        val sb = StringBuilder()
        while (!closed) {
            val m = read()
            when (m.cmd) {
                WRTE -> { if (sb.length < limit) sb.append(String(m.data)); send(OKAY, localId, remoteId) }
                CLSE -> { closed = true; runCatching { send(CLSE, localId, remoteId) } }
            }
        }
        return sb.toString()
    }

    /** Write to the stream's stdin. Incoming output/acks are consumed by [pump]. */
    fun write(s: String) = send(WRTE, localId, remoteId, s.toByteArray())

    /** Background loop for long-lived streams: acknowledge output, notice closing. */
    fun pump(onLine: (String) -> Unit = {}) {
        try {
            while (!closed) {
                val m = read()
                when (m.cmd) {
                    WRTE -> { String(m.data).lines().filter { it.isNotBlank() }.forEach(onLine); send(OKAY, localId, remoteId) }
                    CLSE -> closed = true
                }
            }
        } catch (e: IOException) { closed = true } finally { close() }
    }

    /** For long-lived streams (the key helper): never time out while idle. */
    fun noTimeout() { sock.soTimeout = 0 }

    fun close() { closed = true; runCatching { sock.close() } }

    companion object {
        private const val TAG = "TvHomeAdb"
        private const val CNXN = 0x4e584e43; private const val AUTH = 0x48545541; private const val OPEN = 0x4e45504f
        private const val OKAY = 0x59414b4f; private const val CLSE = 0x45534c43; private const val WRTE = 0x45545257
        private const val VERSION = 0x01000001; private const val MAX_DATA = 256 * 1024
        private const val AUTH_TOKEN = 1; private const val AUTH_SIGNATURE = 2; private const val AUTH_RSAPUBLICKEY = 3
        const val PORT = 5555

        /** Connect, authenticate and open `shell:<command>`. Blocks up to [approvalWaitMs] if the TV must ask. */
        fun shell(ctx: Context, command: String, approvalWaitMs: Int = 60_000): AdbStream {
            val sock = Socket()
            try {
                sock.connect(InetSocketAddress("127.0.0.1", PORT), 3000)
            } catch (e: IOException) {
                runCatching { sock.close() }
                throw AdbException(AdbException.Reason.Unavailable, "Network debugging is off")
            }
            sock.tcpNoDelay = true
            sock.soTimeout = 10_000
            val s = AdbStream(sock)
            try {
                s.handshake(AdbKey.load(ctx), approvalWaitMs)
                sock.soTimeout = 30_000
                s.open("shell:$command")
                return s
            } catch (e: AdbException) { s.close(); throw e
            } catch (e: IOException) {
                s.close()
                throw AdbException(AdbException.Reason.NotAllowed, "Debugging was not allowed on the TV")
            }
        }
    }
}
