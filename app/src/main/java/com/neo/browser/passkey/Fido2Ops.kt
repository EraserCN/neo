package com.neo.browser.passkey

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 原生 WebAuthn（FIDO2）操作：
 * - 新建通行密钥使用应用层可导出 P-256 密钥对（PKCS#8），经 AndroidKeyStore AES-256-GCM 主密钥
 *   加密后存入 PasskeyStore（支持带密码加密导出/导入与多设备备份）；
 * - 向下兼容旧版直接保存在 AndroidKeyStore 的不可导出密钥；
 * - 断言签名 ECDSA P-256/SHA-256，注册使用 "none" 自证明。
 */
object Fido2Ops {

    private const val KS = "AndroidKeyStore"
    private const val MASTER_ALIAS = "neo_pk_master_v1"

    class PasskeyException(message: String) : Exception(message)

    fun b64uDecode(s: String): ByteArray {
        var t = s.trim().replace('-', '+').replace('_', '/')
        while (t.length % 4 != 0) t += "="
        return android.util.Base64.decode(t, android.util.Base64.DEFAULT)
    }

    fun b64uEncode(b: ByteArray): String = android.util.Base64.encodeToString(
        b,
        android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
    )

    fun userVerificationAvailable(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
        ) == BiometricManager.BIOMETRIC_SUCCESS

