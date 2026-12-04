package com.oneapp.widget.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 图标三级缓存：内存 LRU → 磁盘文件 → 网络
 * ------------------------------------------------------------------
 * 【关键】小部件渲染时只查缓存（不阻塞 binder 线程），
 * 真正的下载在 preload() 里做，下载完通知小部件重绘。
 */
class IconCache private constructor(context: Context) {

    private val appCtx = context.applicationContext
    private val mem = LruCache<String, Bitmap>(96)
    private val pending = ConcurrentHashMap<String, Boolean>()
    private val diskDir: File = File(appCtx.cacheDir, "icons").apply { mkdirs() }
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()
    private val pool = Executors.newFixedThreadPool(6)

    /** 所有下载完成时回调（只设一次，在 Factory.onDataSetChanged 里挂） */
    @Volatile var onAllDone: (() -> Unit)? = null

    /** 同步查缓存（命中内存/磁盘返回，否则返回 null 并加入下载队列） */
    fun peek(item: Bookmark, serverUrl: String, token: String): Bitmap? {
        val key = cacheKey(item) ?: return null
        mem.get(key)?.let { return it }

        val f = File(diskDir, key)
        if (f.exists()) {
            val bmp = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
            if (bmp != null) { mem.put(key, bmp); return bmp }
        }
        schedule(item, serverUrl, token)
        return null
    }

    /** 批量预拉：把所有缺的图标下载下来，全部完成后回调 onAllDone */
    fun preload(items: List<Bookmark>, serverUrl: String, token: String) {
        // mdi: 现在也有 URL 了（Iconify PNG），所以全部参与预拉
        val need = items.filter {
            val k = cacheKey(it)
            k != null && mem.get(k) == null
        }
        if (need.isEmpty()) return
        val counter = AtomicInteger(need.size)
        for (item in need) {
            schedule(item, serverUrl, token) {
                if (counter.decrementAndGet() == 0) {
                    onAllDone?.invoke()
                }
            }
        }
    }

    private fun schedule(item: Bookmark, serverUrl: String, token: String, done: (() -> Unit)? = null) {
        val key = cacheKey(item) ?: return
        if (mem.get(key) != null) { done?.invoke(); return }
        val already = pending.putIfAbsent(key, true)
        if (already != null) {
            // 已在下，等它完成时再回调（简化：直接当完成）
            done?.invoke()
            return
        }
        pool.execute {
            try {
                val url = resolveUrl(item, serverUrl) ?: return@execute
                val req = Request.Builder().url(url)
                    .header("User-Agent", "OneApp/1.0")
                if (url.contains("/api/app/icon/")) req.header("Authorization", "Bearer " + token)
                client.newCall(req.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val bytes = resp.body?.bytes() ?: return@use
                    if (bytes.isEmpty()) return@use
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@use
                    mem.put(key, bmp)
                    runCatching { File(diskDir, key).outputStream().use { it.write(bytes) } }
                }
            } catch (_: Exception) {
            } finally {
                pending.remove(key)
                runCatching { done?.invoke() }
            }
        }
    }

    private fun cacheKey(item: Bookmark): String? {
        val raw: String = when {
            item.hasLocalIcon -> "local:" + item.uid
            item.icon.startsWith("http") -> "url:" + item.icon
            item.icon.startsWith("data:") -> "data:" + item.uid
            item.icon.startsWith("mdi:") -> "mdi:" + item.icon   // 图标库代码也缓存
            else -> return null
        }
        val md = MessageDigest.getInstance("MD5").digest(raw.toByteArray())
        return md.joinToString("") { "%02x".format(it) }
    }

    private fun resolveUrl(item: Bookmark, serverUrl: String): String? {
        return when {
            item.hasLocalIcon -> serverUrl.trimEnd('/') + "/api/app/icon/" + item.uid
            item.icon.startsWith("http") -> item.icon
            // 【v3.38.0】图标库代码（mdi:nas / logos:docker …）→ 用 Iconify 官方 PNG
            item.icon.contains(":") -> {
                val parts = item.icon.split(":", limit = 2)
                if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                    "https://api.iconify.design/" + parts[0] + "/" + parts[1] + ".png?height=96&color=%23FFFFFF"
                } else null
            }
            else -> null
        }
    }

    companion object {
        @Volatile private var inst: IconCache? = null
        fun getInstance(ctx: Context): IconCache =
            inst ?: synchronized(this) { inst ?: IconCache(ctx).also { inst = it } }
    }
}