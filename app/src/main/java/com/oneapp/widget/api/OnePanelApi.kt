package com.oneapp.widget.api

import com.oneapp.widget.data.Snapshot
import com.oneapp.widget.data.TokenRequest
import com.oneapp.widget.data.TokenResponse
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Streaming
import okhttp3.ResponseBody
import java.util.concurrent.TimeUnit

/**
 * OnePanel App API
 * ------------------------------------------------------------------
 * 认证：Authorization: Bearer <token>（不是 Cookie，也不是自定义 header）
 * Token 来源：面板 → 设置 → API 接口 → 生成 App Token
 *
 * 关键接口：
 *   GET  /api/app/ping                  联通性测试（无需鉴权）
 *   GET  /api/app/snapshot              全量快照（ETag/304 增量）
 *   GET  /api/app/bookmarks             只读书签（最小请求）
 *   GET  /api/app/icon/{uid}            本地图标二进制
 *   GET  /api/app/nodes                 节点列表
 *   POST /api/app/token                 用管理员 Cookie 换长期 token（App 里一般用不上，手动填更稳）
 */
interface OnePanelApi {

    @GET("/api/app/ping")
    suspend fun ping()

    @GET("/api/app/snapshot")
    suspend fun snapshot(
        @Header("Authorization") auth: String,
        /** 上次拿到的 ETag，服务端版本没变会直接 304 */
        @Header("If-None-Match") etag: String? = null,
    ): Snapshot

    @GET("/api/app/bookmarks")
    suspend fun bookmarks(@Header("Authorization") auth: String): Snapshot

    @GET("/api/app/nodes")
    suspend fun nodes(@Header("Authorization") auth: String): Snapshot

    /** 本地图标（data: 超过 2KB 时服务端会剥离，客户端按需取） */
    @Streaming
    @GET("/api/app/icon/{uid}")
    suspend fun icon(
        @Header("Authorization") auth: String,
        @Path("uid") uid: String,
    ): ResponseBody

    @POST("/api/app/token")
    suspend fun createToken(@Body body: TokenRequest): TokenResponse
}

object ApiFactory {
    fun create(baseUrl: String): OnePanelApi {
        val normalized = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
        val logging = HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BASIC
        }
        val client = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .addInterceptor(logging)
            .build()
        return Retrofit.Builder()
            .baseUrl(normalized)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(OnePanelApi::class.java)
    }
}
