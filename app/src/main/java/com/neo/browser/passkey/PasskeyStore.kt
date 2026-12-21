package com.neo.browser.passkey

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 本机保存的通行密钥元数据。
 * 新版可导出方案中，PKCS#8 私钥经 AndroidKeyStore 主密钥（AES-256-GCM）加密后存于 [encryptedPrivateKey]；
 * 旧版不可导出密钥（[encryptedPrivateKey] == null）则保存在 AndroidKeyStore 别名 "neo_pk_" + id 中。
 */
data class PasskeyRecord(
    val id: String,
    val rpId: String,
    val rpName: String,
    val userName: String,
    val userHandle: String?,
    val createdAt: Long,
    val signCount: Long,
    val userVerified: Boolean,
    val encryptedPrivateKey: String? = null,
    val backedUp: Boolean = false
) {
    fun alias(): String = "neo_pk_" + id
    fun displayName(): String = userName.ifBlank { rpName }
    fun isExportable(): Boolean = !encryptedPrivateKey.isNullOrBlank()
}

object PasskeyStore {

    private val gson = Gson()
    private const val BACKUP_FORMAT = "neo-passkey-backup"
    private const val BACKUP_VERSION = 1
    private const val PBKDF2_ITERATIONS = 120_000

    private fun file(context: Context): File =
        File(context.filesDir, "passkeys/passkeys.json").apply { parentFile?.mkdirs() }

    fun listAll(context: Context): List<PasskeyRecord> =
        readAll(context).sortedByDescending { it.createdAt }

    fun list(context: Context, rpId: String, allow: List<String>): List<PasskeyRecord> {
        val allowSet = allow.filter { it.isNotBlank() }.toSet()
        return readAll(context)
            .filter { it.rpId == rpId && (allowSet.isEmpty() || allowSet.contains(it.id)) }
            .sortedByDescending { it.createdAt }
    }

    fun get(context: Context, id: String): PasskeyRecord? =
        readAll(context).firstOrNull { it.id == id }

    fun add(context: Context, rec: PasskeyRecord) {
        val all = readAll(context).toMutableList()
        all.removeAll { it.id == rec.id }
        all.add(rec)
        write(context, all)
    }

    fun update(context: Context, rec: PasskeyRecord) {
        val all = readAll(context).map { if (it.id == rec.id) rec else it }
        write(context, all)
    }

    fun delete(context: Context, id: String) {
        val rec = get(context, id)
        val all = readAll(context).filterNot { it.id == id }
        write(context, all)
        if (rec != null && rec.encryptedPrivateKey.isNullOrBlank()) {
            runCatching {
                val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                if (ks.containsAlias(rec.alias())) ks.deleteEntry(rec.alias())
            }
        }
    }

    fun updateSignCount(context: Context, id: String, count: Long) {
        write(context, readAll(context).map { if (it.id == id) it.copy(signCount = count) else it })
    }

    /** 导出所有可导出通行密钥为带密码加密的 JSON 备份包。 */
    fun exportEncrypted(context: Context, password: String): Pair<Int, String> {
        require(password.isNotEmpty()) { "password required" }
        val exportables = readAll(context).filter { it.isExportable() }
        val arr = JSONArray()
        for (rec in exportables) {
            val pkcs8 = Fido2Ops.unsealWithMasterKey(rec.encryptedPrivateKey!!)
            val obj = JSONObject()
                .put("id", rec.id)
                .put("rpId", rec.rpId)
                .put("rpName", rec.rpName)
                .put("userName", rec.userName)
                .put("userHandle", rec.userHandle ?: JSONObject.NULL)
                .put("createdAt", rec.createdAt)
                .put("signCount", rec.signCount)
                .put("userVerified", rec.userVerified)
                .put("backedUp", rec.backedUp)
                .put("privateKeyPkcs8", Fido2Ops.b64uEncode(pkcs8))
            arr.put(obj)
        }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val key = deriveBackupKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(arr.toString().toByteArray(Charsets.UTF_8))

        val envelope = JSONObject()
            .put("format", BACKUP_FORMAT)
            .put("version", BACKUP_VERSION)
            .put("iterations", PBKDF2_ITERATIONS)
            .put("salt", Fido2Ops.b64uEncode(salt))
            .put("iv", Fido2Ops.b64uEncode(iv))
            .put("data", Fido2Ops.b64uEncode(ct))
        return exportables.size to envelope.toString(2)
    }

    /** 从带密码加密的 JSON 备份包导入通行密钥（重新用本机 Keystore 主密钥封装）。 */
    fun importEncrypted(context: Context, backupJson: String, password: String): Int {
        require(password.isNotEmpty()) { "password required" }
        val env = JSONObject(backupJson)
        if (env.optString("format") != BACKUP_FORMAT) {
            throw IllegalArgumentException("Invalid backup format")
        }
        val iters = env.optInt("iterations", PBKDF2_ITERATIONS).coerceIn(10_000, 1_000_000)
        val salt = Fido2Ops.b64uDecode(env.getString("salt"))
        val iv = Fido2Ops.b64uDecode(env.getString("iv"))
        val ct = Fido2Ops.b64uDecode(env.getString("data"))

        val key = deriveBackupKey(password, salt, iters)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        val plain = cipher.doFinal(ct)
        val arr = JSONArray(String(plain, Charsets.UTF_8))

        val existing = readAll(context).associateBy { it.id }.toMutableMap()
        var count = 0
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val id = o.getString("id")
            val pkcs8 = Fido2Ops.b64uDecode(o.getString("privateKeyPkcs8"))
            val sealed = Fido2Ops.sealWithMasterKey(pkcs8)
            val rec = PasskeyRecord(
                id = id,
                rpId = o.getString("rpId"),
                rpName = o.optString("rpName", o.getString("rpId")),
                userName = o.optString("userName", ""),
                userHandle = if (o.isNull("userHandle")) null else o.optString("userHandle").ifBlank { null },
                createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                signCount = o.optLong("signCount", 0L),
                userVerified = o.optBoolean("userVerified", true),
                encryptedPrivateKey = sealed,
                backedUp = o.optBoolean("backedUp", true)
            )
            existing[id] = rec
            count++
        }
        write(context, existing.values.toList())
        return count
    }

    private fun deriveBackupKey(
        password: String,
        salt: ByteArray,
        iterations: Int = PBKDF2_ITERATIONS
    ): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(bytes, "AES")
    }

    private fun readAll(context: Context): List<PasskeyRecord> = runCatching {
        val f = file(context)
        if (!f.exists()) return emptyList()
        val type = object : TypeToken<List<PasskeyRecord>>() {}.type
        gson.fromJson<List<PasskeyRecord>>(f.readText(Charsets.UTF_8), type) ?: emptyList()
    }.getOrDefault(emptyList())

    private fun write(context: Context, list: List<PasskeyRecord>) {
        runCatching { file(context).writeText(gson.toJson(list), Charsets.UTF_8) }
    }
}
