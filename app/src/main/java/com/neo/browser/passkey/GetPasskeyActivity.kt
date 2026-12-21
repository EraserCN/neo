package com.neo.browser.passkey

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.neo.browser.R
import com.neo.browser.databinding.ActivityGetPasskeyBinding
import com.neo.browser.ui.ThemeAccentHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 登录时从本机已保存凭据中选择一条并签名断言。 */
class GetPasskeyActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TAB_ID = "pk_tab"
        const val EXTRA_REQ_ID = "pk_req"
        const val EXTRA_RP_ID = "pk_rp_id"
        const val EXTRA_ORIGIN = "pk_origin"
        const val EXTRA_CHALLENGE = "pk_challenge"
        const val EXTRA_ALLOW = "pk_allow"
    }

    private lateinit var binding: ActivityGetPasskeyBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeAccentHelper.applyEngineAccentTheme(this)
        window.setBackgroundDrawableResource(android.R.color.transparent)
        window.setDimAmount(0f)
        binding = ActivityGetPasskeyBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.tvTitle.text = getString(R.string.passkey_get_title)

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
        binding.passkeyScrim.setOnClickListener { animateDismiss() }

        val tabId = intent.getIntExtra(EXTRA_TAB_ID, -1)
        val reqId = intent.getIntExtra(EXTRA_REQ_ID, -1)
        val rpId = intent.getStringExtra(EXTRA_RP_ID).orEmpty()
        val origin = intent.getStringExtra(EXTRA_ORIGIN).orEmpty()
        val challenge = intent.getStringExtra(EXTRA_CHALLENGE).orEmpty()
        val allow = intent.getStringArrayExtra(EXTRA_ALLOW)?.toList().orEmpty()
        val records = PasskeyStore.list(this, rpId, allow)

        if (records.isEmpty()) {
            finishWith(tabId, reqId, false, "{\"error\":\"no_passkey\"}")
            return
        }
        val dateFmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
        for (rec in records) {
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                isClickable = true
                isFocusable = true
                background = getDrawable(R.drawable.bg_card)
            }
            val tvName = TextView(this).apply {
                text = rec.displayName()
                textSize = 16f
                setTextColor(getColor(R.color.neo_on_surface))
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val legacyTag = if (!rec.isExportable()) " · ${getString(R.string.passkey_legacy_badge)}" else ""
            val tvMeta = TextView(this).apply {
                text = "${rec.rpId} · ${dateFmt.format(java.util.Date(rec.createdAt))}$legacyTag"
                textSize = 12f
                setTextColor(getColor(R.color.neo_on_surface_muted))
            }
            container.addView(tvName)
            container.addView(tvMeta)
            container.setOnClickListener {
                container.isEnabled = false
                val doSign = {
                    lifecycleScope.launch(Dispatchers.IO) {
                        val (ok, json) = try {
                            true to Fido2Ops.signAssertion(
                                this@GetPasskeyActivity, rpId, origin, challenge, rec.id
                            ).toJson()
                        } catch (t: Throwable) {
                            false to "{\"error\":" + JSONObject.quote(t.message ?: "passkey failed") + "}"
                        }
                        withContext(Dispatchers.Main) { finishWith(tabId, reqId, ok, json) }
                    }
                }
                if (rec.userVerified) {
                    PasskeyAuth.authenticate(this) { ok ->
                        if (ok) doSign() else container.isEnabled = true
                    }
                } else {
                    doSign()
                }
            }
            binding.layoutPasskeyList.addView(
                container,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).also { it.topMargin = dp(4); it.bottomMargin = dp(4) }
            )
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

    private fun finishWith(tabId: Int, reqId: Int, ok: Boolean, json: String) {
        val data = Intent()
            .putExtra(CreatePasskeyActivity.EXTRA_TAB_ID, tabId)
            .putExtra(CreatePasskeyActivity.EXTRA_REQ_ID, reqId)
            .putExtra(CreatePasskeyActivity.EXTRA_OK, ok)
            .putExtra(CreatePasskeyActivity.EXTRA_JSON, json)
        setResult(RESULT_OK, data)
        finish()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
