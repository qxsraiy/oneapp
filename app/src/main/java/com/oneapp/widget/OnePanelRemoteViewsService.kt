package com.oneapp.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.oneapp.widget.data.Bookmark
import com.oneapp.widget.data.PreferencesManager
import com.oneapp.widget.data.Snapshot

/**
 * 小部件渲染引擎（对齐 SunPanelWidget 的排列方式）
 * ------------------------------------------------------------------
 *  ① GridView numColumns=1 → 单列列表（不是网格）
 *  ② 每个书签是横向卡片：左侧 44dp 图标，右侧名称 + 备注
 *  ③ 组标题：无图标，只有加粗组名，背景透明
 *  ④ 无图标时用首字母 + 彩色圆角背景兜底
 */
class OnePanelRemoteViewsService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        return Factory(applicationContext)
    }

    class Factory(private val context: Context) : RemoteViewsFactory {

        private sealed class Row {
            data class Header(val title: String) : Row()
            data class Card(val item: Bookmark) : Row()
        }

        private var rows: List<Row> = emptyList()

        // 颜色缓存：onDataSetChanged 里读一次，避免每张卡片读 SharedPreferences
        private var cachedBaseColor: Int = android.graphics.Color.WHITE
        private var cachedAlpha: Int = 102   // 40% → 102/255

        override fun onCreate() {}
        override fun onDestroy() { rows = emptyList() }

        override fun onDataSetChanged() {
            val prefs = PreferencesManager.getInstance(context)
            cachedBaseColor = try { android.graphics.Color.parseColor(prefs.cardColor) } catch (_: Exception) { android.graphics.Color.WHITE }
            cachedAlpha = (prefs.cardOpacity * 255 / 100).coerceIn(0, 255)
            val snap: Snapshot? = prefs.cachedSnapshot
            if (snap == null) { rows = emptyList(); return }

            val out = ArrayList<Row>()
            val grouped = snap.bookmarks.groupBy { it.group }
            val order = snap.groups.ifEmpty { grouped.keys.toList() }
            for (g in order) {
                val list = grouped[g] ?: continue
                if (list.isEmpty()) continue
                out.add(Row.Header(g))
                for (b in list) out.add(Row.Card(b))
            }
            for ((g, list) in grouped) {
                if (g in order) continue
                if (list.isEmpty()) continue
                out.add(Row.Header(g))
                for (b in list) out.add(Row.Card(b))
            }
            rows = out

            // 【关键】把这一屏所有图标丢给后台下载队列，下载完自动通知小部件重绘
            val bookmarks = out.filterIsInstance<Row.Card>().map { it.item }
            val cache = com.oneapp.widget.data.IconCache.getInstance(context)
            cache.onAllDone = {
                cache.onAllDone = null
                runCatching {
                    val mgr = android.appwidget.AppWidgetManager.getInstance(context)
                    val comp = android.content.ComponentName(context, OnePanelWidgetProvider::class.java)
                    val ids = mgr.getAppWidgetIds(comp)
                    if (ids.isNotEmpty()) mgr.notifyAppWidgetViewDataChanged(ids, R.id.widgetGrid)
                }
            }
            cache.preload(bookmarks, prefs.serverUrl, prefs.appToken)
        }

        override fun getCount(): Int = rows.size
        override fun getViewTypeCount(): Int = 1
        override fun getItemId(position: Int): Long = position.toLong()
        override fun hasStableIds(): Boolean = false
        override fun getLoadingView(): RemoteViews? = null

        override fun getViewAt(position: Int): RemoteViews {
            val row = rows.getOrNull(position)
                ?: return RemoteViews(context.packageName, R.layout.widget_bookmark_item)
            val views = RemoteViews(context.packageName, R.layout.widget_bookmark_item)
            when (row) {
                is Row.Header -> renderHeader(views, row.title)
                is Row.Card -> renderCard(views, row.item)
            }
            return views
        }

        /** 组标题：纯文字，无卡片底、无水波、无点击 */
        private fun renderHeader(views: RemoteViews, title: String) {
            // 背景透明 → 不挡桌面、不显示水波
            applyCardBackground(views, Color.TRANSPARENT)
            views.setTextViewText(R.id.widgetItemTitle, title)
            views.setTextViewTextSize(R.id.widgetItemTitle, android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
            views.setViewVisibility(R.id.widgetItemIconBox, View.GONE)
            views.setViewVisibility(R.id.widgetItemIconImg, View.GONE)
            views.setViewVisibility(R.id.widgetItemIcon, View.GONE)
            views.setViewVisibility(R.id.widgetItemDesc, View.GONE)
            // 清空 GridView 复用带来的旧点击事件
            views.setOnClickFillInIntent(R.id.widgetItemRoot, Intent())
        }

        /** 书签卡片：图标 + 名称 + 备注 */
        private fun renderCard(views: RemoteViews, item: Bookmark) {
            val prefs = PreferencesManager.getInstance(context)
            views.setViewVisibility(R.id.widgetItemIconBox, View.VISIBLE)
            views.setViewVisibility(R.id.widgetItemDesc, View.VISIBLE)
            applyCardBackground(views, null)

            views.setTextViewText(R.id.widgetItemTitle, item.name.ifBlank { "未命名" })
            views.setTextViewTextSize(R.id.widgetItemTitle, android.util.TypedValue.COMPLEX_UNIT_SP, 15f)

            // 备注：优先 description，其次域名
            val desc = when {
                item.desc.isNotBlank() -> item.desc
                item.url.isNotBlank() -> shortDomain(item.url)
                else -> ""
            }
            views.setTextViewText(R.id.widgetItemDesc, desc)

            // 真实图标（只查缓存，不阻塞；后台已预下载）
            val cache = com.oneapp.widget.data.IconCache.getInstance(context)
            val bmp: Bitmap? = cache.peek(item, prefs.serverUrl, prefs.appToken)
            if (bmp != null) {
                views.setViewVisibility(R.id.widgetItemIconImg, View.VISIBLE)
                views.setViewVisibility(R.id.widgetItemIcon, View.GONE)
                views.setImageViewBitmap(R.id.widgetItemIconImg, bmp)
            } else {
                // 字母兜底：首字母 + 彩色圆角背景
                val letter = item.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
                val bg = colorFor(item.name)
                views.setViewVisibility(R.id.widgetItemIconImg, View.GONE)
                views.setViewVisibility(R.id.widgetItemIcon, View.VISIBLE)
                views.setTextViewText(R.id.widgetItemIcon, letter)
                views.setInt(R.id.widgetItemIcon, "setBackgroundColor", bg)
            }

            // 点击 → 填 url
            val target = when {
                item.url.isNotBlank() -> item.url
                item.urls.isNotEmpty() -> item.urls[0].url
                else -> ""
            }
            val httpUrl = if (target.startsWith("http://") || target.startsWith("https://")) target
                          else if (target.isNotBlank()) "https://$target" else ""
            val fill = Intent().apply {
                data = android.net.Uri.parse(httpUrl)
                putExtra("click_url", httpUrl)
                putExtra("openInChrome", prefs.openInChrome)
            }
            views.setOnClickFillInIntent(R.id.widgetItemRoot, fill)
        }

        /** 卡片底色：用户设定色 + 透明度（API 31+ 用 tint 保留圆角/水波） */
        private fun applyCardBackground(views: RemoteViews, overrideColor: Int?) {
            try {
                val finalColor = if (overrideColor != null) {
                    overrideColor
                } else {
                    (cachedBaseColor and 0x00FFFFFF) or (cachedAlpha shl 24)
                }
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    views.setColorStateList(
                        R.id.widgetItemBg,
                        "setBackgroundTintList",
                        android.content.res.ColorStateList.valueOf(finalColor)
                    )
                } else {
                    views.setInt(R.id.widgetItemBg, "setBackgroundColor", finalColor)
                }
            } catch (_: Exception) {
            }
        }

        private fun shortDomain(url: String): String =
            runCatching { android.net.Uri.parse(url).host ?: url }.getOrDefault(url)

        /** 按名字哈希生成稳定的彩色背景 */
        private fun colorFor(name: String): Int {
            val palette = intArrayOf(
                0xFF3B82F6.toInt(), 0xFF10B981.toInt(), 0xFFF59E0B.toInt(),
                0xFFEF4444.toInt(), 0xFF8B5CF6.toInt(), 0xFF06B6D4.toInt(),
                0xFFEC4899.toInt(), 0xFF84CC16.toInt()
            )
            val h = Math.abs(name.hashCode())
            return palette[h % palette.size]
        }
    }
}