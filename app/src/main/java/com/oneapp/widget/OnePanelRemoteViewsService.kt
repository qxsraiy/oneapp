package com.oneapp.widget

import android.appwidget.AppWidgetManager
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
 * 平铺 + 分组小标题（不折叠）：
 *   [▎服务器]        ← 组头（不可点）
 *   [NAS] [PT] ...   ← 书签卡片
 *   [▎书签]
 *   [GitHub] ...
 *
 * 两种 viewType：0=组头，1=书签
 */
class OnePanelRemoteViewsService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        return Factory(applicationContext)
    }

    class Factory(private val context: Context) : RemoteViewsFactory {

        /** 扁平化后的行：Header(name) 或 Card(bookmark) */
        private sealed class Row {
            data class Header(val title: String) : Row()
            data class Card(val item: Bookmark) : Row()
        }

        private var rows: List<Row> = emptyList()

        override fun onCreate() {}
        override fun onDestroy() {}

        override fun onDataSetChanged() {
            val prefs = PreferencesManager.getInstance(context)
            val snap: Snapshot? = prefs.cachedSnapshot
            if (snap == null) { rows = emptyList(); return }

            val out = ArrayList<Row>()
            // 按快照里的 groups 顺序分组；每组的书签保持服务端给好的顺序
            val grouped = snap.bookmarks.groupBy { it.group }
            val order = snap.groups.ifEmpty { grouped.keys.toList() }
            for (g in order) {
                val list = grouped[g] ?: continue
                if (list.isEmpty()) continue
                out.add(Row.Header(g))
                for (b in list) out.add(Row.Card(b))
            }
            // groups 里没列到但实际存在的分组（数据不一致时的兜底）
            for ((g, list) in grouped) {
                if (g in order) continue
                if (list.isEmpty()) continue
                out.add(Row.Header(g))
                for (b in list) out.add(Row.Card(b))
            }
            rows = out
        }

        override fun getCount(): Int = rows.size

        override fun getViewTypeCount(): Int = 2

        override fun getItemViewType(position: Int): Int =
            if (rows[position] is Row.Header) 0 else 1

        override fun getItemId(position: Int): Long = position.toLong()

        override fun hasStableIds(): Boolean = false

        override fun getViewAt(position: Int): RemoteViews? {
            val row = rows.getOrNull(position) ?: return null
            return when (row) {
                is Row.Header -> buildHeader(row.title)
                is Row.Card -> buildCard(row.item)
            }
        }

        private fun buildHeader(title: String): RemoteViews {
            val rv = RemoteViews(context.packageName, R.layout.widget_group_header)
            rv.setTextViewText(R.id.tvGroupName, title)
            return rv
        }

        private fun buildCard(item: Bookmark): RemoteViews {
            val rv = RemoteViews(context.packageName, R.layout.widget_bookmark_item)
            rv.setTextViewText(R.id.tvName, item.name)

            val prefs = PreferencesManager.getInstance(context)
            val cache = com.oneapp.widget.data.IconCache.getInstance(context)
            val bmp: Bitmap? = cache.getIcon(item, prefs.serverUrl, prefs.appToken)
            if (bmp != null) {
                rv.setImageViewBitmap(R.id.ivIcon, bmp)
            } else {
                rv.setImageViewResource(R.id.ivIcon, R.drawable.ic_placeholder)
            }

            // 点击：显式 Intent 走 PendingIntent 的 fillIn 机制不合适（要 url 和 Chrome 开关），
            // 走「点一下 → 广播到 Provider → 由 Activity 打开」的链路
            val fill = Intent().apply {
                putExtra("url", item.url)
                putExtra("openInChrome", prefs.openInChrome)
            }
            rv.setOnClickFillInIntent(R.id.rootCard, fill)
            return rv
        }
    }
}