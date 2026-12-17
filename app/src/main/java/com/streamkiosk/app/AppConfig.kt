package com.streamkiosk.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Local-only persistent configuration backed by SharedPreferences.
 * Stores target URL, saved URL presets, hashed Admin PIN, AdBlock settings,
 * Kiosk ("never leave app") controls, and WebView streaming options.
 */
class AppConfig(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var targetUrl: String
        get() = prefs.getString(KEY_TARGET_URL, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_TARGET_URL, normalizeUrl(value)).apply()

    var adBlockEnabled: Boolean
        get() = prefs.getBoolean(KEY_ADBLOCK_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_ADBLOCK_ENABLED, value).apply()

    var customBlockedDomains: String
        get() = prefs.getString(KEY_CUSTOM_BLOCKED, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CUSTOM_BLOCKED, value).apply()

    var allowlistDomains: String
        get() = prefs.getString(KEY_ALLOWLIST, "") ?: ""
        set(value) = prefs.edit().putString(KEY_ALLOWLIST, value).apply()

    var blockExternalApps: Boolean
        get() = prefs.getBoolean(KEY_BLOCK_EXTERNAL_APPS, true)
        set(value) = prefs.edit().putBoolean(KEY_BLOCK_EXTERNAL_APPS, value).apply()

    var lockTaskMode: Boolean
        get() = prefs.getBoolean(KEY_LOCK_TASK_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_LOCK_TASK_MODE, value).apply()

    var keepScreenOn: Boolean
        get() = prefs.getBoolean(KEY_KEEP_SCREEN_ON, true)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, value).apply()

    var keepAliveService: Boolean
        get() = prefs.getBoolean(KEY_KEEP_ALIVE_SERVICE, true)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_ALIVE_SERVICE, value).apply()

    var autoStartOnBoot: Boolean
        get() = prefs.getBoolean(KEY_AUTO_START_BOOT, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_START_BOOT, value).apply()

    var autoReconnect: Boolean
        get() = prefs.getBoolean(KEY_AUTO_RECONNECT, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_RECONNECT, value).apply()

    var desktopUserAgent: Boolean
        get() = prefs.getBoolean(KEY_DESKTOP_UA, false)
        set(value) = prefs.edit().putBoolean(KEY_DESKTOP_UA, value).apply()

    var customUserAgent: String
        get() = prefs.getString(KEY_CUSTOM_UA, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_CUSTOM_UA, value.trim()).apply()

    var autoplayMedia: Boolean
        get() = prefs.getBoolean(KEY_AUTOPLAY_MEDIA, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTOPLAY_MEDIA, value).apply()

    var savedBookmarks: List<String>
        get() {
            val raw = prefs.getString(KEY_BOOKMARKS, null) ?: return emptyList()
            return try {
                val array = JSONArray(raw)
                buildList {
                    for (i in 0 until array.length()) {
                        val item = array.optString(i).trim()
                        if (item.isNotEmpty()) add(item)
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }
        set(value) {
            val array = JSONArray()
            value.distinct().forEach { array.put(it) }
            prefs.edit().putString(KEY_BOOKMARKS, array.toString()).apply()
        }

    fun addBookmark(rawUrl: String) {
        val url = normalizeUrl(rawUrl)
        if (url.isEmpty()) return
        val updated = (listOf(url) + savedBookmarks.filterNot { it == url }).take(20)
        savedBookmarks = updated
    }

    fun removeBookmark(url: String) {
        savedBookmarks = savedBookmarks.filterNot { it == url }
    }

    fun isPinConfigured(): Boolean = prefs.contains(KEY_PIN_HASH)

    fun verifyPin(candidate: String): Boolean {
        val storedHash = prefs.getString(KEY_PIN_HASH, null)
        val salt = prefs.getString(KEY_PIN_SALT, null)
        if (storedHash.isNullOrEmpty() || salt.isNullOrEmpty()) {
            return candidate == DEFAULT_PIN
        }
        return hashPin(candidate, salt) == storedHash
    }

    fun setAdminPin(newPin: String) {
        val saltBytes = ByteArray(16)
        SecureRandom().nextBytes(saltBytes)
        val salt = saltBytes.joinToString("") { "%02x".format(it) }
        val hash = hashPin(newPin, salt)
        prefs.edit()
            .putString(KEY_PIN_SALT, salt)
            .putString(KEY_PIN_HASH, hash)
            .apply()
    }

    private fun hashPin(pin: String, salt: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$salt:$pin".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val PREFS_NAME = "streamkiosk_local_prefs"
        private const val KEY_TARGET_URL = "target_url"
        private const val KEY_ADBLOCK_ENABLED = "adblock_enabled"
        private const val KEY_CUSTOM_BLOCKED = "custom_blocked_domains"
        private const val KEY_ALLOWLIST = "allowlist_domains"
        private const val KEY_BLOCK_EXTERNAL_APPS = "block_external_apps"
        private const val KEY_LOCK_TASK_MODE = "lock_task_mode"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_KEEP_ALIVE_SERVICE = "keep_alive_service"
        private const val KEY_AUTO_START_BOOT = "auto_start_boot"
        private const val KEY_AUTO_RECONNECT = "auto_reconnect"
        private const val KEY_DESKTOP_UA = "desktop_user_agent"
        private const val KEY_CUSTOM_UA = "custom_user_agent"
        private const val KEY_AUTOPLAY_MEDIA = "autoplay_media"
        private const val KEY_BOOKMARKS = "saved_bookmarks"
        private const val KEY_PIN_HASH = "admin_pin_hash"
        private const val KEY_PIN_SALT = "admin_pin_salt"

        const val DEFAULT_PIN = "1234"

        fun normalizeUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val lower = trimmed.lowercase()
            return if (
                lower.startsWith("http://") ||
                lower.startsWith("https://") ||
                lower.startsWith("file://")
            ) {
                trimmed
            } else if (
                lower.startsWith("localhost") ||
                lower.startsWith("127.0.0.1") ||
                lower.startsWith("192.168.") ||
                lower.startsWith("10.") ||
                Regex("^172\\.(1[6-9]|2\\d|3[0-1])\\.").containsMatchIn(lower)
            ) {
                "http://$trimmed"
            } else {
                "https://$trimmed"
            }
        }
    }
}