    private fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        parts.forEach { md.update(it) }
        return md.digest()
    }

    // --- 极简 CBOR 编码（仅 attestation / COSE 公钥所需类型） ---
    private fun head(major: Int, value: Long): ByteArray = when {
        value < 24 -> byteArrayOf(((major shl 5) or value.toInt()).toByte())
        value < 256 -> byteArrayOf(((major shl 5) or 24).toByte(), value.toByte())
        value < 65536 -> byteArrayOf(
            ((major shl 5) or 25).toByte(), (value shr 8).toByte(), value.toByte()
        )

        else -> byteArrayOf(
            ((major shl 5) or 26).toByte(), (value shr 24).toByte(), (value shr 16).toByte(),
            (value shr 8).toByte(), value.toByte()
        )
    }

    private fun cUint(v: Long) = head(0, v)
    private fun cNint(v: Long) = head(1, -1 - v)
    private fun cText(s: String): ByteArray {
        val b = s.toByteArray(Charsets.UTF_8)
        return head(3, b.size.toLong()) + b
    }

    private fun cBytes(b: ByteArray): ByteArray {
        val len = if (b.size >= 65536) throw PasskeyException("cbor blob too large") else head(2, b.size.toLong())
        return len + b
    }

    private fun fixed32(v: BigInteger): ByteArray {
        val b = v.toByteArray()
        return when {
            b.size == 32 -> b
            b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
            else -> ByteArray(32 - b.size) + b
        }
    }

    private fun cosePublicKey(pub: ECPublicKey): ByteArray =
        head(5, 5) +
                cUint(1) + cUint(2) + cUint(3) + cNint(-7) + cNint(-1) + cUint(1) +
                cNint(-2) + cBytes(fixed32(pub.w.affineX)) +
                cNint(-3) + cBytes(fixed32(pub.w.affineY))

    private fun clientDataJson(type: String, challengeB64u: String, origin: String): ByteArray =
        ("{\"type\":\"" + type + "\",\"challenge\":\"" + challengeB64u +
                "\",\"origin\":" + org.json.JSONObject.quote(origin) +
                ",\"crossOrigin\":false}").toByteArray(Charsets.UTF_8)

    private fun authDataHeader(rpIdHash: ByteArray, flags: Int, signCount: Long): ByteArray =
        rpIdHash + byteArrayOf(flags.toByte()) + byteArrayOf(
            (signCount shr 24).toByte(), (signCount shr 16).toByte(),
            (signCount shr 8).toByte(), signCount.toByte()
        )

    private fun getOrCreateMasterKey(): SecretKey {
        val ks = KeyStore.getInstance(KS).apply { load(null) }
        (ks.getKey(MASTER_ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KS)
        kg.init(
            KeyGenParameterSpec.Builder(
                MASTER_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(false)
                .build()
        )
        return kg.generateKey()
    }

    /** 使用本机 AndroidKeyStore 主密钥加密私钥（返回 iv + ciphertext 的 base64url）。 */
    fun sealWithMasterKey(plain: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain)
        return b64uEncode(iv + ct)
    }

    /** 使用本机 AndroidKeyStore 主密钥解密私钥。 */
    fun unsealWithMasterKey(sealedB64u: String): ByteArray {
        val raw = b64uDecode(sealedB64u)
        if (raw.size <= 12) throw PasskeyException("corrupted key data")
        val iv = raw.copyOfRange(0, 12)
        val ct = raw.copyOfRange(12, raw.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ct)
    }

    data class CreateResult(
        val credentialId: String,
        val attestationObject: String,
        val clientDataJson: String
    )

    /** 注册：生成可导出 P-256 密钥对（经 Keystore 主密钥加密存储）并产出 "none" 格式 attestation。 */
    fun createCredential(
        context: Context,
        rpId: String,
        rpName: String,
        origin: String,
        challengeB64u: String,
        userIdB64u: String,
        userName: String,
        displayName: String,
        excludeB64u: List<String>,
        requireUv: Boolean
    ): CreateResult {
        if (rpId.isBlank()) throw PasskeyException("missing rpId")
        val exclude = excludeB64u.filter { it.isNotBlank() }.map { b64uDecode(it) }
        val credId = ByteArray(16).also { SecureRandom().nextBytes(it) }
        if (exclude.any { it.contentEquals(credId) }) throw PasskeyException("credential already exists")

        val uv = requireUv && userVerificationAvailable(context)
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        val kp = kpg.generateKeyPair()
        val pub = kp.public as? ECPublicKey ?: throw PasskeyException("invalid generated key")
        val pkcs8 = kp.private.encoded ?: throw PasskeyException("private key not exportable")
        val sealedKey = sealWithMasterKey(pkcs8)

        val cdj = clientDataJson("webauthn.create", challengeB64u, origin)
        // UP(0x01) | BE(0x08) | BS(0x10) | AT(0x40) | UV(0x04)?
        val flags = 0x01 or 0x08 or 0x10 or 0x40 or if (uv) 0x04 else 0
        val authData = authDataHeader(sha256(rpId.toByteArray(Charsets.UTF_8)), flags, 0) +
                ByteArray(16) + // AAGUID（零值）
                byteArrayOf((credId.size shr 8).toByte(), credId.size.toByte()) +
                credId +
                cosePublicKey(pub)

        val attestation = head(5, 3) +
                cText("fmt") + cText("none") +
                cText("attStmt") + head(5, 0) +
                cText("authData") + cBytes(authData)

        PasskeyStore.add(
            context,
            PasskeyRecord(
                id = b64uEncode(credId),
                rpId = rpId,
                rpName = rpName,
                userName = displayName.ifBlank { userName },
                userHandle = userIdB64u.ifBlank { null },
                createdAt = System.currentTimeMillis(),
                signCount = 0,
                userVerified = uv,
                encryptedPrivateKey = sealedKey,
                backedUp = true
            )
        )
        return CreateResult(b64uEncode(credId), b64uEncode(attestation), b64uEncode(cdj))
    }

    data class GetResult(
        val credentialId: String,
        val authenticatorData: String,
        val clientDataJson: String,
        val signature: String,
        val userHandle: String?
    ) {
        fun toJson(): String =
            "{\"credentialId\":\"$credentialId\",\"authenticatorData\":\"$authenticatorData\"," +
                    "\"clientDataJSON\":\"$clientDataJson\",\"signature\":\"$signature\"," +
                    "\"userHandle\":" + (userHandle?.let { "\"$it\"" } ?: "null") + "}"
    }

    /** 登录：对指定（或唯一）凭据签名断言。 */
    fun signAssertion(
        context: Context,
        rpId: String,
        origin: String,
        challengeB64u: String,
        credentialId: String
    ): GetResult {
        val rec = PasskeyStore.get(context, credentialId) ?: throw PasskeyException("no passkey")
        if (rec.rpId != rpId) throw PasskeyException("rpId mismatch")
        val privateKey: PrivateKey = if (!rec.encryptedPrivateKey.isNullOrBlank()) {
            val pkcs8 = unsealWithMasterKey(rec.encryptedPrivateKey)
            KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
        } else {
            val ks = KeyStore.getInstance(KS).apply { load(null) }
            ks.getKey(rec.alias(), null) as? PrivateKey
                ?: throw PasskeyException("missing keystore key")
        }
        val cdj = clientDataJson("webauthn.get", challengeB64u, origin)
        // UP(0x01) | (BE|BS if backedUp) | UV(0x04)?
        val flags = 0x01 or (if (rec.backedUp) 0x18 else 0) or (if (rec.userVerified) 0x04 else 0)
        val nextCount = rec.signCount + 1
        val authData = authDataHeader(sha256(rpId.toByteArray(Charsets.UTF_8)), flags, nextCount)
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(privateKey)
        sig.update(authData)
        sig.update(sha256(cdj))
        val signature = sig.sign()
        PasskeyStore.updateSignCount(context, rec.id, nextCount)
        return GetResult(
            credentialId = rec.id,
            authenticatorData = b64uEncode(authData),
            clientDataJson = b64uEncode(cdj),
            signature = b64uEncode(signature),
            userHandle = rec.userHandle
        )
    }
}
