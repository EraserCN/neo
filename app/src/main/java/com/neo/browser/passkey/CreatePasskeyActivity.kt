package com.neo.browser.passkey

import android.content.Intent
import android.os.Bundle
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.neo.browser.R
import com.neo.browser.databinding.ActivityCreatePasskeyBinding
import com.neo.browser.ui.ThemeAccentHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 注册通行密钥确认页：展示来源站点与账号，确认后由 Keystore 生成密钥。 */
class CreatePasskeyActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TAB_ID = "pk_tab"
        const val EXTRA_REQ_ID = "pk_req"
        const val EXTRA_RP_ID = "pk_rp_id"
        const val EXTRA_ORIGIN = "pk_origin"
        const val EXTRA_CHALLENGE = "pk_challenge"
        const val EXTRA_USER_ID = "pk_user_id"
        const val EXTRA_USER_NAME = "pk_user_name"
        const val EXTRA_DISPLAY_NAME = "pk_display_name"
        const val EXTRA_EXCLUDE = "pk_exclude"
        const val EXTRA_UV = "pk_uv"
        const val EXTRA_OK = "pk_ok"
        const val EXTRA_JSON = "pk_json"
    }

    private lateinit var binding: ActivityCreatePasskeyBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeAccentHelper.applyEngineAccentTheme(this)
        window.setBackgroundDrawableResource(android.R.color.transparent)
        window.setDimAmount(0f)
        binding = ActivityCreatePasskeyBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.passkeyScrim.alpha = 0f
        binding.passkeyScrim.animate().alpha(1f).setDuration(220L).start()
        binding.passkeySheet.post {
            binding.passkeySheet.translationY = binding.passkeySheet.height.toFloat().coerceAtLeast(400f)
            binding.passkeySheet.animate()
                .translationY(0f)
                .setDuration(280L)
                .setInterpolator(DecelerateInterpolator(1.8f))
                .start()
        }

        val origin = intent.getStringExtra(EXTRA_ORIGIN).orEmpty()
        val user = intent.getStringExtra(EXTRA_DISPLAY_NAME)
            .orEmpty().ifBlank { intent.getStringExtra(EXTRA_USER_NAME).orEmpty() }
        binding.tvTitle.text = getString(R.string.passkey_create_title)
        binding.tvOrigin.text = getString(R.string.passkey_create_origin_fmt, origin)
        binding.tvUser.text = getString(R.string.passkey_create_user_fmt, user)
        binding.passkeyScrim.setOnClickListener { animateDismiss() }
        binding.btnPasskeyCancel.setOnClickListener { animateDismiss() }
        binding.btnPasskeySave.setOnClickListener {
            binding.btnPasskeySave.isEnabled = false
            if (Fido2Ops.userVerificationAvailable(this)) {
                PasskeyAuth.authenticate(this) { ok ->
                    if (ok) runCreate() else binding.btnPasskeySave.isEnabled = true
                }
            } else {
                runCreate()
            }
        }
    }

    private fun animateDismiss() {
        binding.passkeyScrim.animate().alpha(0f).setDuration(180L).start()
        binding.passkeySheet.animate()
            .translationY(binding.passkeySheet.height.toFloat().coerceAtLeast(400f))
            .setDuration(200L)
            .withEndAction { finish() }
            .start()
    }

    private fun runCreate() {
        val origin = intent.getStringExtra(EXTRA_ORIGIN).orEmpty()
        val reqId = intent.getIntExtra(EXTRA_REQ_ID, -1)
        val tabId = intent.getIntExtra(EXTRA_TAB_ID, -1)
        val rpId = intent.getStringExtra(EXTRA_RP_ID).orEmpty()
        val challenge = intent.getStringExtra(EXTRA_CHALLENGE).orEmpty()
        val userId = intent.getStringExtra(EXTRA_USER_ID).orEmpty()
        val userName = intent.getStringExtra(EXTRA_USER_NAME).orEmpty()
        val displayName = intent.getStringExtra(EXTRA_DISPLAY_NAME).orEmpty()
        val exclude = intent.getStringArrayExtra(EXTRA_EXCLUDE)?.toList().orEmpty()
        val uv = intent.getBooleanExtra(EXTRA_UV, true)
        lifecycleScope.launch(Dispatchers.IO) {
            val (ok, json) = try {
                val r = Fido2Ops.createCredential(
                    this@CreatePasskeyActivity,
                    rpId = rpId,
                    rpName = rpId,
                    origin = origin,
                    challengeB64u = challenge,
                    userIdB64u = userId,
                    userName = userName,
                    displayName = displayName,
                    excludeB64u = exclude,
                    requireUv = uv
                )
                true to r.toJsonCompat()
            } catch (t: Throwable) {
                false to "{\"error\":" + JSONObject.quote(t.message ?: "passkey failed") + "}"
            }
            withContext(Dispatchers.Main) {
                val data = Intent()
                    .putExtra(EXTRA_OK, ok)
                    .putExtra(EXTRA_JSON, json)
                    .putExtra(EXTRA_REQ_ID, reqId)
                    .putExtra(EXTRA_TAB_ID, tabId)
                setResult(RESULT_OK, data)
                finish()
            }
        }
    }
}

private fun Fido2Ops.CreateResult.toJsonCompat(): String =
    "{\"credentialId\":\"$credentialId\",\"attestationObject\":\"$attestationObject\"," +
            "\"clientDataJSON\":\"$clientDataJson\"}"
