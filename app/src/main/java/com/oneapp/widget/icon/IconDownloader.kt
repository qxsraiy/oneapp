package com.oneapp.widget.icon

import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * 统一下载：Bearer（本地接口）+ Referer（外链防盗链）+ UA + gzip 兜底
 */
object IconDownloader {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        // 【v3.42.0】部分 CDN 强制返回 Content-Encoding: br（Brotli），
        // OkHttp 原生只认 gzip，不加这个拦截器会拿到一堆二进制乱码
        .addInterceptor(okhttp3.brotli.BrotliInterceptor)
        .build()

    /** mdi:nas / logos:docker-icon → Iconify SVG URL；直链原样返回 */
    fun resolveUrl(rawIcon: String?, uid: String?, hasLocalIcon: Boolean, serverUrl: String): String? {
        if (hasLocalIcon && !uid.isNullOrBlank() && serverUrl.isNotBlank()) {
            return serverUrl.trimEnd('/') + "/api/app/icon/" + uid
        }
        val icon = rawIcon?.trim().orEmpty()
        if (icon.isEmpty()) return null
        if (!icon.startsWith("http://") && !icon.startsWith("https://") && icon.contains(":")) {
            val parts = icon.split(":", limit = 2)
            val prefix = parts[0].trim()
            val name = parts[1].trim()
            if (prefix.isNotEmpty() && name.isNotEmpty()) {
                return "https://api.iconify.design/" + prefix + "/" + name + ".svg?height=96"
            }
        }
        return icon
    }

    fun downloadBytes(url: String, serverUrl: String, appToken: String): ByteArray? {
        return runCatching {
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36")
            if (serverUrl.isNotBlank() && url.startsWith(serverUrl.trimEnd('/'))) {
                if (appToken.isNotBlank()) builder.header("Authorization", "Bearer " + appToken)
            } else {
                val uri = Uri.parse(url)
                if (!uri.scheme.isNullOrBlank() && !uri.host.isNullOrBlank()) {
                    builder.header("Referer", uri.scheme + "://" + uri.host + "/")
                }
            }
            client.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val raw = resp.body?.bytes() ?: return@runCatching null
                gunzipIfNeeded(raw)
            }
        }.getOrNull()
    }

    private fun gunzipIfNeeded(bytes: ByteArray): ByteArray {
        if (bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) {
            return runCatching {
                GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
            }.getOrDefault(bytes)
        }
        return bytes
    }
}
