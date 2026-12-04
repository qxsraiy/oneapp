package com.oneapp.widget.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.oneapp.widget.icon.IconDownloader
import com.oneapp.widget.icon.IconPipeline
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 小部件图标缓存（薄封装 IconPipeline）
 * ------------------------------------------------------------------
 * 磁盘 key 必须和 IconPipeline.keyOf(url) 一致，
 * 这样 App 前台用 WebView 渲染出来的 PNG，小部件能直接读到。
 *
 * 小部件路径只走同步解码（位图 / ICO / AndroidSVG），
 * 复杂 SVG 的 WebView 兜底在 App 前台完成。
 */
class IconCache private constructor(context: Context) {

    private val appCtx = context.applicationContext
    private val mem = LruCache<String, Bitmap>(96)
    private val pending = ConcurrentHashMap<String, Boolean>()
    private val diskDir: File = File(appCtx.cacheDir, "icons").apply { mkdirs() }
    private val pool = Executors.newFixedThreadPool(4)

    @Volatile var onAllDone: (() -> Unit)? = null

    @Volatile var statTotal = 0
    @Volatile var statOk = 0
    @Volatile var statFail = 0
    @Volatile var lastError = ""
    private val statLock = Any()

    fun resetStats() { synchronized(statLock) { statTotal = 0; statOk = 0; statFail = 0; lastError = "" } }

    /** 同步查缓存（命中内存/磁盘返回；都没有就排进后台队列） */
    fun peek(item: Bookmark, serverUrl: String, token: String): Bitmap? {
        val url = IconDownloader.resolveUrl(item.icon, item.uid, item.hasLocalIcon, serverUrl) ?: return null
        val key = IconPipeline.keyOf(url)
        mem.get(key)?.let { return it }
        val f = File(diskDir, key)
        if (f.exists()) {
            if (f.length() == 0L) {
                f.delete()   // 空文件是上次失败的残留，删掉
            } else {
                val bmp = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
                if (bmp != null) { mem.put(key, bmp); return bmp }
                // 【v3.42.0】解码失败说明是坏文件（比如把 brotli 乱码当图片存了），删掉重下
                f.delete()
            }
        }
        schedule(item, serverUrl, token)
        return null
    }

    fun preload(items: List<Bookmark>, serverUrl: String, token: String) {
        synchronized(statLock) { statTotal = items.size; statOk = 0; statFail = 0; lastError = "" }
        if (items.isEmpty()) return
        val counter = AtomicInteger(items.size)
        for (item in items) {
            schedule(item, serverUrl, token) {
                if (counter.decrementAndGet() == 0) onAllDone?.invoke()
            }
        }
    }

    private fun schedule(item: Bookmark, serverUrl: String, token: String, done: (() -> Unit)? = null) {
        val url = IconDownloader.resolveUrl(item.icon, item.uid, item.hasLocalIcon, serverUrl)
        if (url == null) { done?.invoke(); return }
        val key = IconPipeline.keyOf(url)
        if (mem.get(key) != null) { done?.invoke(); return }
        if (pending.putIfAbsent(key, true) != null) { done?.invoke(); return }

        pool.execute {
            try {
                val file = IconPipeline.fetchAndCacheIcon(appCtx, null, diskDir, url, serverUrl, token)
                if (file != null) {
                    val bmp = BitmapFactory.decodeFile(file.absolutePath)
                    if (bmp != null) {
                        mem.put(key, bmp)
                        synchronized(statLock) { statOk++ }
                    } else {
                        synchronized(statLock) { statFail++; lastError = "decodeFile 失败 ← " + url.take(60) }
                    }
                } else {
                    synchronized(statLock) { statFail++; lastError = "下载/解码失败 ← " + url.take(60) }
                }
            } catch (e: Exception) {
                synchronized(statLock) { statFail++; lastError = e.javaClass.simpleName + ": " + (e.message ?: "").take(60) }
            } finally {
                pending.remove(key)
                runCatching { done?.invoke() }
            }
        }
    }

    companion object {
        @Volatile private var inst: IconCache? = null
        fun getInstance(ctx: Context): IconCache =
            inst ?: synchronized(this) { inst ?: IconCache(ctx).also { inst = it } }
    }
}