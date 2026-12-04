package com.oneapp.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews
import com.oneapp.widget.data.PreferencesManager

/**
 * 小部件 Provider：生命周期 + 点击跳转 + 刷新
 */
class OnePanelWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        for (id in ids) mgr.updateAppWidget(id, buildViews(ctx))
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        when (intent.action) {
            ACTION_REFRESH -> {
                val mgr = AppWidgetManager.getInstance(ctx)
                val ids = mgr.getAppWidgetIds(ComponentName(ctx, OnePanelWidgetProvider::class.java))
                mgr.notifyAppWidgetViewDataChanged(ids, R.id.widgetGrid)
                updateAll(ctx)
            }
            ACTION_OPEN_URL -> {
                val url = intent.getStringExtra("url") ?: return
                val chrome = intent.getBooleanExtra("openInChrome", false)
                openUrl(ctx, url, chrome)
            }
        }
    }

    companion object {
        const val ACTION_REFRESH = "com.oneapp.widget.REFRESH"
        const val ACTION_OPEN_URL = "com.oneapp.widget.OPEN_URL"

        fun buildViews(ctx: Context): RemoteViews {
            val rv = RemoteViews(ctx.packageName, R.layout.widget_layout)
            val prefs = PreferencesManager.getInstance(ctx)

            // 标题 + 状态
            rv.setTextViewText(R.id.tvTitle, "OnePanel")
            rv.setTextViewText(
                R.id.tvSubtitle,
                if (prefs.isConfigured) (prefs.updatedAt ?: "未同步") else "点这里去配置"
            )

            // GridView 绑定 RemoteViewsService
            val svc = Intent(ctx, OnePanelRemoteViewsService::class.java)
            svc.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)
            svc.data = Uri.parse(svc.toUri(Intent.URI_INTENT_SCHEME))
            rv.setRemoteAdapter(R.id.widgetGrid, svc)
            rv.setEmptyView(R.id.widgetGrid, R.id.tvEmpty)

            // 卡片点击 → 发广播到 Provider → 由这里打开浏览器
            val fill = Intent(ctx, OnePanelWidgetProvider::class.java).apply {
                action = ACTION_OPEN_URL
            }
            val pi = PendingIntent.getBroadcast(
                ctx, 0, fill,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            rv.setPendingIntentTemplate(R.id.widgetGrid, pi)

            // 刷新按钮
            val refresh = Intent(ctx, OnePanelWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
            }
            val rpi = PendingIntent.getBroadcast(
                ctx, 1, refresh,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            rv.setOnClickPendingIntent(R.id.btnRefreshWidget, rpi)

            // 点标题进入 App
            val open = Intent(ctx, MainActivity::class.java)
            val opi = PendingIntent.getActivity(
                ctx, 2, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            rv.setOnClickPendingIntent(R.id.tvTitle, opi)
            return rv
        }

        fun updateAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, OnePanelWidgetProvider::class.java))
            for (id in ids) mgr.updateAppWidget(id, buildViews(ctx))
        }

        private fun openUrl(ctx: Context, url: String, chrome: Boolean) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            if (chrome) intent.setPackage("com.android.chrome")
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { ctx.startActivity(intent) }.onFailure {
                // Chrome 不可用 → 回退默认浏览器
                val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { ctx.startActivity(fallback) }
            }
        }
    }
}