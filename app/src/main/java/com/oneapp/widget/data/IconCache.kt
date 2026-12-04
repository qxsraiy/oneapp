package com.oneapp.widget.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.oneapp.widget.data.Bookmark
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 图标三级缓存：内存 LRU → 磁盘文件 → 网络
 * ------------------------------------------------------------------
 * 三种 icon 形态：
 *   mdi:xxx        → 本地没有内置图标集，直接返回 null（渲染占位图）
 *   https://...    → 直接当网络图下载
 *   "" + hasLocalIcon → 请求 /api/app/icon/{uid}（需要保险库解锁）
 */
class IconCache private constructor(context: Context) {

    private val appCtx = context.applicationContext
    private val mem = LruCache<String, Bitmap>(64)
    private val pending = ConcurrentHashMap<String, Boolean>()
    private val diskDir: File = File(appCtx.cacheDir, "icons").apply { mkdirs() }
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
    private val pool = Executors.newFixedThreadPool(4)

    /** 同步取（命中内存/磁盘就返回，否则触发后台下载并返回 null） */
    fun getIcon(item: Bookmark, serverUrl: String, token: String): Bitmap? {
        val key = cacheKey(item) ?: return null
        mem.get(key)?.let { return it }

        val f = File(diskDir, key)
        if (f.exists()) {
            val bmp = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
            if (bmp != null) { mem.put(key, bmp); return bmp }
        }

        // 后台下载，下一次刷新就有图了
        if (pending.putIfAbsent(key, true) == null) {
            pool.execute {
                try {
                    val url = resolveUrl(item, serverUrl) ?: return@execute
                    val req = Request.Builder().url(url)
                    if (url.contains("/api/app/icon/")) req.header("Authorization", "Bearer " + token)
                    client.newCall(req.build()).execute().use { resp ->
                        if (!resp.isSuccessful) return@use
                        val bytes = resp.body?.bytes() ?: return@use
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@use
                        mem.put(key, bmp)
                        runCatching { f.outputStream().use { it.write(bytes) } }
                    }
                } catch (_: Exception) {
                } finally {
                    pending.remove(key)
                }
            }
        }
        return null
    }

    private fun cacheKey(item: Bookmark): String? {
        val raw = when {
            item.hasLocalIcon -> "local:" + item.uid
            item.icon.startsWith("http") -> "url:" + item.icon
            item.icon.startsWith("data:") -> "data:" + item.uid
            else -> return null
        }
        val md = MessageDigest.getInstance("MD5").digest(raw.toByteArray())
        return md.joinToString("") { "%02x".format(it) }
    }

    private fun resolveUrl(item: Bookmark, serverUrl: String): String? = when {
        item.hasLocalIcon -> serverUrl.trimEnd('/') + "/api/app/icon/" + item.uid
        item.icon.startsWith("http") -> item.icon
        item.icon.startsWith("data:") -> null,
        else -> null
    }

    companion object {
        @Volatile private var inst: IconCache? = null
        fun getInstance(ctx: Context): IconCache =
            inst ?: synchronized(this) { inst ?: IconCache(ctx).also { inst = it } }
    }
}