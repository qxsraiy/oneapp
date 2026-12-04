package com.oneapp.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.Bundle
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.work.*
import com.oneapp.widget.api.ApiFactory
import com.oneapp.widget.data.PreferencesManager
import com.oneapp.widget.sync.SyncWorker
import kotlinx.coroutines.*
import java.util.concurrent.TimeUnit

/**
 * OneApp 设置页
 * 只做三件事：填地址+Token、测试/同步、改列数和 Chrome 开关
 */
class MainActivity : AppCompatActivity() {

    private lateinit var prefs: PreferencesManager
    private lateinit var etServer: EditText
    private lateinit var etToken: EditText
    private lateinit var tvStatus: TextView
    private lateinit var btnTest: Button
    private lateinit var btnRefresh: Button
    private lateinit var spColumns: Spinner
    private lateinit var cbChrome: CheckBox
    private lateinit var viewColorSwatch: View
    private lateinit var tvColorHex: TextView
    private lateinit var sbOpacity: SeekBar
    private lateinit var tvOpacityLabel: TextView
    private lateinit var tvIconStat: TextView
    private lateinit var tvIconError: TextView
    private lateinit var btnRetryIcons: com.google.android.material.button.MaterialButton

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val columnOptions = listOf("自动", "2 列", "3 列", "4 列", "5 列", "6 列")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        prefs = PreferencesManager.getInstance(this)
        etServer = findViewById(R.id.etServer)
        etToken = findViewById(R.id.etToken)
        tvStatus = findViewById(R.id.tvStatus)
        btnTest = findViewById(R.id.btnTest)
        btnRefresh = findViewById(R.id.btnRefresh)
        spColumns = findViewById(R.id.spColumns)
        cbChrome = findViewById(R.id.cbChrome)
        viewColorSwatch = findViewById(R.id.viewColorSwatch)
        tvColorHex = findViewById(R.id.tvColorHex)
        sbOpacity = findViewById(R.id.sbOpacity)
        tvOpacityLabel = findViewById(R.id.tvOpacityLabel)
        tvIconStat = findViewById(R.id.tvIconStat)
        tvIconError = findViewById(R.id.tvIconError)
        btnRetryIcons = findViewById(R.id.btnRetryIcons)

        etServer.setText(prefs.serverUrl)
        etToken.setText(prefs.appToken)
        cbChrome.isChecked = prefs.openInChrome

