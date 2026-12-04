package com.oneapp.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.oneapp.widget.data.Bookmark
import com.oneapp.widget.data.PreferencesManager
import com.oneapp.widget.data.Snapshot

/**
 * 小部件渲染引擎
 * ------------------------------------------------------------------
 * 平铺 + 分组小标题（不折叠）
 *
 * 【关键限制】RemoteViewsFactory 不支持多种 item 布局（getItemViewType 不是接口方法，
 * getViewTypeCount 只能返回 1），所以组标题和书签共用 widget_bookmark_item.xml：
 *   书签：图标可见 + 名字
 *   组标题：图标隐藏 + 名字加粗（占一整列的宽度由 GridView 自己排）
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

        override fun onCreate() {}
        override fun onDestroy() { rows = emptyList() }

        override fun onDataSetChanged() {
            val prefs = PreferencesManager.getInstance(context)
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
            // groups 里没列到的分组兜底
            for ((g, list) in grouped) {
                if (g in order) continue
                if (list.isEmpty()) continue
                out.add(Row.Header(g))
                for (b in list) out.add(Row.Card(b))
            }
            rows = out
        }

        override fun getCount(): Int = rows.size
        override fun getViewTypeCount(): Int = 1
        override fun getItemId(position: Int): Long = position.toLong()
        override fun hasStableIds(): Boolean = false
        override fun getLoadingView(): RemoteViews? = null

        override fun getViewAt(position: Int): RemoteViews? {
            val row = rows.getOrNull(position) ?: return null
            val prefs = PreferencesManager.getInstance(context)
            return when (row) {
                is Row.Header -> {
                    val rv = RemoteViews(context.packageName, R.layout.widget_bookmark_item)
                    rv.setTextViewText(R.id.tvName, "▎" + row.title)
                    rv.setViewVisibility(R.id.ivIcon, android.view.View.GONE)
                    rv.setViewVisibility(R.id.tvName, android.view.View.VISIBLE)
                    rv.setFloat(R.id.tvName, "setTextSize", 11f)
                    // 组头不可点
                    rv.setOnClickFillInIntent(R.id.rootCard, Intent())
                    rv
                }
                is Row.Card -> buildCard(row.item, prefs)
            }
        }

        private fun buildCard(item: Bookmark, prefs: PreferencesManager): RemoteViews {
            val rv = RemoteViews(context.packageName, R.layout.widget_bookmark_item)
            rv.setTextViewText(R.id.tvName, item.name)
            rv.setViewVisibility(R.id.ivIcon, android.view.View.VISIBLE)
            rv.setFloat(R.id.tvName, "setTextSize", 10f)

            val cache = com.oneapp.widget.data.IconCache.getInstance(context)
            val bmp: Bitmap? = cache.getIcon(item, prefs.serverUrl, prefs.appToken)
            if (bmp != null) rv.setImageViewBitmap(R.id.ivIcon, bmp)
            else rv.setImageViewResource(R.id.ivIcon, R.drawable.ic_placeholder)

            val fill = Intent().apply {
                putExtra("url", item.url)
                putExtra("openInChrome", prefs.openInChrome)
            }
            rv.setOnClickFillInIntent(R.id.rootCard, fill)
            return rv
        }
    }
}