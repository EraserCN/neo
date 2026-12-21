package com.neo.browser.passkey

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

/** 本机保存的通行密钥元数据（密钥本体在 Android Keystore，alias = "neo_pk_" + id）。 */
data class PasskeyRecord(
    val id: String,
    val rpId: String,
    val rpName: String,
    val userName: String,
    val userHandle: String?,
    val createdAt: Long,
    val signCount: Long,
    val userVerified: Boolean
) {
    fun alias(): String = "neo_pk_" + id
    fun displayName(): String = userName.ifBlank { rpName }
}

object PasskeyStore {

    private val gson = Gson()

    private fun file(context: Context): File =
        File(context.filesDir, "passkeys/passkeys.json").apply { parentFile?.mkdirs() }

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

    fun updateSignCount(context: Context, id: String, count: Long) {
        write(context, readAll(context).map { if (it.id == id) it.copy(signCount = count) else it })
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
