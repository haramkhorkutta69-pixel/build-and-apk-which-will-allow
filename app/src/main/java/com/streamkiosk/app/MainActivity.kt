package com.streamkiosk.app

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.streamkiosk.app.databinding.ActivityMainBinding
import com.streamkiosk.app.databinding.DialogPinBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var config: AppConfig
    private lateinit var adBlocker: AdBlocker

    private var customVideoView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var loadedUrl: String = ""
    private var adminTapCount = 0
    private var lastAdminTapMs = 0L

    private var isVolumeUpHeld = false
    private var isVolumeDownHeld = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val reconnectRunnable = Runnable {
        if (!isFinishing && !isDestroyed && config.targetUrl.isNotEmpty()) {
            binding.offlineOverlay.visibility = View.GONE
            binding.webView.reload()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        config = AppConfig(this)
        adBlocker = AdBlocker(this).also { it.loadAsync(config) }

        setupBackNavigation()
        setupWebView()
        setupControls()
        applyWindowSettings()

        if (config.targetUrl.isEmpty()) {
            // First run: go straight to Admin so user can set the URL locally.
            startActivity(Intent(this, AdminActivity::class.java))
        } else {
            loadConfiguredUrl(force = true)
        }
    }

    override fun onResume() {
        super.onResume()
        adBlocker.updateCustomRules(config)
        applyWindowSettings()
        applyWebViewDynamicSettings()
        syncKeepAliveService()
        applyLockTaskIfEnabled()

        if (config.targetUrl.isNotEmpty()) {
            loadConfiguredUrl(force = false)
        } else {
            binding.offlineDetail.text = "No URL configured yet. Tap Admin to add your URL."
            binding.offlineOverlay.visibility = View.VISIBLE
        }
        binding.webView.onResume()
        binding.webView.resumeTimers()
    }

    override fun onPause() {
        super.onPause()
        // Keep timers active if Keep-Alive service is running so streams do not stall unnecessarily.
        if (!config.keepAliveService) {
            binding.webView.onPause()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(reconnectRunnable)
        binding.webView.apply {
            stopLoading()
            destroy()
        }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enterImmersiveMode()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> isVolumeUpHeld = true
            KeyEvent.KEYCODE_VOLUME_DOWN -> isVolumeDownHeld = true
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> {
                showAdminPinDialog()
                return true
            }
        }
        if (isVolumeUpHeld && isVolumeDownHeld) {
            isVolumeUpHeld = false
            isVolumeDownHeld = false
            showAdminPinDialog()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> isVolumeUpHeld = false
            KeyEvent.KEYCODE_VOLUME_DOWN -> isVolumeDownHeld = false
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customVideoView != null) {
                    exitFullscreenVideo()
                    return
                }
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                }
                // Intentionally do nothing when at root history: Never leave app.
            }
        })
    }

    private fun setupControls() {
        binding.adminHotspot.setOnClickListener {
            val now = System.currentTimeMillis()
            if (now - lastAdminTapMs > ADMIN_TAP_WINDOW_MS) {
                adminTapCount = 0
            }
            lastAdminTapMs = now
            adminTapCount++
            if (adminTapCount >= ADMIN_TAP_THRESHOLD) {
                adminTapCount = 0
                showAdminPinDialog()
            }
        }

        binding.btnRetryNow.setOnClickListener {
            mainHandler.removeCallbacks(reconnectRunnable)
            binding.offlineOverlay.visibility = View.GONE
            if (binding.webView.url.isNullOrBlank()) {
                loadConfiguredUrl(force = true)
            } else {
                binding.webView.reload()
            }
        }

        binding.btnOfflineAdmin.setOnClickListener {
            showAdminPinDialog()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val webView = binding.webView
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        webView.isHapticFeedbackEnabled = false
        webView.scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            mediaPlaybackRequiresUserGesture = !config.autoplayMedia
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = false
            }
        }

        // Prevent random APK / file download intents from leaving the WebView.
        webView.setDownloadListener { _, _, _, _, _ ->
            // Blocked to keep kiosk locked in-app.
        }

        webView.webViewClient = KioskWebViewClient()
        webView.webChromeClient = KioskWebChromeClient()
    }

    private fun applyWebViewDynamicSettings() {
        val settings = binding.webView.settings
        settings.mediaPlaybackRequiresUserGesture = !config.autoplayMedia

        val customUa = config.customUserAgent
        settings.userAgentString = when {
            customUa.isNotEmpty() -> customUa
            config.desktopUserAgent -> DESKTOP_USER_AGENT
            else -> WebSettings.getDefaultUserAgent(this)
        }
    }

    private fun applyWindowSettings() {
        if (config.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            binding.rootContainer.keepScreenOn = true
            binding.webView.keepScreenOn = true
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            binding.rootContainer.keepScreenOn = false
            binding.webView.keepScreenOn = false
        }
        enterImmersiveMode()
    }

    private fun enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.rootContainer)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun loadConfiguredUrl(force: Boolean) {
        val target = config.targetUrl
        if (target.isEmpty()) return
        if (force || target != loadedUrl) {
            loadedUrl = target
            binding.offlineOverlay.visibility = View.GONE
            binding.webView.loadUrl(target)
        }
    }

    private fun syncKeepAliveService() {
        if (config.keepAliveService && config.targetUrl.isNotEmpty()) {
            KeepAliveService.start(this)
        } else {
            KeepAliveService.stop(this)
        }
    }

    private fun applyLockTaskIfEnabled() {
        if (!config.lockTaskMode) return
        try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            if (am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_NONE) {
                startLockTask()
            }
        } catch (_: Exception) {
            // Device may disallow automatic screen pinning if user declined or not Device Owner.
        }
    }

    private fun stopLockTaskSafely() {
        try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            if (am.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE) {
                stopLockTask()
            }
        } catch (_: Exception) {
        }
    }

    private fun showAdminPinDialog() {
        val dialogBinding = DialogPinBinding.inflate(layoutInflater)
        if (!config.isPinConfigured()) {
            dialogBinding.tvPinHintNote.visibility = View.VISIBLE
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.enter_admin_pin)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.unlock, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            dialogBinding.etAdminPin.requestFocus()
            val unlockBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            unlockBtn.setOnClickListener {
                val entered = dialogBinding.etAdminPin.text?.toString().orEmpty()
                if (config.verifyPin(entered)) {
                    dialog.dismiss()
                    openAdminPanel()
                } else {
                    dialogBinding.pinInputLayout.error = getString(R.string.wrong_pin)
                    dialogBinding.etAdminPin.setText("")
                }
            }
        }
        dialog.show()
    }

    private fun openAdminPanel() {
        stopLockTaskSafely()
        val intent = Intent(this, AdminActivity::class.java).apply {
            putExtra(AdminActivity.EXTRA_BLOCKED_COUNT, adBlocker.blockedCount.get())
            putExtra(AdminActivity.EXTRA_CURRENT_URL, binding.webView.url ?: loadedUrl)
        }
        startActivity(intent)
    }

    private fun exitFullscreenVideo() {
        customVideoView?.let { videoView ->
            binding.fullscreenVideoContainer.removeView(videoView)
            binding.fullscreenVideoContainer.visibility = View.GONE
            customVideoView = null
            customViewCallback?.onCustomViewHidden()
            customViewCallback = null
            enterImmersiveMode()
        }
    }

    private inner class KioskWebViewClient : WebViewClient() {

        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?
        ): WebResourceResponse? {
            val req = request ?: return super.shouldInterceptRequest(view, null)
            val url = req.url?.toString() ?: return super.shouldInterceptRequest(view, req)

            if (config.adBlockEnabled && adBlocker.isAdRequest(url, req.isForMainFrame)) {
                return adBlocker.emptyResponse()
            }
            return super.shouldInterceptRequest(view, req)
        }

        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?
        ): Boolean {
            val uri = request?.url ?: return false
            val url = uri.toString()
            val scheme = uri.scheme?.lowercase().orEmpty()

            // Block external app schemes (intent://, market://, mailto:, tel:, etc.) -> Never leave app.
            if (scheme !in ALLOWED_SCHEMES) {
                if (config.blockExternalApps) {
                    return true
                }
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } catch (_: Exception) {
                    true
                }
            }

            // Block main-frame redirects to ad / popunder domains.
            if (config.adBlockEnabled && adBlocker.isAdRequest(url, isMainFrame = true)) {
                return true
            }

            // Keep all HTTP/HTTPS navigation inside this WebView.
            return false
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            mainHandler.removeCallbacks(reconnectRunnable)
            binding.offlineOverlay.visibility = View.GONE
            if (config.adBlockEnabled) {
                view?.evaluateJavascript(AdBlocker.COSMETIC_AND_POPUP_SCRIPT, null)
            }
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            if (config.adBlockEnabled) {
                view?.evaluateJavascript(AdBlocker.COSMETIC_AND_POPUP_SCRIPT, null)
            }
            CookieManager.getInstance().flush()
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?
        ) {
            super.onReceivedError(view, request, error)
            if (request?.isForMainFrame == true) {
                binding.offlineDetail.text = error?.description?.toString().orEmpty().ifBlank {
                    getString(R.string.offline_subtitle)
                }
                binding.offlineOverlay.visibility = View.VISIBLE
                if (config.autoReconnect) {
                    mainHandler.removeCallbacks(reconnectRunnable)
                    mainHandler.postDelayed(reconnectRunnable, RECONNECT_DELAY_MS)
                }
            }
        }

        override fun onRenderProcessGone(
            view: WebView?,
            detail: RenderProcessGoneDetail?
        ): Boolean {
            // Recover automatically if WebView renderer crashes during heavy streaming.
            Toast.makeText(
                this@MainActivity,
                "Stream renderer restarted",
                Toast.LENGTH_SHORT
            ).show()
            recreate()
            return true
        }
    }

    private inner class KioskWebChromeClient : WebChromeClient() {

        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            super.onProgressChanged(view, newProgress)
            if (newProgress in 1..99) {
                binding.loadingProgress.visibility = View.VISIBLE
                binding.loadingProgress.progress = newProgress
            } else {
                binding.loadingProgress.visibility = View.GONE
            }
        }

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            if (customVideoView != null) {
                callback?.onCustomViewHidden()
                return
            }
            customVideoView = view
            customViewCallback = callback
            binding.fullscreenVideoContainer.addView(view)
            binding.fullscreenVideoContainer.visibility = View.VISIBLE
            enterImmersiveMode()
        }

        override fun onHideCustomView() {
            exitFullscreenVideo()
        }

        override fun onPermissionRequest(request: PermissionRequest?) {
            if (request == null) return
            val allowedResources = request.resources.filter {
                it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID ||
                    it == PermissionRequest.RESOURCE_AUDIO_CAPTURE ||
                    it == PermissionRequest.RESOURCE_VIDEO_CAPTURE
            }.toTypedArray()

            if (allowedResources.isNotEmpty()) {
                runOnUiThread { request.grant(allowedResources) }
            } else {
                super.onPermissionRequest(request)
            }
        }

        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message?
        ): Boolean {
            // Intercept target="_blank" / window.open so legitimate links open inside this WebView
            // and ad popunders are dropped silently. Never open an external browser.
            if (!isUserGesture) {
                return false
            }

            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
            val tempWebView = WebView(this@MainActivity)
            tempWebView.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    tempView: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val targetUrl = request?.url?.toString()
                    handlePopupUrl(targetUrl)
                    tempWebView.destroy()
                    return true
                }

                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(tempView: WebView?, url: String?): Boolean {
                    handlePopupUrl(url)
                    tempWebView.destroy()
                    return true
                }
            }
            transport.webView = tempWebView
            resultMsg.sendToTarget()
            return true
        }

        private fun handlePopupUrl(url: String?) {
            if (url.isNullOrBlank()) return
            val scheme = Uri.parse(url).scheme?.lowercase().orEmpty()
            if (scheme !in ALLOWED_SCHEMES) return
            if (config.adBlockEnabled && adBlocker.isAdRequest(url, isMainFrame = true)) return
            binding.webView.loadUrl(url)
        }
    }

    companion object {
        private const val ADMIN_TAP_THRESHOLD = 5
        private const val ADMIN_TAP_WINDOW_MS = 2500L
        private const val RECONNECT_DELAY_MS = 5000L

        private val ALLOWED_SCHEMES = setOf("http", "https", "file", "about", "blob", "data")

        private const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }
}
