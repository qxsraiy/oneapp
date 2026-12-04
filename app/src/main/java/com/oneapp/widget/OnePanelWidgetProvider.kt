package com.oneapp.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews

/**
 * 小部件 Provider
 * 没有标题栏：整块就是书签列表，点卡片直接开浏览器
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

            val svc = Intent(ctx, OnePanelRemoteViewsService::class.java)
            svc.data = Uri.parse(svc.toUri(Intent.URI_INTENT_SCHEME))
            rv.setRemoteAdapter(R.id.widgetGrid, svc)
            rv.setEmptyView(R.id.widgetGrid, R.id.widgetEmptyView)

            val tpl = Intent(ctx, OnePanelWidgetProvider::class.java).apply { action = ACTION_OPEN_URL }
            rv.setPendingIntentTemplate(
                R.id.widgetGrid,
                PendingIntent.getBroadcast(ctx, 0, tpl, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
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