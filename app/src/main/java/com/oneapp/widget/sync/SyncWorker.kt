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
        /**
         * 同步一次，返回 true 表示数据有变化（需要重绘小部件）
         * 304 时返回 false
         */
        fun syncOnce(context: Context, prefs: PreferencesManager): Boolean {
            if (!prefs.isConfigured) throw IllegalStateException("未配置服务器和 Token")
            val api = ApiFactory.create(prefs.serverUrl)
            // retrofit 的 suspend 调用遇到 304 会抛 HttpException，这里用 runCatching 区分
            return try {
                val snap = kotlinx.coroutines.runBlocking {
                    api.snapshot("Bearer " + prefs.appToken, prefs.snapshotEtag)
                }
                prefs.cachedSnapshot = snap
                prefs.updatedAt = snap.updatedAt ?: "未知"
                prefs.snapshotEtag = "\"v" + snap.version + "\""
                true
            } catch (e: retrofit2.HttpException) {
                if (e.code() == 304) false else throw e
            }
        }
    }
}