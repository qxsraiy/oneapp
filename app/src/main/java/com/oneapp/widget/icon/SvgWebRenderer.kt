package com.oneapp.widget.icon

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * SVG → Bitmap（内联 WebView）
 * ------------------------------------------------------------------
 * 三个关键修复：
 *  ① 宿主必须 alpha=1 且真实尺寸，靠 translationX=-10000 移出屏幕
 *     （alpha=0 / 1×1 会被硬件加速管线判定不可见，跳过光栅化 → 全透明）
 *  ② setLayerType(LAYER_TYPE_SOFTWARE) → draw(Canvas) 同步出帧
 *  ③ SVG 直接内联进 HTML body（不是 <img>），currentColor 才能被替换生效
 */
object SvgWebRenderer {

    private val renderMutex = Mutex()

    suspend fun renderSvgToBitmap(
        context: Context,
        host: ViewGroup,
        rawSvg: String,
        size: Int = 96,
    ): Bitmap? = renderMutex.withLock {
        withContext(Dispatchers.Main) {
            renderOnMain(context, host, prepareSvgForInline(rawSvg), size)
        }
    }

    /** 清 BOM/XML 头、替换 currentColor、补全 viewBox */
    fun prepareSvgForInline(raw: String): String {
        var s = raw.trim()
        if (s.startsWith("\uFEFF")) s = s.substring(1)
        s = s.replace(Regex("^\\s*<\\?xml[^>]*\\?>", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("^\\s*<!DOCTYPE[^>]*>", RegexOption.IGNORE_CASE), "")
        s = s.replace("currentColor", "#FFFFFF", ignoreCase = true)

        val open = Regex("<svg\\b[^>]*>", RegexOption.IGNORE_CASE).find(s)
        if (open != null) {
            val tag = open.value
            if (!tag.contains("viewBox", ignoreCase = true)) {
                val w = Regex("\\bwidth\\s*=\\s*[\"']([0-9.]+)(px)?[\"']", RegexOption.IGNORE_CASE)
                    .find(tag)?.groupValues?.getOrNull(1)
                val h = Regex("\\bheight\\s*=\\s*[\"']([0-9.]+)(px)?[\"']", RegexOption.IGNORE_CASE)
                    .find(tag)?.groupValues?.getOrNull(1)
                if (w != null && h != null) {
                    val patched = tag.replaceFirst(">", " viewBox=\"0 0 " + w + " " + h + "\">")
                    s = s.replaceRange(open.range, patched)
                }
            }
        }
        return s
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun renderOnMain(
        context: Context,
        host: ViewGroup,
        svgBody: String,
        size: Int,
    ): Bitmap? = suspendCancellableCoroutine { cont ->
        val handler = Handler(Looper.getMainLooper())
        var finished = false
        var holder: FrameLayout? = null
        var webView: WebView? = null

        fun cleanup() {
            runCatching { holder?.removeView(webView) }
            runCatching { host.removeView(holder) }
            runCatching { webView?.destroy() }
        }

        fun finish(bmp: Bitmap?) {
            if (finished) return
            finished = true
            handler.removeCallbacksAndMessages(null)
            cleanup()
            if (cont.isActive) cont.resume(bmp)
        }

        cont.invokeOnCancellation {
            handler.post { finished = true; cleanup() }
        }

        // ① alpha=1 + 真实尺寸 + 移出屏幕
        holder = FrameLayout(context).apply {
            alpha = 1f
            translationX = -10000f
            layoutParams = ViewGroup.LayoutParams(size, size)
        }
        host.addView(holder)

        // ② 软件图层
        val wv = WebView(context).apply {
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            setBackgroundColor(0x00000000)
            settings.javaScriptEnabled = true
            settings.loadsImagesAutomatically = true
            settings.allowFileAccess = false
            layoutParams = ViewGroup.LayoutParams(size, size)
        }
        webView = wv
        holder.addView(wv)

        wv.measure(
            View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
        )
        wv.layout(0, 0, size, size)

        val html = "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><style>" +
            "html,body{margin:0;padding:0;width:" + size + "px;height:" + size + "px;" +
            "background:transparent;overflow:hidden;display:flex;align-items:center;justify-content:center;color:#FFFFFF}" +
            "svg{width:" + size + "px !important;height:" + size + "px !important;" +
            "max-width:" + size + "px;max-height:" + size + "px;display:block}" +
            "</style></head><body>" + svgBody + "</body></html>"

        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (finished) return
                view?.evaluateJavascript("requestAnimationFrame(()=>requestAnimationFrame(()=>'ok'))") {
                    handler.postDelayed({
                        if (finished) return@postDelayed
                        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                        runCatching { view.draw(Canvas(bmp)) }
                        if (IconPipeline.isBlank(bmp)) {
                            bmp.recycle()
                            finish(null)
                        } else {
                            finish(bmp)
                        }
                    }, 60)
                }
            }
        }

        handler.postDelayed({ finish(null) }, 4000)
        wv.loadDataWithBaseURL("https://localhost/", html, "text/html", "utf-8", null)
    }
}
