package com.oneapp.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.File
import java.security.MessageDigest

/**
 * 用 WebView（Chromium 内核）渲染 SVG / ICO → PNG
 * ------------------------------------------------------------------
 * 【关键】WebView 必须挂进真实的视图树（Activity 的 contentView），
 * 否则它不会真正执行绘制，draw(Canvas) 只能拿到一片透明。
 *
 * 做法：塞一个 1×1、alpha=0 的宿主容器进 Activity，
 * 渲染完立刻移除。用户完全看不到。
 */
class WebIconRenderer(
    private val context: Context,
    /** Activity 的 android.R.id.content，用于挂载隐藏的 WebView */
    private val host: ViewGroup,
) {

    private val handler = Handler(Looper.getMainLooper())

    private fun keyOf(url: String): String {
        val md = MessageDigest.getInstance("MD5").digest(url.toByteArray())
        return md.joinToString("") { "%02x".format(it) }
    }

    /** 最近一次失败的原因（给 UI 显示） */
    @Volatile var lastReason: String = ""

    fun renderToFile(url: String, size: Int, onDone: (Boolean) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { renderToFile(url, size, onDone) }
            return
        }
        if (host.parent == null && host.windowToken == null) {
            onDone(false)
            lastReason = "宿主无窗口"
            return
        }

        var wv: WebView? = null
        var holder: android.widget.FrameLayout? = null
        var finished = false

        fun cleanup() {
            runCatching { holder?.removeView(wv) }
            runCatching { host.removeView(holder) }
            runCatching { wv?.destroy() }
        }

        fun finish(ok: Boolean, reason: String = "") {
            if (finished) return
            finished = true
            if (!ok) lastReason = reason.ifBlank { "未知" }
            cleanup()
            onDone(ok)
        }

        try {
            // ① 1×1 不可见宿主，塞进 Activity 视图树
            holder = android.widget.FrameLayout(context).apply {
                alpha = 0f
                layoutParams = ViewGroup.LayoutParams(1, 1)
            }
            host.addView(holder)

            // ② WebView 本身用真实尺寸（1×1 只用于挂载，绘制按 size）
            val w = WebView(context).apply {
                settings.javaScriptEnabled = true          // 用来检测 img 是否加载完
                settings.blockNetworkImage = false
                settings.loadsImagesAutomatically = true
                settings.domStorageEnabled = false
                settings.allowFileAccess = false
                settings.mediaPlaybackRequiresUserGesture = true
                setBackgroundColor(0x00000000)
                layoutParams = ViewGroup.LayoutParams(size, size)
            }
            wv = w
            holder.addView(w)

            w.measure(
                View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
            )
            w.layout(0, 0, size, size)

            val html = buildHtml(url, size)

            w.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, u: String?) {
                    // 页面好了，再等图片解码完（轮询 img.complete）
                    pollImageReady(view, 0) { ready ->
                        if (!ready) { finish(false, "图片未加载(naturalWidth=0)"); return@pollImageReady }
                        handler.postDelayed({
                            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                            val canvas = Canvas(bmp)
                            runCatching { view?.draw(canvas) }
                            if (bmp.width <= 0 || isBlank(bmp)) {
                                finish(false, "绘制结果全透明")
                                return@postDelayed
                            }
                            val dir = File(context.cacheDir, "icons").apply { mkdirs() }
                            val f = File(dir, keyOf(url))
                            runCatching {
                                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                                finish(true)
                            }.onFailure { finish(false, "写磁盘失败: " + (it.message ?: "")) }
                        }, 120)
                    }
                }

                override fun onReceivedError(
                    view: WebView?, request: android.webkit.WebResourceRequest?,
                    error: android.webkit.WebResourceError?,
                ) {
                    // 主文档错误才放弃；图片错误由 img.onerror 反映到 title
                }
            }

            w.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)

            // 8 秒硬超时
            handler.postDelayed({ finish(false, "8秒超时") }, 8000)
        } catch (e: Exception) {
            finish(false, "异常: " + (e.message ?: e.javaClass.simpleName))
        }
    }

    /** 轮询 img.complete，最多 3 秒 */
    private fun pollImageReady(view: WebView?, tries: Int, cb: (Boolean) -> Unit) {
        if (view == null) { cb(false); return }
        if (tries > 15) { cb(true); return }   // 超时也硬试一次（可能已经画出来了）
        handler.postDelayed({
            runCatching {
                view.evaluateJavascript(
                    "(function(){var i=document.querySelector('img');" +
                    "return i? (i.complete && i.naturalWidth>0 ? '1':'0') : '1';})()",
                ) { r ->
                    if (r != null && r.contains("1")) cb(true) else pollImageReady(view, tries + 1, cb)
                }
            }.onFailure { cb(true) }
        }, 200)
    }

    private fun buildHtml(url: String, px: Int): String {
        // object-fit:contain 保证图标等比缩放不被裁
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
            "<meta name=\"viewport\" content=\"width=" + px + ", initial-scale=1\">" +
            "<style>html,body{margin:0;padding:0;background:transparent;overflow:hidden}" +
            "img{width:" + px + "px;height:" + px + "px;object-fit:contain;display:block}</style>" +
            "</head><body><img src=\"" + url.replace("\"", "%22") + "\"></body></html>"
    }

    private fun isBlank(bmp: Bitmap): Boolean {
        var stepX = Math.max(1, bmp.width / 10)
        var stepY = Math.max(1, bmp.height / 10)
        var x = 0
        while (x < bmp.width) {
            var y = 0
            while (y < bmp.height) {
                if (android.graphics.Color.alpha(bmp.getPixel(x, y)) > 8) return false
                y += stepY
            }
            x += stepX
        }
        return true
    }
}