package com.streamkiosk.app

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Local in-app ad, tracker, popunder, and video-ad blocker.
 * Uses an O(1) host lookup set loaded from assets plus URL pattern matching
 * and cosmetic CSS/JS injection while preserving video/HLS/DASH playback.
 */
class AdBlocker(private val context: Context) {

    @Volatile
    private var defaultBlockedHosts: Set<String> = emptySet()

    @Volatile
    private var customBlockedHosts: Set<String> = emptySet()

    @Volatile
    private var allowlistedHosts: Set<String> = emptySet()

    val blockedCount = AtomicInteger(0)

    private val loaderExecutor = Executors.newSingleThreadExecutor()

    fun loadAsync(config: AppConfig) {
        updateCustomRules(config)
        if (defaultBlockedHosts.isNotEmpty()) return

        loaderExecutor.execute {
            val hosts = HashSet<String>(1024)
            try {
                context.assets.open(HOST_LIST_ASSET).bufferedReader().useLines { lines ->
                    lines.forEach { raw ->
                        val line = raw.trim().lowercase()
                        if (line.isNotEmpty() && !line.startsWith("#")) {
                            hosts.add(line)
                        }
                    }
                }
            } catch (_: Exception) {
                // Keep any fallback rules below active even if asset read fails.
            }
            hosts.addAll(FALLBACK_HOSTS)
            defaultBlockedHosts = hosts
        }
    }

    fun updateCustomRules(config: AppConfig) {
        customBlockedHosts = parseDomainList(config.customBlockedDomains)
        allowlistedHosts = parseDomainList(config.allowlistDomains)
    }

    fun resetCounter() {
        blockedCount.set(0)
    }

    fun isAdRequest(urlString: String, isMainFrame: Boolean = false): Boolean {
        val uri = try {
            Uri.parse(urlString)
        } catch (_: Exception) {
            return false
        }

        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false

        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false

        if (matchesDomainSet(host, allowlistedHosts)) {
            return false
        }

        if (matchesDomainSet(host, customBlockedHosts) || matchesDomainSet(host, defaultBlockedHosts)) {
            blockedCount.incrementAndGet()
            return true
        }

        if (isMainFrame) {
            return false
        }

        val lowerUrl = urlString.lowercase()
        val pathAndQuery = ((uri.path ?: "") + "?" + (uri.query ?: "")).lowercase()

        // Avoid blocking actual media segment / playlist files unless served from a blocked ad host.
        val isMediaStreamAsset = STREAM_EXTENSIONS.any { ext ->
            val pathOnly = (uri.path ?: "").lowercase()
            pathOnly.endsWith(ext)
        }
        if (isMediaStreamAsset && !VIDEO_AD_PATTERNS.any { lowerUrl.contains(it) }) {
            return false
        }

        if (URL_AD_PATTERNS.any { pathAndQuery.contains(it) } ||
            AD_HOST_KEYWORDS.any { host.contains(it) }
        ) {
            blockedCount.incrementAndGet()
            return true
        }

        return false
    }

