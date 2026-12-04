package com.oneapp.widget.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.LruCache
import com.caverock.androidsvg.SVG
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 图标三级缓存：内存 LRU → 磁盘 → 网络
 * ------------------------------------------------------------------
 * 【v3.39.0 关键修复】Iconify 没有 .png 端点（返回 404），
 * 只能下 .svg 再用 androidsvg 渲染成位图。
 *
 * 三种来源：
 *   hasLocalIcon: true  → {server}/api/app/icon/{uid}（二进制，带 Bearer）
 *   http(s)://...       → 直接下（图片）
 *   mdi:xxx / logos:xx  → api.iconify.design/{prefix}/{name}.svg（SVG→位图）
 */
class IconCache private constructor(context: Context) {

    private val appCtx = context.applicationContext
    private val mem = LruCache<String, Bitmap>(96)
    private val pending = ConcurrentHashMap<String, Boolean>()
    private val diskDir: File = File(appCtx.cacheDir, "icons").apply { mkdirs() }
    private val client = OkHttpClient.Builder()
        .followRedirects(false)     // 手动跟随，避免 ProtocolException: Too many follow-up requests
        .followSslRedirects(false)
        .build()
    private val pool = Executors.newFixedThreadPool(6)

    @Volatile var onAllDone: (() -> Unit)? = null

    // 统计（给设置页显示，替代 adb logcat）
    @Volatile var statTotal = 0
    @Volatile var statOk = 0
    @Volatile var statFail = 0
    @Volatile var lastError = ""
    private val statLock = Any()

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

    fun resetStats() { synchronized(statLock) { statTotal = 0; statOk = 0; statFail = 0; lastError = "" } }

    fun preload(items: List<Bookmark>, serverUrl: String, token: String) {
        val need = items.filter {
            val k = cacheKey(it)
            k != null && mem.get(k) == null
        }
        synchronized(statLock) { statTotal = need.size; statOk = 0; statFail = 0; lastError = "" }
        if (need.isEmpty()) return
        val counter = AtomicInteger(need.size)
        for (item in need) {
            schedule(item, serverUrl, token) {
                if (counter.decrementAndGet() == 0) onAllDone?.invoke()
            }
        }
    }

    /**
     * 手动跟随重定向（最多 4 跳）
     * OkHttp 默认最多 20 跳，某些域名（如 favicon.im 的循环）会撞上限抛
     * ProtocolException: Too many follow-up requests: 21
     */
    private fun fetchBytes(url: String, token: String): ByteArray? {
        var cur = url
        var hop = 0
        while (hop < 4) {
            val req = Request.Builder().url(cur).header("User-Agent", "OneApp/1.0")
            if (cur.contains("/api/app/icon/")) req.header("Authorization", "Bearer " + token)
            var next: String? = null
            var body: ByteArray? = null
            var code = 0
            try {
                client.newCall(req.build()).execute().use { resp ->
                    code = resp.code
                    if (resp.code in 300..399) {
                        val loc = resp.header("Location")
                        if (loc != null) {
                            next = if (loc.startsWith("http")) loc
                                   else java.net.URL(java.net.URL(cur), loc).toString()
                        }
                    } else if (resp.isSuccessful) {
                        body = resp.body?.bytes()
                    }
                }
            } catch (e: Exception) {
                synchronized(statLock) { statFail++; lastError = e.javaClass.simpleName + ": " + (e.message ?: "").take(80) }
                return null
            }
            if (body != null) return if (body!!.isEmpty()) null else body
            if (next == null) {
                synchronized(statLock) { statFail++; lastError = "HTTP " + code + " ← " + cur }
                return null
            }
            android.util.Log.d("OneApp", "重定向 " + hop + ": " + cur + " → " + next)
            cur = next!!
            hop++
        }
        synchronized(statLock) { statFail++; lastError = "重定向超过 4 次 ← " + url }
        return null
    }

