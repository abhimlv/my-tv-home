package com.mytvhome.phone

import android.content.Context
import android.util.Base64
import com.mytvhome.Store
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Phone pairing. The TV shows a QR code holding a single-use code (10 min). The phone trades it for its
 * own random token; the TV keeps only a SHA-256 hash of each token. "Forget all phones" deletes them all.
 */
object Pairing {
    const val PORT = 8642
    private const val CODE_TTL_MS = 10 * 60_000L
    private const val MAX_PHONES = 8
    private const val CODE_FILE = "pair_code"
    private const val PHONES_FILE = "phones.json"
    private val rng = SecureRandom()

    data class Phone(val id: String, val name: String, val hash: String, val added: Long)

    private fun random(bytes: Int) = Base64.encodeToString(ByteArray(bytes).also { rng.nextBytes(it) },
        Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }

    /** UI process: make a fresh code (replaces any previous one). */
    fun newCode(ctx: Context): String {
        val code = random(12)
        Store.write(ctx, CODE_FILE, "$code ${System.currentTimeMillis() + CODE_TTL_MS}")
        return code
    }

    fun clearCode(ctx: Context) = Store.delete(ctx, CODE_FILE)

    fun codeActive(ctx: Context): Boolean {
        val parts = Store.read(ctx, CODE_FILE)?.split(' ') ?: return false
        return parts.size == 2 && (parts[1].toLongOrNull() ?: 0) > System.currentTimeMillis()
    }

    /** Server: exchange a valid code for a new token (single use). Null if the code is wrong or expired. */
    @Synchronized
    fun redeem(ctx: Context, code: String, name: String): String? {
        val parts = Store.read(ctx, CODE_FILE)?.split(' ') ?: return null
        if (parts.size != 2) return null
        if ((parts[1].toLongOrNull() ?: 0) < System.currentTimeMillis()) { clearCode(ctx); return null }
        if (!MessageDigest.isEqual(parts[0].toByteArray(), code.toByteArray())) return null
        clearCode(ctx)
        val token = random(32)
        val cleanName = name.filter { !it.isISOControl() }.trim().take(30).ifBlank { "Phone" }
        val phones = (phones(ctx) + Phone(random(6), cleanName, sha256(token), System.currentTimeMillis()))
            .sortedByDescending { it.added }.take(MAX_PHONES)
        save(ctx, phones)
        return token
    }

    fun check(ctx: Context, token: String): Phone? {
        if (token.length < 20) return null
        val h = sha256(token).toByteArray()
        return phones(ctx).firstOrNull { MessageDigest.isEqual(it.hash.toByteArray(), h) }
    }

    fun phones(ctx: Context): List<Phone> = runCatching {
        val a = JSONArray(Store.read(ctx, PHONES_FILE) ?: return emptyList())
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            Phone(it.getString("id"), it.getString("name"), it.getString("hash"), it.getLong("added"))
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun remove(ctx: Context, id: String) = save(ctx, phones(ctx).filter { it.id != id })

    fun forgetAll(ctx: Context) { Store.delete(ctx, PHONES_FILE); clearCode(ctx) }

    private fun save(ctx: Context, list: List<Phone>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("hash", it.hash).put("added", it.added)) }
        Store.write(ctx, PHONES_FILE, a.toString())
    }

    /** The TV's address on the home network (Wi-Fi or Ethernet), for the QR code. */
    fun localIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .sortedBy { if (it.name.startsWith("eth")) 0 else if (it.name.startsWith("wlan")) 1 else 2 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()
}
