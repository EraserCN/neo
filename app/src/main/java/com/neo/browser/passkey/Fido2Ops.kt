package com.neo.browser.passkey

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import java.math.BigInteger
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec

/**
 * 原生 WebAuthn（FIDO2）操作：密钥由 Android Keystore（TEE）生成与保管，
 * 断言签名 ECDSA P-256/SHA-256，注册使用 "none" 自证明。
 * 不依赖 GMS、系统 Credential Manager 或任何 hook，配合注入脚本
 * assets/neo_passkey_intercept.js 实现免 hook 的通行密钥注册/登录。
 */
object Fido2Ops {

    private const val KS = "AndroidKeyStore"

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

    private fun genKey(alias: String, uv: Boolean, strongBox: Boolean) {
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KS)
        val b = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(uv)
            .setInvalidatedByBiometricEnrollment(false)
        if (uv) {
            b.setUserAuthenticationParameters(
                60,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
            )
        }
        if (strongBox && Build.VERSION.SDK_INT >= 28) b.setIsStrongBoxBacked(true)
        kpg.initialize(b.build())
        kpg.generateKeyPair()
    }

    data class CreateResult(
        val credentialId: String,
        val attestationObject: String,
        val clientDataJson: String
    )

    /** 注册：生成 Keystore 密钥并产出 "none" 格式 attestation。 */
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
        val alias = "neo_pk_" + b64uEncode(credId)
        val ks = KeyStore.getInstance(KS).apply { load(null) }
        var created = false
        runCatching { genKey(alias, uv, strongBox = true) }.onSuccess { created = true }
        if (!created) runCatching { genKey(alias, uv, strongBox = false) }.onSuccess { created = true }
        if (!created) throw PasskeyException("keystore keygen failed")

        // AndroidKeyStore 的 getKey() 返回私钥包装类，公钥需从证书取
        val pub = KeyStore.getInstance(KS).apply { load(null) }
            .getCertificate(alias)?.publicKey as? ECPublicKey
            ?: throw PasskeyException("no public key in keystore")
        val challenge = b64uDecode(challengeB64u)
        val cdj = clientDataJson("webauthn.create", challengeB64u, origin)
        val flags = 0x01 or 0x10 or if (uv) 0x02 else 0 // UP | AT | UV?
        val authData = authDataHeader(sha256(rpId.toByteArray(Charsets.UTF_8)), flags, 0) +
                ByteArray(16) + // AAGUID（零值，表示非认证器联盟注册）
                byteArrayOf((credId.size shr 8).toByte(), credId.size.toByte()) +
                credId +
                cosePublicKey(pub)

        if (uv) {
            // 触发一次 Keystore 用户验证（生物识别/锁屏凭据），兑现 UV 承诺
            val sig = Signature.getInstance("SHA256withECDSA")
            sig.initSign(ks.getKey(alias, null) as java.security.PrivateKey)
            sig.update(authData)
            sig.update(sha256(cdj))
            sig.sign()
        }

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
                userVerified = uv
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
        val ks = KeyStore.getInstance(KS).apply { load(null) }
        val challenge = b64uDecode(challengeB64u)
        val cdj = clientDataJson("webauthn.get", challengeB64u, origin)
        val flags = 0x01 or if (rec.userVerified) 0x02 else 0 // UP | UV?
        val authData = authDataHeader(sha256(rpId.toByteArray(Charsets.UTF_8)), flags, rec.signCount)
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(ks.getKey(rec.alias(), null) as java.security.PrivateKey)
        sig.update(authData)
        sig.update(sha256(cdj))
        val signature = sig.sign()
        PasskeyStore.updateSignCount(context, rec.id, rec.signCount + 1)
        return GetResult(
            credentialId = rec.id,
            authenticatorData = b64uEncode(authData),
            clientDataJson = b64uEncode(cdj),
            signature = b64uEncode(signature),
            userHandle = rec.userHandle
        )
    }
}
