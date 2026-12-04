package com.oneapp.widget.sync

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.oneapp.widget.api.ApiFactory
import com.oneapp.widget.data.PreferencesManager

/**
 * 定时同步快照
 * ------------------------------------------------------------------
 * 流程：
 *   1. 带 ETag 请求 /api/app/snapshot
 *   2. 服务端返回 304 → 直接退出（几乎零流量）
 *   3. 返回新快照 → 写 SharedPreferences → 通知小部件重绘
 */
class SyncWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        return try {
            syncOnce(applicationContext, PreferencesManager.getInstance(applicationContext))
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {

        /** 并发 ping 所有候选地址，选最快的写进 activeUrl */
        private fun pickFastest(prefs: PreferencesManager) {
            val primary = prefs.primaryUrl.ifBlank { prefs.serverUrl }
            if (primary.isBlank()) return
            val alts = prefs.alternativeUrls.split(',').map { it.trim() }.filter { it.isNotBlank() }
            val candidates = (listOf(primary) + alts).distinct()
            if (candidates.size <= 1) { prefs.activeUrl = ""; return }

            val client = okhttp3.OkHttpClient.Builder()
                .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .build()

            val best = candidates.mapNotNull { url ->
                try {
                    val t0 = System.currentTimeMillis()
                    val req = okhttp3.Request.Builder().url(url.trimEnd('/') + "/api/app/ping").build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val ms = System.currentTimeMillis() - t0
                        url to ms
                    }
                } catch (_: Exception) { null }
            }.minByOrNull { it.second }

            prefs.activeUrl = best?.first ?: ""
            // 成功后把快照里的其它节点存起来（下次多几个候选）
        }
        /**
         * 同步一次，返回 true 表示数据有变化（需要重绘小部件）
         * 304 时返回 false
         */
        fun syncOnce(context: Context, prefs: PreferencesManager): Boolean {
            if (!prefs.isConfigured) throw IllegalStateException("未配置服务器和 Token")

            // ① 测速选最快的节点（失败就让 currentUrl 保持主地址）
            runCatching { pickFastest(prefs) }

            // ② 用选中的地址拉快照
            val api = ApiFactory.create(prefs.currentUrl())
            // retrofit 的 suspend 调用遇到 304 会抛 HttpException，这里用 runCatching 区分
            return try {
                val snap = kotlinx.coroutines.runBlocking {
                    api.snapshot("Bearer " + prefs.appToken, prefs.snapshotEtag)
                }
                prefs.cachedSnapshot = snap

                // 把快照里其他节点的地址存成候选（下次测速会用到）
                val alts = snap.nodes.flatMap { it.urls }
                    .map { it.trim() }
                    .filter { it.isNotBlank() && it != prefs.primaryUrl && it != prefs.serverUrl }
                    .distinct()
                prefs.alternativeUrls = alts.joinToString(",")
                prefs.updatedAt = snap.updatedAt ?: "未知"
                prefs.snapshotEtag = "\"v" + snap.version + "\""
                true
            } catch (e: retrofit2.HttpException) {
                if (e.code() == 304) false else throw e
            }
        }
    }
}