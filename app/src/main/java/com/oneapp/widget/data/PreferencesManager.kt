package com.oneapp.widget.data

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson

/**
 * 本地配置 + 快照缓存
 * ------------------------------------------------------------------
 * 必须持久化的：
 *   serverUrl  —— 面板地址（如 https://onemg.xtay.cn 或 http://127.0.0.1:5266）
 *   appToken   —— 面板 → 设置 → API 接口 里生成的长期 Bearer token
 *   cachedSnapshot —— 最近一次成功拉到的快照 JSON（断网时用）
 *   snapshotEtag   —— 上次的 ETag，下次请求带上，服务端没变直接 304
 *
 * 外观相关（参考 SunPanelWidget 的用户体验）：
 *   cardColor / cardOpacity —— 卡片底色
 *   columns —— 每行列数（0 = 自动）
 *   openInChrome —— 是否强制用 Chrome 打开
 */
class PreferencesManager private constructor(context: Context) {

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("onepanel_prefs", Context.MODE_PRIVATE)

    private val gson = Gson()

    var serverUrl: String
        get() = sp.getString("server_url", "") ?: ""
        set(v) = sp.edit().putString("server_url", v.trim()).apply()

    var appToken: String
        get() = sp.getString("app_token", "") ?: ""
        set(v) = sp.edit().putString("app_token", v.trim()).apply()

    var snapshotEtag: String?
        get() = sp.getString("snapshot_etag", null)
        set(v) = sp.edit().putString("snapshot_etag", v).apply()

    var updatedAt: String?
        get() = sp.getString("updated_at", null)
        set(v) = sp.edit().putString("updated_at", v).apply()

    /** 缓存最近一次快照（JSON 字符串，避免每次反序列化开销） */
    var cachedSnapshotJson: String?
        get() = sp.getString("cached_snapshot", null)
        set(v) = sp.edit().putString("cached_snapshot", v).apply()

    /** 缓存最近一次快照（反序列化后的对象） */
    var cachedSnapshot: Snapshot?
        get() = cachedSnapshotJson?.let {
            runCatching { gson.fromJson(it, Snapshot::class.java) }.getOrNull()
        }
        set(v) {
            cachedSnapshotJson = v?.let { gson.toJson(it) }
            updatedAt = v?.updatedAt
        }

    // ── 外观 ──
    var cardColor: String
        get() = sp.getString("card_color", "#FFFFFF") ?: "#FFFFFF"
        set(v) = sp.edit().putString("card_color", v).apply()

    /** 0~100 */
    var cardOpacity: Int
        get() = sp.getInt("card_opacity", 100)
        set(v) = sp.edit().putInt("card_opacity", v.coerceIn(0, 100)).apply()

    /** 0 = 自动按宽度算 */
    var columns: Int
        get() = sp.getInt("columns", 0)
        set(v) = sp.edit().putInt("columns", v.coerceIn(0, 8)).apply()

    var openInChrome: Boolean
        get() = sp.getBoolean("open_in_chrome", false)
        set(v) = sp.edit().putBoolean("open_in_chrome", v).apply()

    // ── 多地址：手填主地址 + 快照发现的候选 + 测速选中的 ──
    /** 用户手填的主地址（不会被自动改） */
    var primaryUrl: String
        get() = sp.getString("primary_url", serverUrl) ?: serverUrl
        set(v) = sp.edit().putString("primary_url", v.trim()).apply()

    /** 快照里其它节点的地址（逗号分隔，自动发现） */
    var alternativeUrls: String
        get() = sp.getString("alt_urls", "") ?: ""
        set(v) = sp.edit().putString("alt_urls", v).apply()

    /** 测速后当前选中的地址（空 = 用主地址） */
    var activeUrl: String
        get() = sp.getString("active_url", "") ?: ""
        set(v) = sp.edit().putString("active_url", v).apply()

    /** App 实际请求用的地址 */
    fun currentUrl(): String = activeUrl.ifBlank { serverUrl.ifBlank { primaryUrl } }

    val isConfigured: Boolean
        get() = serverUrl.isNotBlank() && appToken.isNotBlank()

    companion object {
        @Volatile private var instance: PreferencesManager? = null
        fun getInstance(context: Context): PreferencesManager =
            instance ?: synchronized(this) {
                instance ?: PreferencesManager(context).also { instance = it }
            }
    }
}
