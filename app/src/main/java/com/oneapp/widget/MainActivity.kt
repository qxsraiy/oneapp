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

        etServer.setText(prefs.serverUrl)
        etToken.setText(prefs.appToken)
        cbChrome.isChecked = prefs.openInChrome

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

        updateStatus()
        if (prefs.isConfigured) scope.launch { runCatching { doSync(false) } }
        schedulePeriodicSync()
    }

    private fun saveInputs() {
        prefs.serverUrl = etServer.text.toString()
        prefs.appToken = etToken.text.toString()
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

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}