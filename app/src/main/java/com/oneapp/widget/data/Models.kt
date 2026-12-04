package com.oneapp.widget.data

/**
 * OnePanel 快照数据结构
 * ------------------------------------------------------------------
 * 服务端：GET /api/app/snapshot（Bearer token，带 ETag）
 * 返回：
 * {
 *   version, updatedAt,
 *   bookmarks: [{ id, uid, name, group, icon, hasLocalIcon, desc, url,
 *                 openMethod, urls[], isPinned, gridY, gridX, order }],
 *   nodes: [{ nodeId, name, urls[], role, status }],
 *   groups: ["书签", ...],
 *   themeAccent: "#3b82f6",
 *   selfNodeId: "..."
 * }
 */
data class Snapshot(
    val version: Int = 0,
    val updatedAt: String? = null,
    val bookmarks: List<Bookmark> = emptyList(),
    val nodes: List<NodeInfo> = emptyList(),
    val groups: List<String> = emptyList(),
    val themeAccent: String? = null,
    val selfNodeId: String? = null,
)

data class Bookmark(
    val id: Long = 0,
    val uid: String = "",
    val name: String = "",
    val group: String = "书签",
    /** 三种形态：mdi:xxx / https://... / data:image/... / ""（空表示用字母占位） */
    val icon: String = "",
    /** true 表示图标是本地大图，需另请求 /api/app/icon/{uid} */
    val hasLocalIcon: Boolean = false,
    val desc: String = "",
    val url: String = "",
    val openMethod: String = "new_tab",
    val urls: List<UrlEntry> = emptyList(),
    val isPinned: Boolean = false,
    val gridY: Int? = null,
    val gridX: Int? = null,
    val order: Int = 0,
)

data class UrlEntry(
    val label: String = "",
    val url: String = "",
)

data class NodeInfo(
    val nodeId: String = "",
    val name: String = "",
    val urls: List<String> = emptyList(),
    val role: String = "peer",
    /** active / offline */
    val status: String = "active",
)

/** 生成长期 App Token 的请求体 */
data class TokenRequest(
    val label: String = "Android 小部件",
)

data class TokenResponse(
    val success: Boolean = false,
    val token: String = "",
    val label: String = "",
    val error: String? = null,
)

/** 通用的 Ok/Err 包装（部分接口只返回 { ok: true }） */
data class SimpleResponse(
    val ok: Boolean = false,
    val success: Boolean = false,
    val error: String? = null,
)
