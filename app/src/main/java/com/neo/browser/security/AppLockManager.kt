package com.neo.browser.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 指纹锁：随机 AES-256 密钥由 Keystore 生成并存储于 TEE/StrongBox，
 * 密钥本体不出硬件、使用绑定生物识别验证；app 数据文件以该密钥加密落盘。
 *
 * 应用层门禁：每次冷启动必须验证；验证超过用户设定的 timeoutSec 后，
 * 下次 onStart 重新上锁。Keystore 密钥自身的验证有效期取较宽值，
 * 保证会话期间写入不因密钥窗口过期而失败。
 */
object AppLockManager {

    /**
     * 功能应要求整体停用：代码保留但永不调用。
     * 门禁不再显示、设置开关不再可用；仅保留一次性历史加密数据恢复路径
     * （needsDataRecovery），恢复完成后本功能彻底静默。
     */
    const val FORCE_DISABLED = true

    private const val ALIAS = "neo_app_lock_v1"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"

    /** Keystore 密钥验证有效期（秒），宽于应用层门禁，避免会话写入失败。 */
    private const val KEYSTORE_AUTH_TIMEOUT_SEC = 900

    const val DEFAULT_TIMEOUT_SEC = 120

    data class LockMeta(val enabled: Boolean, val sealed: Boolean, val timeoutSec: Int)

    @Volatile
    var lastAuthTimeMs: Long = 0L
        private set

    fun markAuth() {
        lastAuthTimeMs = System.currentTimeMillis()
    }

    private fun dataDir(ctx: Context) = File(ctx.filesDir, "browser_data").apply { mkdirs() }

    private fun metaFile(ctx: Context) = File(dataDir(ctx), "lock_meta.json")

    fun readMeta(ctx: Context): LockMeta {
        return try {
            val f = metaFile(ctx)
            if (!f.exists()) return LockMeta(false, false, DEFAULT_TIMEOUT_SEC)
            val o = JSONObject(f.readText(Charsets.UTF_8))
            LockMeta(
                o.optBoolean("enabled"),
                o.optBoolean("sealed"),
                o.optInt("timeoutSec", DEFAULT_TIMEOUT_SEC)
            )
        } catch (_: Exception) {
            LockMeta(false, false, DEFAULT_TIMEOUT_SEC)
        }
    }

    fun writeMeta(ctx: Context, enabled: Boolean, sealed: Boolean, timeoutSec: Int) {
        val o = JSONObject()
            .put("enabled", enabled)
            .put("sealed", sealed)
            .put("timeoutSec", timeoutSec)
        metaFile(ctx).writeText(o.toString())
    }

    /** 锁已启用且数据已加密落盘（FORCE_DISABLED 时门禁永不生效）。 */
    fun isLockActive(ctx: Context): Boolean {
        if (FORCE_DISABLED) return false
        val m = readMeta(ctx)
        return m.enabled && m.sealed
    }

    /** 历史数据仍处于加密态（功能停用前的遗留状态，需要一次性恢复）。 */
    fun needsDataRecovery(ctx: Context): Boolean {
        val m = readMeta(ctx)
        return m.enabled && m.sealed
    }

    /** 应用层验证是否已超时（超时后 onStart 重新上锁）。 */
    fun isAuthExpired(ctx: Context): Boolean {
        val m = readMeta(ctx)
        if (!m.enabled) return false
        if (m.timeoutSec <= 0) return true
        return System.currentTimeMillis() - lastAuthTimeMs > m.timeoutSec * 1000L
    }

    fun biometricSupported(ctx: Context): Boolean {
        return BiometricManager.from(ctx).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
        ) == BiometricManager.BIOMETRIC_SUCCESS
    }

    /** 生成新的生物识别绑定随机密钥（StrongBox 优先，失败回退 TEE）。 */
    fun ensureKey(): Boolean {
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
            try {
                generateKey(strongBox = true)
            } catch (_: Exception) {
                generateKey(strongBox = false)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun generateKey(strongBox: Boolean) {
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(
                KEYSTORE_AUTH_TIMEOUT_SEC,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
            )
            .setIsStrongBoxBacked(strongBox)
            .build()
        kg.init(spec)
        kg.generateKey()
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return ks.getKey(ALIAS, null) as SecretKey
    }

    /** 加密（IV 前置拼接密文）。验证过期时抛出异常。 */
    fun encrypt(data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        return cipher.iv + cipher.doFinal(data)
    }

    /** 解密。验证过期时抛出异常。 */
    fun decrypt(data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val spec = GCMParameterSpec(128, data, 0, 12)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), spec)
        return cipher.doFinal(data, 12, data.size - 12)
    }

    /** 弹出生物识别验证；成功时自动记录验证时间。 */
    fun promptAuth(activity: FragmentActivity, title: String, onResult: (Boolean) -> Unit) {
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity, executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    markAuth()
                    onResult(true)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onResult(false)
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .setConfirmationRequired(false)
            .build()
        prompt.authenticate(info)
    }
}
