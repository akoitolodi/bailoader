package com.mdm.android.browser

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

data class BookmarkItem(
    val title: String,
    val url: String,
    val addedAt: Long = System.currentTimeMillis()
)

data class HistoryItem(
    val title: String,
    val url: String,
    val visitedAt: Long = System.currentTimeMillis()
)

/**
 * Persists browser bookmarks, browsing history (never written by Incognito tabs),
 * Bailoader Shields settings, and lifetime blocked ad/tracker statistics.
 */
object BrowserStore {
    private const val PREFS = "bailoader_browser_prefs"
    private const val KEY_BOOKMARKS = "bookmarks_json"
    private const val KEY_HISTORY = "history_json"
    private const val KEY_SHIELDS = "shields_json"
    private const val KEY_BLOCKED_TOTAL = "blocked_total"

    private lateinit var appContext: Context
    private var initialized = false

    private val _bookmarks = MutableStateFlow<List<BookmarkItem>>(emptyList())
    val bookmarks: StateFlow<List<BookmarkItem>> = _bookmarks.asStateFlow()

    private val _history = MutableStateFlow<List<HistoryItem>>(emptyList())
    val history: StateFlow<List<HistoryItem>> = _history.asStateFlow()

    private val _shieldConfig = MutableStateFlow(ShieldConfig())
    val shieldConfig: StateFlow<ShieldConfig> = _shieldConfig.asStateFlow()

