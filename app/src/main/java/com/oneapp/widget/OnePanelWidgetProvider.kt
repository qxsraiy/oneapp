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
                val url = intent.getStringExtra("click_url")
                    ?: intent.data?.toString()
                    ?: return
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

            rv.setTextViewText(R.id.tvTitle, "OnePanel")
            rv.setTextViewText(
                R.id.tvSubtitle,
                if (prefs.isConfigured) (prefs.updatedAt ?: "未同步") else "点标题去配置"
            )

            val svc = Intent(ctx, OnePanelRemoteViewsService::class.java)
            svc.data = Uri.parse(svc.toUri(Intent.URI_INTENT_SCHEME))
            rv.setRemoteAdapter(R.id.widgetGrid, svc)
            rv.setEmptyView(R.id.widgetGrid, R.id.widgetEmptyView)

            // 卡片点击模板
            val tpl = Intent(ctx, OnePanelWidgetProvider::class.java).apply { action = ACTION_OPEN_URL }
            val tplPi = PendingIntent.getBroadcast(
                ctx, 0, tpl,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            rv.setPendingIntentTemplate(R.id.widgetGrid, tplPi)

            // 刷新按钮
            val refresh = Intent(ctx, OnePanelWidgetProvider::class.java).apply { action = ACTION_REFRESH }
            rv.setOnClickPendingIntent(
                R.id.btnRefreshWidget,
                PendingIntent.getBroadcast(ctx, 1, refresh, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            )

            // 点标题进 App
            rv.setOnClickPendingIntent(
                R.id.tvTitle,
                PendingIntent.getActivity(ctx, 2, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            )
            return rv
        }

        fun updateAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, OnePanelWidgetProvider::class.java))
            for (id in ids) mgr.updateAppWidget(id, buildViews(ctx))
        }

        private fun openUrl(ctx: Context, url: String, chrome: Boolean) {
            if (url.isBlank()) return
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            if (chrome) intent.setPackage("com.android.chrome")
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { ctx.startActivity(intent) }.onFailure {
                val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { ctx.startActivity(fallback) }
            }
        }
    }
}