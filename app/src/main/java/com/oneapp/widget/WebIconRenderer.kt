package com.oneapp.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.File
import java.security.MessageDigest

/**
 * 用 WebView（浏览器内核）渲染 SVG / ICO / 复杂图标 → PNG
 * ------------------------------------------------------------------
 * 只在 App 前台跑（Activity 上下文），渲染完写磁盘，
 * 小部件只读磁盘 PNG，不会有任何渲染开销。
 */
class WebIconRenderer(private val context: Context) {

    private val handler = Handler(Looper.getMainLooper())

    private fun keyOf(url: String): String {
        val md = MessageDigest.getInstance("MD5").digest(url.toByteArray())
        return md.joinToString("") { "%02x".format(it) }
    }

    /** 渲染一个 URL 到 PNG 文件（必须在主线程调用） */
    fun renderToFile(url: String, size: Int, onDone: (Boolean) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { renderToFile(url, size, onDone) }
            return
        }
        try {
            val wv = WebView(context)
            wv.settings.javaScriptEnabled = false
            wv.settings.blockNetworkImage = false
            wv.settings.loadsImagesAutomatically = true
            wv.settings.allowFileAccess = false
            wv.setBackgroundColor(0x00000000)

            val px = size
            wv.layoutParams = android.view.ViewGroup.LayoutParams(px, px)
            wv.measure(
                View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
            )
            wv.layout(0, 0, px, px)

            val html = "<html><head><meta name=\"viewport\" content=\"width=device-width\"></head>" +
                "<body style=\"margin:0;padding:0;background:transparent;display:flex;align-items:center;justify-content:center;width:" + px + "px;height:" + px + "px;\">" +
                "<img src=\"" + url + "\" style=\"width:100%;height:100%;object-fit:contain;\" onerror=\"this.style.display='none'\">" +
                "</body></html>"

            var finished = false
            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, u: String?) {
                    if (finished) return
                    finished = true
                    // onPageFinished 之后图片可能还没解码完，等 250ms
                    handler.postDelayed({
                        try {
                            val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
                            val canvas = Canvas(bmp)
                            wv.draw(canvas)
                            if (isBlank(bmp)) {
                                onDone(false)
                            } else {
                                val dir = File(context.cacheDir, "icons").apply { mkdirs() }
                                val f = File(dir, keyOf(url))
                                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                                onDone(true)
                            }
                        } catch (e: Exception) {
                            onDone(false)
                        } finally {
                            runCatching { wv.destroy() }
                        }
                    }, 250)
                }
            }
            wv.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)

            // 超时兜底（6 秒没渲染完就放弃）
            handler.postDelayed({
                if (!finished) {
                    finished = true
                    runCatching { wv.destroy() }
                    onDone(false)
                }
            }, 6000)
        } catch (e: Exception) {
            onDone(false)
        }
    }

    /** 检查位图是否全透明（渲染失败时 WebView 会画出空白） */
    private fun isBlank(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        var stepX = Math.max(1, w / 8)
        var stepY = Math.max(1, h / 8)
        for (x in 0 until w step stepX) {
            for (y in 0 until h step stepY) {
                if (android.graphics.Color.alpha(bmp.getPixel(x, y)) > 8) return false
            }
        }
        return true
    }

    companion object {
        /** 判断这个 URL 是否值得用 WebView 渲染（成本高，只给 SVG/ICO 用） */
        fun needsWebView(url: String): Boolean {
            val u = url.lowercase()
            return u.contains(".svg") || u.contains("svg?") || u.startsWith("data:image/svg")
        }
    }
}