    private val _totalBlocked = MutableStateFlow(0L)
    val totalBlocked: StateFlow<Long> = _totalBlocked.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        appContext = context.applicationContext
        loadAll()
    }

    fun updateShields(transform: (ShieldConfig) -> ShieldConfig) {
        val next = transform(_shieldConfig.value)
        _shieldConfig.value = next
        saveShields(next)
    }

    fun setSiteShields(host: String, enabled: Boolean) {
        val normalized = host.lowercase().removePrefix("www.")
        updateShields { cfg ->
            val nextDisabled = if (enabled) {
                cfg.disabledDomains - normalized
            } else {
                cfg.disabledDomains + normalized
            }
            cfg.copy(
                shieldsEnabled = if (enabled) true else cfg.shieldsEnabled,
                disabledDomains = nextDisabled
            )
        }
    }

    fun incrementBlocked() {
        val next = _totalBlocked.value + 1L
        _totalBlocked.value = next
        if (initialized && (next <= 10L || next % 3L == 0L)) {
            appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_BLOCKED_TOTAL, next)
                .apply()
        }
    }

    fun isBookmarked(url: String): Boolean = _bookmarks.value.any { it.url == url }

    fun toggleBookmark(title: String, url: String): Boolean {
        if (url.isBlank()) return false
        val exists = isBookmarked(url)
        if (exists) {
            _bookmarks.update { list -> list.filterNot { it.url == url } }
        } else {
            val cleanTitle = title.ifBlank { BailoaderShields.extractHost(url) ?: url }
            _bookmarks.update { list -> listOf(BookmarkItem(cleanTitle, url)) + list }
        }
        saveBookmarks()
        return !exists
    }

    fun removeBookmark(url: String) {
        _bookmarks.update { list -> list.filterNot { it.url == url } }
        saveBookmarks()
    }

    fun recordHistory(title: String, url: String, isIncognito: Boolean) {
        if (isIncognito || url.isBlank() || !url.startsWith("http", true)) return
        val cleanTitle = title.ifBlank { BailoaderShields.extractHost(url) ?: url }
        _history.update { list ->
            val deduped = list.filterNot { it.url == url }
            (listOf(HistoryItem(cleanTitle, url)) + deduped).take(250)
        }
        saveHistory()
    }

    fun removeHistoryItem(url: String) {
        _history.update { list -> list.filterNot { it.url == url } }
        saveHistory()
    }

    fun clearHistory() {
        _history.value = emptyList()
        saveHistory()
    }

    fun clearCookiesAndSiteStorage() {
        runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
        }
    }

    /**
     * Wipes cookies and session state created during Incognito browsing.
     * If no Normal tabs have active pages open, wipes the entire cookie jar & WebStorage;
     * otherwise removes all session cookies and expires cookies for every URL/domain visited in Incognito
     * so logins in open Normal tabs stay intact.
     */
    fun clearIncognitoSessionData(visitedUrls: Set<String>, hasOpenNormalPages: Boolean) {
        if (!hasOpenNormalPages) {
            clearCookiesAndSiteStorage()
            return
        }
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeSessionCookies(null)
            for (rawUrl in visitedUrls) {
                val host = BailoaderShields.extractHost(rawUrl) ?: continue
                val baseDomain = host.removePrefix("www.").removePrefix("m.").removePrefix("mobile.")
                val origins = listOf("https://$host", "http://$host", "https://$baseDomain")
                for (origin in origins) {
                    val cookieStr = cm.getCookie(origin) ?: continue
                    for (pair in cookieStr.split(';')) {
                        val name = pair.substringBefore('=').trim()
                        if (name.isNotEmpty()) {
                            cm.setCookie(origin, "$name=; Max-Age=0; Path=/")
                            cm.setCookie(origin, "$name=; Max-Age=0; Domain=.$baseDomain; Path=/")
                        }
                    }
                }
            }
            cm.flush()
        }
    }

    private fun loadAll() {
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _totalBlocked.value = prefs.getLong(KEY_BLOCKED_TOTAL, 0L)

        prefs.getString(KEY_SHIELDS, null)?.let { raw ->
            runCatching {
                val o = JSONObject(raw)
                val disabled = buildSet {
                    val arr = o.optJSONArray("disabledDomains")
                    if (arr != null) {
                        for (i in 0 until arr.length()) add(arr.optString(i))
                    }
                }
                _shieldConfig.value = ShieldConfig(
                    shieldsEnabled = o.optBoolean("shieldsEnabled", true),
                    blockAdsAndTrackers = o.optBoolean("blockAdsAndTrackers", true),
                    hideCookieBanners = o.optBoolean("hideCookieBanners", true),
                    cookieMode = runCatching {
                        CookieBlockMode.valueOf(o.optString("cookieMode", CookieBlockMode.BLOCK_THIRD_PARTY.name))
                    }.getOrDefault(CookieBlockMode.BLOCK_THIRD_PARTY),
                    upgradeHttps = o.optBoolean("upgradeHttps", true),
                    stripTrackingParams = o.optBoolean("stripTrackingParams", true),
                    blockFingerprintingAndPopups = o.optBoolean("blockFingerprintingAndPopups", true),
                    searchEngine = runCatching {
                        SearchEngine.valueOf(o.optString("searchEngine", SearchEngine.DUCKDUCKGO.name))
                    }.getOrDefault(SearchEngine.DUCKDUCKGO),
                    disabledDomains = disabled
                )
            }
        }

        prefs.getString(KEY_BOOKMARKS, null)?.let { raw ->
            runCatching {
                val arr = JSONArray(raw)
                _bookmarks.value = buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val u = o.optString("url")
                        if (u.isNotBlank()) {
                            add(BookmarkItem(o.optString("title"), u, o.optLong("addedAt")))
                        }
                    }
                }.distinctBy { it.url }
            }
        }

        prefs.getString(KEY_HISTORY, null)?.let { raw ->
            runCatching {
                val arr = JSONArray(raw)
                _history.value = buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val u = o.optString("url")
                        if (u.isNotBlank()) {
                            add(HistoryItem(o.optString("title"), u, o.optLong("visitedAt")))
                        }
                    }
                }.distinctBy { it.url }
            }
        }
    }

    private fun saveShields(cfg: ShieldConfig) {
        if (!initialized) return
        val obj = JSONObject().apply {
            put("shieldsEnabled", cfg.shieldsEnabled)
            put("blockAdsAndTrackers", cfg.blockAdsAndTrackers)
            put("hideCookieBanners", cfg.hideCookieBanners)
            put("cookieMode", cfg.cookieMode.name)
            put("upgradeHttps", cfg.upgradeHttps)
            put("stripTrackingParams", cfg.stripTrackingParams)
            put("blockFingerprintingAndPopups", cfg.blockFingerprintingAndPopups)
            put("searchEngine", cfg.searchEngine.name)
            put("disabledDomains", JSONArray(cfg.disabledDomains.toList()))
        }
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SHIELDS, obj.toString())
            .apply()
    }

    private fun saveBookmarks() {
        if (!initialized) return
        val arr = JSONArray()
        for (b in _bookmarks.value) {
            arr.put(JSONObject().apply {
                put("title", b.title)
                put("url", b.url)
                put("addedAt", b.addedAt)
            })
        }
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_BOOKMARKS, arr.toString())
            .apply()
    }

    private fun saveHistory() {
        if (!initialized) return
        val arr = JSONArray()
        for (h in _history.value) {
            arr.put(JSONObject().apply {
                put("title", h.title)
                put("url", h.url)
                put("visitedAt", h.visitedAt)
            })
        }
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HISTORY, arr.toString())
            .apply()
    }
}
