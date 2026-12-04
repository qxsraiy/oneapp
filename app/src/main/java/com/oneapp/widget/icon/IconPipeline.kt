package com.oneapp.widget.icon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.view.ViewGroup
import com.caverock.androidsvg.SVG
import java.io.File
import java.security.MessageDigest

/**
 * 3 级解码管线
 *   ① PNG/JPEG/WebP/GIF/BMP → BitmapFactory
 *   ② ICO (00 00 01 00)      → IcoDecoder（纯 Kotlin）
 *   ③ SVG (<svg / <?xml)     → AndroidSVG 快通道 → 失败/空白 → 内联 WebView
 */
object IconPipeline {

    const val TARGET_SIZE = 96

    fun fetchAndCacheIcon(
        context: Context,
        host: ViewGroup?,
        cacheDir: File,
        url: String,
        serverUrl: String,
        appToken: String,
    ): File? {
        cacheDir.mkdirs()
        val outFile = File(cacheDir, keyOf(url))
        if (outFile.exists() && outFile.length() > 0) return outFile

        val bytes = IconDownloader.downloadBytes(url, serverUrl, appToken) ?: return null
        val bmp = decodeToBitmapSync(context, host, bytes) ?: return null

        val scaled = if (bmp.width == TARGET_SIZE && bmp.height == TARGET_SIZE) bmp
                     else Bitmap.createScaledBitmap(bmp, TARGET_SIZE, TARGET_SIZE, true).also {
                         if (it !== bmp) bmp.recycle()
                     }
        runCatching { outFile.outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        if (scaled !== bmp) scaled.recycle() else if (!bmp.isRecycled) bmp.recycle()
        return if (outFile.exists()) outFile else null
    }

    /** 同步解码（只能处理位图 / ICO / AndroidSVG；WebView 兜底要走协程版） */
    fun decodeToBitmapSync(context: Context, host: ViewGroup?, bytes: ByteArray): Bitmap? {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { return it }
        if (IcoDecoder.isIco(bytes)) {
            IcoDecoder.decodeLargest(bytes)?.let { return it }
        }
        val text = runCatching { bytes.toString(Charsets.UTF_8) }.getOrNull()
        if (text != null && looksLikeSvg(text)) {
            tryAndroidSvg(text)?.let { return it }
        }
        return null
    }

    /** 异步版：SVG 会用内联 WebView 兜底 */
    suspend fun decodeWithWebView(context: Context, host: ViewGroup, bytes: ByteArray): Bitmap? {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { return it }
        if (IcoDecoder.isIco(bytes)) {
            IcoDecoder.decodeLargest(bytes)?.let { return it }
        }
        val text = runCatching { bytes.toString(Charsets.UTF_8) }.getOrNull() ?: return null
        if (!looksLikeSvg(text)) return null
        tryAndroidSvg(text)?.let { return it }
        return SvgWebRenderer.renderSvgToBitmap(context, host, text, TARGET_SIZE)
    }

    private fun looksLikeSvg(text: String): Boolean {
        val head = text.take(512).lowercase()
        return head.contains("<svg") || (head.contains("<?xml") && text.contains("<svg", ignoreCase = true))
    }

    private fun tryAndroidSvg(rawSvg: String): Bitmap? = runCatching {
        val fixed = SvgWebRenderer.prepareSvgForInline(rawSvg)
        val svg = SVG.getFromString(fixed)
        svg.setDocumentWidth(TARGET_SIZE.toFloat())
        svg.setDocumentHeight(TARGET_SIZE.toFloat())
        val bmp = Bitmap.createBitmap(TARGET_SIZE, TARGET_SIZE, Bitmap.Config.ARGB_8888)
        svg.renderToCanvas(Canvas(bmp))
        if (isBlank(bmp)) { bmp.recycle(); null } else bmp
    }.getOrNull()

    fun isBlank(bmp: Bitmap): Boolean {
        val stepX = maxOf(1, bmp.width / 10)
        val stepY = maxOf(1, bmp.height / 10)
        var x = 0
        while (x < bmp.width) {
            var y = 0
            while (y < bmp.height) {
                if (Color.alpha(bmp.getPixel(x, y)) > 8) return false
                y += stepY
            }
            x += stepX
        }
        return true
    }

    fun keyOf(url: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return d.joinToString("") { "%02x".format(it) }
    }
}