        // 颜色配置
        applyColorUi(prefs.cardColor)
        sbOpacity.progress = prefs.cardOpacity
        tvOpacityLabel.text = "不透明度 " + prefs.cardOpacity + "%"
        viewColorSwatch.setOnClickListener { showColorPicker() }
        sbOpacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                prefs.cardOpacity = progress
                tvOpacityLabel.text = "不透明度 " + progress + "%"
                refreshWidget()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, columnOptions).also {
            spColumns.adapter = it
            val saved = prefs.columns
            spColumns.setSelection(if (saved in 2..6) saved - 1 else 0)
        }

        etServer.setOnFocusChangeListener { _, has -> if (!has) saveInputs() }
        etToken.setOnFocusChangeListener { _, has -> if (!has) saveInputs() }

        spColumns.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                prefs.columns = if (pos == 0) 0 else pos + 1
                refreshWidget()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        cbChrome.setOnCheckedChangeListener { _, checked -> prefs.openInChrome = checked }

        btnTest.setOnClickListener { doTest() }
        btnRefresh.setOnClickListener { scope.launch { doSync(true) } }
        btnRetryIcons.setOnClickListener { retryIcons() }

        updateStatus()
        if (prefs.isConfigured) scope.launch { runCatching { doSync(false) } }
        schedulePeriodicSync()
    }

    private fun saveInputs() {
        val url = etServer.text.toString().trim().trimEnd('/')
        if (url != prefs.primaryUrl) {
            prefs.primaryUrl = url
            prefs.serverUrl = url
            prefs.activeUrl = ""   // 主地址变了，清掉测速结果
        }
        prefs.appToken = etToken.text.toString().trim()
        updateStatus()
    }

    private fun updateStatus() {
        val configured = prefs.isConfigured
        val last = prefs.updatedAt
        tvStatus.text = when {
            !configured -> "未配置：填好地址和 Token 后点「测试连接」"
            last != null -> "已配置 · 上次同步 " + last
            else -> "已配置 · 还没成功同步过"
        }
        tvStatus.setBackgroundColor(if (configured) 0xFFE0F2FE.toInt() else 0xFFE5E7EB.toInt())
    }

    private fun doTest() {
        saveInputs()
        if (!prefs.isConfigured) return toast("请先填地址和 Token")
        btnTest.isEnabled = false
        tvStatus.text = "正在测试…"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val api = ApiFactory.create(prefs.serverUrl)
                    api.ping()
                    api.snapshot("Bearer " + prefs.appToken, prefs.snapshotEtag)
                }
            }
            btnTest.isEnabled = true
            result.onSuccess {
                tvStatus.text = "连接成功 · 快照版本 v" + it.version
                tvStatus.setBackgroundColor(0xFFE0F2FE.toInt())
                prefs.cachedSnapshot = it
                prefs.updatedAt = it.updatedAt ?: "未知"
                refreshWidget()
            }.onFailure {
                tvStatus.text = "连接失败：" + (it.message ?: "")
                tvStatus.setBackgroundColor(0xFFFEE2E2.toInt())
            }
        }
    }

    private suspend fun doSync(manual: Boolean) {
        saveInputs()
        if (!prefs.isConfigured) return
        if (manual) {
            btnRefresh.isEnabled = false
            tvStatus.text = "正在同步…"
        }
        val result = withContext(Dispatchers.IO) {
            runCatching { SyncWorker.syncOnce(this@MainActivity, prefs) }
        }
        if (manual) btnRefresh.isEnabled = true
        result.onSuccess { changed ->
            if (changed) {
                tvStatus.text = "已同步 · " + (prefs.updatedAt ?: "")
                updateIconStat()
                renderSvgIconsWithWebView()
                tvStatus.setBackgroundColor(0xFFE0F2FE.toInt())
                refreshWidget()
            } else {
                tvStatus.text = "已是最新（304 未修改）"
            }
        }.onFailure {
            if (manual) {
                tvStatus.text = "同步失败：" + (it.message ?: "")
                tvStatus.setBackgroundColor(0xFFFEE2E2.toInt())
            }
        }
    }

    private fun refreshWidget() {
        val mgr = AppWidgetManager.getInstance(this)
        val comp = ComponentName(this, OnePanelWidgetProvider::class.java)
        val ids = mgr.getAppWidgetIds(comp)
        if (ids.isNotEmpty()) {
            mgr.notifyAppWidgetViewDataChanged(ids, R.id.widgetGrid)
            OnePanelWidgetProvider.updateAll(this)
        }
    }

    private fun schedulePeriodicSync() {
        val req = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(this)
            .enqueueUniquePeriodicWork("onepanel-sync", ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /**
     * 用 WebView（浏览器内核）把 SVG 图标渲染成 PNG 存磁盘，
     * 小部件之后只读磁盘，零渲染开销。
     */
    /**
     * 用 IconPipeline 渲染所有图标：
     *   位图/ICO/简单SVG → 同步解码
     *   复杂SVG        → 内联 WebView（alpha=1 + 软件图层 + 移出屏幕）
     */
    private fun renderSvgIconsWithWebView() {
        val prefs = PreferencesManager.getInstance(this)
        val snap = prefs.cachedSnapshot ?: return
        val serverUrl = prefs.currentUrl()
        val token = prefs.appToken
        val root = findViewById<android.view.ViewGroup>(android.R.id.content)
        val cacheDir = java.io.File(cacheDir, "icons").apply { mkdirs() }
        val cache = com.oneapp.widget.data.IconCache.getInstance(this)

        val items = snap.bookmarks.filter {
            com.oneapp.widget.icon.IconDownloader.resolveUrl(it.icon, it.uid, it.hasLocalIcon, serverUrl) != null
        }
        if (items.isEmpty()) return

        val failures = ArrayList<String>()
        var ok = 0
        var fail = 0
        tvIconStat.text = "正在渲染 0/" + items.size
        tvIconError.visibility = View.GONE

        scope.launch {
            for (item in items) {
                val url = com.oneapp.widget.icon.IconDownloader.resolveUrl(
                    item.icon, item.uid, item.hasLocalIcon, serverUrl
                ) ?: continue

                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val key = com.oneapp.widget.icon.IconPipeline.keyOf(url)
                        val f = java.io.File(cacheDir, key)
                        if (f.exists() && f.length() > 0) return@runCatching true
                        val bytes = com.oneapp.widget.icon.IconDownloader.downloadBytes(url, serverUrl, token)
                            ?: return@runCatching false
                        // 先试同步解码（位图/ICO/AndroidSVG）
                        val quick = com.oneapp.widget.icon.IconPipeline.decodeToBitmapSync(this@MainActivity, root, bytes)
                        if (quick != null) {
                            runCatching {
                                f.outputStream().use { quick.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                            }
                            quick.recycle()
                            true
                        } else {
                            // 复杂 SVG → WebView 兜底（必须回主线程）
                            val bmp = withContext(Dispatchers.Main) {
                                com.oneapp.widget.icon.IconPipeline.decodeWithWebView(this@MainActivity, root, bytes)
                            }
                            if (bmp != null) {
                                runCatching {
                                    f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                                }
                                bmp.recycle()
                                true
                            } else false
                        }
                    }.getOrDefault(false)
                }

                if (result) ok++ else {
                    fail++
                    failures.add(url.replace("https://", "").replace("http://", "").take(58) + " → " + item.name)
                }
                tvIconStat.text = "正在渲染 " + (ok + fail) + "/" + items.size
            }

            cache.resetStats()
            tvIconStat.text = "渲染完成：成功 " + ok + "，失败 " + fail
            if (failures.isNotEmpty()) {
                tvIconError.text = failures.joinToString("\n")
                tvIconError.visibility = View.VISIBLE
            }
            refreshWidget()
        }
    }

    /** 刷新「图标加载状态」卡片 */
    private fun updateIconStat() {
        val cache = com.oneapp.widget.data.IconCache.getInstance(this)
        val total = cache.statTotal
        val ok = cache.statOk
        val fail = cache.statFail
        tvIconStat.text = if (total == 0) {
            "点「立即同步」后自动下载"
        } else {
            "共 " + total + " 个图标：成功 " + ok + "，失败 " + fail
        }
        if (cache.lastError.isNotBlank()) {
            tvIconError.text = "最近失败：" + cache.lastError
            tvIconError.visibility = View.VISIBLE
        } else {
            tvIconError.visibility = View.GONE
        }
    }

    /** 清缓存重新下载所有图标 */
    private fun retryIcons() {
        val cache = com.oneapp.widget.data.IconCache.getInstance(this)
        cache.resetStats()
        runCatching {
            java.io.File(cacheDir, "icons").deleteRecursively()
        }
        val snap = PreferencesManager.getInstance(this).cachedSnapshot
        if (snap == null) {
            toast("还没有快照，先点「立即同步」")
            return
        }
        val prefs = PreferencesManager.getInstance(this)
        cache.onAllDone = {
            cache.onAllDone = null
            runOnUiThread {
                updateIconStat()
                refreshWidget()
            }
        }
        cache.preload(snap.bookmarks, prefs.currentUrl(), prefs.appToken)
        tvIconStat.text = "正在重新下载 " + snap.bookmarks.size + " 个图标…"
        renderSvgIconsWithWebView()
        // 轮询更新进度
        scope.launch {
            repeat(30) {
                delay(1000)
                updateIconStat()
                if (cache.statOk + cache.statFail >= cache.statTotal && cache.statTotal > 0) return@repeat
            }
        }
    }

    private fun applyColorUi(hex: String) {
        tvColorHex.text = hex
        runCatching { viewColorSwatch.setBackgroundColor(android.graphics.Color.parseColor(hex)) }
    }

    private fun showColorPicker() {
        val prefs = PreferencesManager.getInstance(this)
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        // HsvColorPickerView 内部：SV 方块边长 = 可用宽度，
        // 总高 = padding(16) + 色相条(40) + 间距(12) + 方块边长 + padding(16)
        val screenW = resources.displayMetrics.widthPixels
        val dialogMargin = (24 * density).toInt() * 2   // MaterialAlertDialog 左右留白
        val pickerW = screenW - dialogMargin - pad * 2
        // 内部 16dp margin × 2 = 32dp
        val innerMargin = (16 * density).toInt() * 2
        val svSize = pickerW - innerMargin
        val pickerHeight = innerMargin + (40 * density).toInt() + (12 * density).toInt() + svSize

        // 【关键】HsvColorPickerView 没有 onMeasure，必须给它明确的高度，
        // 否则 AlertDialog 会量成 0 高 → 一片空白
        val picker = HsvColorPickerView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL   // ← 水平居中
            }
        }
        runCatching { picker.setColor(android.graphics.Color.parseColor(prefs.cardColor)) }
            .onFailure { picker.setColor(android.graphics.Color.WHITE) }

        val box = android.widget.FrameLayout(this).apply {
            setPadding(pad, pad, pad, pad)
            // 高度交给 HsvColorPickerView.onMeasure 自己算（精确贴合内容）
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(picker)
        }

        // MaterialAlertDialog：自带圆角，内容不会溢出到直角区域
        val dlg = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("选择卡片底色")
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                val hex = String.format("#%06X", 0xFFFFFF and picker.getColor())
                prefs.cardColor = hex
                applyColorUi(hex)
                refreshWidget()
            }
            .setNegativeButton("取消", null)
            .create()

        dlg.setOnShowListener {
            // 弹窗圆角 20dp（和设置页卡片一致）
            dlg.window?.setBackgroundDrawable(
                android.graphics.drawable.GradientDrawable().apply {
                    setColor(android.graphics.Color.WHITE)
                    cornerRadius = 20 * density
                }
            )
        }
        dlg.show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}