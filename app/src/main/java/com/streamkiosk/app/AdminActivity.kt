package com.streamkiosk.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.streamkiosk.app.databinding.ActivityAdminBinding

class AdminActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminBinding
    private lateinit var config: AppConfig

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Service runs regardless; notification is optional */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAdminBinding.inflate(layoutInflater)
        setContentView(binding.root)

        config = AppConfig(this)

        populateUi()
        setupListeners()
    }

    private fun populateUi() {
        val blockedCount = intent.getIntExtra(EXTRA_BLOCKED_COUNT, 0)
        val currentUrl = intent.getStringExtra(EXTRA_CURRENT_URL).orEmpty()
        val displayUrl = currentUrl.ifBlank { config.targetUrl.ifBlank { "Not set yet" } }
        binding.tvStats.text = "Ads blocked this session: $blockedCount\nActive URL: $displayUrl"

        binding.etTargetUrl.setText(config.targetUrl)
        binding.switchAdBlock.isChecked = config.adBlockEnabled
        binding.etCustomBlocked.setText(config.customBlockedDomains)
        binding.etAllowlist.setText(config.allowlistDomains)

        binding.switchBlockExternal.isChecked = config.blockExternalApps
        binding.switchLockTask.isChecked = config.lockTaskMode
        binding.switchKeepScreenOn.isChecked = config.keepScreenOn
        binding.switchKeepAliveService.isChecked = config.keepAliveService
        binding.switchAutoBoot.isChecked = config.autoStartOnBoot
        binding.switchAutoReconnect.isChecked = config.autoReconnect

        binding.switchAutoplay.isChecked = config.autoplayMedia
        binding.switchDesktopUa.isChecked = config.desktopUserAgent
        binding.etCustomUa.setText(config.customUserAgent)

        binding.tvDefaultPinWarning.visibility =
            if (config.isPinConfigured()) View.GONE else View.VISIBLE

        renderBookmarks()
    }

    private fun setupListeners() {
        binding.btnSaveAndLaunch.setOnClickListener {
            val rawUrl = binding.etTargetUrl.text?.toString().orEmpty()
            val normalized = AppConfig.normalizeUrl(rawUrl)
            if (normalized.isEmpty()) {
                binding.urlInputLayout.error = "Please enter a valid URL"
                return@setOnClickListener
            }
            binding.urlInputLayout.error = null
            saveAllSettings(normalized)
            config.addBookmark(normalized)

            if (config.keepAliveService) {
                requestNotificationPermissionIfNeeded()
            }

            val intent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            startActivity(intent)
            finish()
        }

        binding.btnSaveBookmark.setOnClickListener {
            val rawUrl = binding.etTargetUrl.text?.toString().orEmpty()
            val normalized = AppConfig.normalizeUrl(rawUrl)
            if (normalized.isEmpty()) {
                binding.urlInputLayout.error = "Enter a URL to add as preset"
                return@setOnClickListener
            }
            binding.urlInputLayout.error = null
            config.addBookmark(normalized)
            binding.etTargetUrl.setText(normalized)
            renderBookmarks()
            Toast.makeText(this, "Preset saved locally", Toast.LENGTH_SHORT).show()
        }

        binding.btnUpdatePin.setOnClickListener {
            val newPin = binding.etNewPin.text?.toString().orEmpty()
            val confirmPin = binding.etConfirmPin.text?.toString().orEmpty()
            if (newPin.length < 4) {
                Toast.makeText(this, "PIN must be at least 4 digits", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (newPin != confirmPin) {
                Toast.makeText(this, "PINs do not match", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            config.setAdminPin(newPin)
            binding.etNewPin.setText("")
            binding.etConfirmPin.setText("")
            binding.tvDefaultPinWarning.visibility = View.GONE
            Toast.makeText(this, "Admin PIN updated", Toast.LENGTH_SHORT).show()
        }

        binding.btnClearCache.setOnClickListener {
            WebView(this).apply {
                clearCache(true)
                clearHistory()
                destroy()
            }
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
            Toast.makeText(this, "Cache and cookies cleared", Toast.LENGTH_SHORT).show()
        }

        binding.btnExitApp.setOnClickListener {
            KeepAliveService.stop(this)
            finishAffinity()
        }
    }

    private fun saveAllSettings(normalizedUrl: String) {
        config.targetUrl = normalizedUrl
        config.adBlockEnabled = binding.switchAdBlock.isChecked
        config.customBlockedDomains = binding.etCustomBlocked.text?.toString().orEmpty()
        config.allowlistDomains = binding.etAllowlist.text?.toString().orEmpty()

        config.blockExternalApps = binding.switchBlockExternal.isChecked
        config.lockTaskMode = binding.switchLockTask.isChecked
        config.keepScreenOn = binding.switchKeepScreenOn.isChecked
        config.keepAliveService = binding.switchKeepAliveService.isChecked
        config.autoStartOnBoot = binding.switchAutoBoot.isChecked
        config.autoReconnect = binding.switchAutoReconnect.isChecked

        config.autoplayMedia = binding.switchAutoplay.isChecked
        config.desktopUserAgent = binding.switchDesktopUa.isChecked
        config.customUserAgent = binding.etCustomUa.text?.toString().orEmpty()
    }

    private fun renderBookmarks() {
        val container = binding.bookmarksContainer
        container.removeAllViews()
        val bookmarks = config.savedBookmarks
        binding.tvPresetsHeader.visibility = if (bookmarks.isEmpty()) View.GONE else View.VISIBLE

        bookmarks.forEach { url ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, 6, 0, 6)
            }

            val label = TextView(this).apply {
                text = url
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
                setOnClickListener {
                    binding.etTargetUrl.setText(url)
                }
            }

            val deleteBtn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "Remove"
                textSize = 11f
                setOnClickListener {
                    config.removeBookmark(url)
                    renderBookmarks()
                }
            }

            row.addView(label)
            row.addView(deleteBtn)
            container.addView(row)
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    companion object {
        const val EXTRA_BLOCKED_COUNT = "extra_blocked_count"
        const val EXTRA_CURRENT_URL = "extra_current_url"
    }
}