    fun emptyResponse(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "utf-8",
            200,
            "OK",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(ByteArray(0))
        )
    }

    private fun parseDomainList(raw: String): Set<String> {
        if (raw.isBlank()) return emptySet()
        return raw.split(',', '\n', ';', ' ')
            .asSequence()
            .map { it.trim().lowercase().removePrefix("http://").removePrefix("https://").substringBefore('/') }
            .filter { it.isNotEmpty() && it.contains('.') }
            .toSet()
    }

    private fun matchesDomainSet(host: String, domainSet: Set<String>): Boolean {
        if (domainSet.isEmpty()) return false
        var current = host
        while (true) {
            if (domainSet.contains(current)) return true
            val dotIndex = current.indexOf('.')
            if (dotIndex < 0 || dotIndex == current.length - 1) break
            current = current.substring(dotIndex + 1)
        }
        return false
    }

    companion object {
        private const val HOST_LIST_ASSET = "adblock_hosts.txt"

        private val STREAM_EXTENSIONS = listOf(
            ".m3u8", ".mpd", ".ts", ".m4s", ".mp4", ".webm", ".ogg", ".mp3", ".aac", ".vtt", ".srt"
        )

        private val VIDEO_AD_PATTERNS = listOf(
            "vast", "vpaid", "vmap", "preroll", "midroll", "postroll", "/pagead/", "ima3.js", "imasdk"
        )

        private val AD_HOST_KEYWORDS = listOf(
            "adserver.", "adservice.", "ads.", "adx.", "popads", "popcash", "adsystem", "doubleclick"
        )

        private val URL_AD_PATTERNS = listOf(
            "/pagead/",
            "/ads/vast",
            "/vast.xml",
            "/vmap.xml",
            "/vpaid",
            "/ad-banner",
            "/adbanner",
            "/popunder",
            "/popup.js",
            "/pop.js",
            "/ads.js",
            "/adview",
            "/adclick",
            "/doubleclick/",
            "googlesyndication.com/pagead",
            "imasdk.googleapis.com",
            "ad_type=",
            "ad_tag=",
            "vast_url=",
            "correlator="
        )

        private val FALLBACK_HOSTS = setOf(
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "adservice.google.com",
            "imasdk.googleapis.com",
            "popads.net",
            "popcash.net",
            "propellerads.com",
            "exoclick.com",
            "adsterra.com",
            "taboola.com",
            "outbrain.com",
            "mgid.com",
            "criteo.com",
            "scorecardresearch.com"
        )

        /**
         * Injected into loaded pages when AdBlock is enabled:
         * 1. Blocks popunder/popup window.open calls cleanly.
         * 2. Hides common ad containers, overlays, and banners without touching <video> players.
         */
        val COSMETIC_AND_POPUP_SCRIPT: String = """
            (function() {
                if (window.__streamKioskAdBlockInstalled) return;
                window.__streamKioskAdBlockInstalled = true;

                try {
                    const origOpen = window.open;
                    window.open = function(url) {
                        if (!url || typeof url !== 'string') return null;
                        try {
                            const target = new URL(url, window.location.href);
                            if (target.origin === window.location.origin) {
                                window.location.href = target.href;
                            }
                        } catch (e) {}
                        return null;
                    };
                } catch (e) {}

                const styleId = '__stream_kiosk_adblock_css';
                function injectCss() {
                    if (document.getElementById(styleId)) return;
                    const style = document.createElement('style');
                    style.id = styleId;
                    style.textContent = [
                        'ins.adsbygoogle',
                        '[id^="google_ads_"]',
                        '[id^="div-gpt-ad"]',
                        '[class*="ad-banner"]',
                        '[class*="ad-slot"]',
                        '[class*="ad-wrapper"]:not(:has(video))',
                        '[data-ad-slot]',
                        '[data-google-query-id]',
                        'iframe[src*="doubleclick.net"]',
                        'iframe[src*="googlesyndication.com"]',
                        'iframe[src*="adnxs.com"]',
                        'iframe[src*="exoclick.com"]',
                        'iframe[src*="popads.net"]',
                        'iframe[src*="taboola.com"]',
                        'iframe[src*="outbrain.com"]',
                        '.taboola-widget',
                        '.OUTBRAIN',
                        '#taboola-below-article-thumbnails',
                        '.mgbox'
                    ].join(',') + ' { display: none !important; visibility: hidden !important; width: 0 !important; height: 0 !important; pointer-events: none !important; }';
                    (document.head || document.documentElement).appendChild(style);
                }

                function removeAdIframes() {
                    const iframes = document.querySelectorAll('iframe');
                    for (let i = 0; i < iframes.length; i++) {
                        const src = (iframes[i].getAttribute('src') || '').toLowerCase();
                        if (
                            src.includes('doubleclick') ||
                            src.includes('googlesyndication') ||
                            src.includes('popads') ||
                            src.includes('popcash') ||
                            src.includes('exoclick') ||
                            src.includes('adsterra') ||
                            src.includes('taboola') ||
                            src.includes('outbrain')
                        ) {
                            iframes[i].remove();
                        }
                    }
                }

                injectCss();
                if (document.readyState === 'loading') {
                    document.addEventListener('DOMContentLoaded', function() {
                        injectCss();
                        removeAdIframes();
                    }, { once: true });
                } else {
                    removeAdIframes();
                }

                try {
                    const observer = new MutationObserver(function() {
                        removeAdIframes();
                    });
                    observer.observe(document.documentElement, { childList: true, subtree: true });
                } catch (e) {}
            })();
        """.trimIndent()
    }
}