    private fun schedule(item: Bookmark, serverUrl: String, token: String, done: (() -> Unit)? = null) {
        val key = cacheKey(item) ?: return
        if (mem.get(key) != null) { done?.invoke(); return }
        if (pending.putIfAbsent(key, true) != null) { done?.invoke(); return }

        pool.execute {
            var src: String? = null
            try {
                src = resolveSource(item, serverUrl)
                if (src == null) {
                    android.util.Log.w("OneApp", "图标无来源: name=" + item.name + " icon=" + item.icon + " hasLocal=" + item.hasLocalIcon)
                    return@execute
                }
                var bytes = fetchBytes(src, token) ?: return@execute
                // 兜底：有些服务器返回 gzip 但 OkHttp 没自动解（少见），自己解一遍
                if (bytes.size > 2 && bytes[0].toInt() == 0x1f && bytes[1].toInt() == 0x8b) {
                    runCatching {
                        val gz = java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(bytes))
                        bytes = gz.readBytes()
                        android.util.Log.d("OneApp", "手动解压 gzip: " + src)
                    }
                }

                    val bmp: Bitmap = (
                        if (src.endsWith(".svg") || isSvg(bytes)) {
                            renderSvg(bytes, 96)
                        } else if (isIco(bytes)) {
                            // 【v3.40.0】Android BitmapFactory 不支持 ICO 格式，
                            // 检测到 ICO 就走第三方 favicon 服务转 PNG
                            android.util.Log.w("OneApp", "ICO 格式不支持，改用 favicon 服务: " + src)
                            val host = runCatching { android.net.Uri.parse(src).host }.getOrNull()
                            if (host != null) {
                                // favicon.im 对部分域名会循环重定向，改用 Google 的 favicon 服务（返回 PNG）
                                val alt = "https://www.google.com/s2/favicons?domain=" + host + "&sz=64"
                                val b2 = runCatching { fetchBytes(alt, token) }.getOrNull()
                                if (b2 != null && b2.isNotEmpty()) {
                                    BitmapFactory.decodeByteArray(b2, 0, b2.size)
                                } else {
                                    synchronized(statLock) { statFail++; lastError = "ICO 转换失败（Google favicon）← " + src }
                                    null
                                }
                            } else null
                        } else {
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }
                    ) ?: run {
                        synchronized(statLock) { statFail++; lastError = "渲染失败 ← " + src }
                        return@execute
                    }

                    mem.put(key, bmp)
                    synchronized(statLock) { statOk++ }
                    // 磁盘只存 PNG（统一格式，方便下次直接 decode）
                    val png = java.io.ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, png)
                    runCatching { File(diskDir, key).outputStream().use { it.write(png.toByteArray()) } }
            } catch (e: Exception) {
                synchronized(statLock) { statFail++; lastError = (e.javaClass.simpleName + ": " + e.message).take(100) }
            } finally {
                pending.remove(key)
                runCatching { done?.invoke() }
            }
        }
    }

    /** ICO 文件头：00 00 01 00 */
    private fun isIco(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        return bytes[0].toInt() == 0 && bytes[1].toInt() == 0 &&
               bytes[2].toInt() == 1 && bytes[3].toInt() == 0
    }

    private fun isSvg(bytes: ByteArray): Boolean {
        if (bytes.size < 5) return false
        val n = minOf(bytes.size, 200)
        val head = String(bytes, 0, n, Charsets.UTF_8)
        // 有的 SVG 前面有 BOM、注释、DOCTYPE，不能只看开头
        return head.contains("<svg", ignoreCase = true)
    }

    /** SVG 字节 → 位图（尺寸按 size px，填白色） */
    private fun renderSvg(bytes: ByteArray, size: Int): Bitmap? {
        return try {
            var text = String(bytes, Charsets.UTF_8)
            // 去掉 BOM 和 XML 声明（androidsvg 对某些声明会报错）
            if (text.isNotEmpty() && text[0] == '\uFEFF') text = text.substring(1)
            text = text.replace(Regex("^\\s*<\\?xml[^>]*\\?>"), "")
            // currentColor 是 SVG 里的占位色，替换成白色
            text = text.replace("currentColor", "#FFFFFF")
            // 没有 width/height 的 svg 补上（androidsvg 需要能算 viewport）
            if (!text.contains("width=") && text.contains("<svg")) {
                text = text.replaceFirst("<svg", "<svg width=\"" + size + "\" height=\"" + size + "\"")
            }
            val svg = SVG.getFromString(text)
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            // 让 svg 铺满画布
            runCatching { svg.setDocumentWidth(size.toFloat()) }
            runCatching { svg.setDocumentHeight(size.toFloat()) }
            svg.renderToCanvas(canvas)
            if (bmp.width <= 0) null else bmp
        } catch (e: Exception) {
            val head = String(bytes, 0, minOf(80, bytes.size))
            synchronized(statLock) {
                statFail++
                lastError = "SVG 解析失败: " + (e.message ?: e.javaClass.simpleName) + " | " + head
            }
            null
        }
    }

    private fun cacheKey(item: Bookmark): String? {
        val raw: String = when {
            item.hasLocalIcon -> "local:" + item.uid
            item.icon.startsWith("http") -> "url:" + item.icon
            item.icon.startsWith("data:") -> "data:" + item.uid
            item.icon.contains(":") -> "svg:" + item.icon
            else -> return null
        }
        val md = MessageDigest.getInstance("MD5").digest(raw.toByteArray())
        return md.joinToString("") { "%02x".format(it) }
    }

    private fun resolveSource(item: Bookmark, serverUrl: String): String? {
        return when {
            item.hasLocalIcon -> serverUrl.trimEnd('/') + "/api/app/icon/" + item.uid
            item.icon.startsWith("http") -> item.icon
            item.icon.contains(":") -> {
                val parts = item.icon.split(":", limit = 2)
                if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                    "https://api.iconify.design/" + parts[0] + "/" + parts[1] + ".svg?height=96"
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