# 问题：Android 桌面小部件无法可靠显示网络图标（SVG / ICO / mdi 图标代码）

需要你给一个**真机可用**的解决方案。以下是完整背景和我已经试过的所有方案（全部部分失败）。

---

## 一、目标

Android 桌面小部件（`AppWidgetProvider` + `RemoteViewsService`）显示一个书签网格。
每个书签卡片左侧有一个 **44~46dp 的图标**。

**卡片的 icon 字段有三种形态**（来自我自己的后端快照 API）：

| 类型 | 示例值 | 说明 |
|---|---|---|
| A. 本地图标 | `icon: ""` + `hasLocalIcon: true` + `uid: "abc123"` | 需要请求 `GET {server}/api/app/icon/{uid}`，返回图片二进制（PNG/JPEG/SVG/ICO 都可能），需要 `Authorization: Bearer <token>` |
| B. 直链 URL | `icon: "https://cdn.jsdelivr.net/gh/alist-org/logo@main/logo.svg"` | 用户自己填的（可能是 SVG、ICO、PNG） |
| C. 图标库代码 | `icon: "mdi:nas"` 或 `"logos:docker-icon"` | Iconify 格式，`{prefix}:{name}` |

**实测的 C 类可转成**：
```
https://api.iconify.design/mdi/nas.svg?height=96          → 200, 344 bytes, 0.9s
https://api.iconify.design/mdi/nas.png?height=96          → 404（不存在这个端点）
```

---

## 二、核心技术限制

```kotlin
// 桌面小部件的 View 是 RemoteViews，不是普通 View
val rv = RemoteViews(packageName, R.layout.widget_bookmark_item)
rv.setImageViewBitmap(R.id.widgetItemIconImg, bitmap)   // ← 只能塞 Bitmap
```

**关键限制**：

1. **`RemoteViews` 只能用 `setImageViewBitmap()` / `setImageViewResource()`**
   - 不能塞 WebView
   - 不能塞自定义 View
   - 不能塞 drawable from URL

2. **`RemoteViewsFactory.getViewAt()` 运行在 `RemoteViewsService` 里**
   - 不是 Activity
   - 有时间预算（超过约 10 秒会 ANR）
   - 不能阻塞太久

3. **`BitmapFactory` 原生支持**：PNG / JPEG / WebP / GIF / BMP
   - **不支持 SVG**
   - **不支持 ICO**（返回 null）

---

## 三、我已经试过的方案和结果

### 方案 1：直接 `BitmapFactory.decodeByteArray`

```kotlin
val bytes = download(url)
val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
```

**结果**：

- ✅ PNG / JPEG 直链正常
- ❌ SVG 返回 null
- ❌ ICO 返回 null

---

### 方案 2：`androidsvg-aar:1.4` 解析 SVG

```kotlin
implementation("com.caverock:androidsvg-aar:1.4")

val svg = SVG.getFromString(svgText)   // svgText 已把 currentColor 换成 #FFFFFF
svg.setDocumentWidth(96f)
svg.setDocumentHeight(96f)
val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
svg.renderToCanvas(Canvas(bmp))
```

**结果**：

- ✅ Iconify 的 `mdi:xxx`（简单 path）正常
- ❌ `https://cdn.jsdelivr.net/gh/alist-org/logo@main/logo.svg` 失败
- ❌ `https://docs.newapi.pro/assets/newapi.svg` 失败
- ❌ 含 mask / filter / clipPath / `<style>` 的 SVG 失败

**已经做过容错**：
```kotlin
// 去 BOM
if (text.isNotEmpty() && text[0] == '\uFEFF') text = text.substring(1)
// 去 XML 声明
text = text.replace(Regex("^\\s*<\\?xml[^>]*\\?>"), "")
// currentColor → 白色
text = text.replace("currentColor", "#FFFFFF")
// 缺 width/height 就补
if (!text.contains("width=") && text.contains("<svg")) {
    text = text.replaceFirst("<svg", "<svg width=\"96\" height=\"96\"")
}
```

**还是失败。**

---

### 方案 3：ICO 走第三方 favicon 服务

```kotlin
// 检测 ICO 文件头 00 00 01 00
if (bytes[0]==0.toByte() && bytes[1]==0.toByte() && bytes[2]==1.toByte() && bytes[3]==0.toByte()) {
    val host = Uri.parse(src).host
    val alt = "https://favicon.im/$host?larger=true"
    // 再下载 alt
}
```

**结果**：

- ❌ `favicon.im` 对某些域名会**循环重定向** → 抛
  `ProtocolException: Too many follow-up requests: 21`（OkHttp 默认上限 20 跳）
- 改成 `followRedirects(false)` + 手动最多 4 跳后
- ❌ 有些域名 4 跳还没到终点 → 放弃
- 改成 `https://www.google.com/s2/favicons?domain=$host&sz=64`
- ⚠️ 国内网络下 Google 经常不可达

---

### 方案 4：WebView 渲染（当前方案，**问题最多**）

**思路**：WebView 是 Chromium 内核，能渲染 SVG / ICO / 任意复杂图片。
在 App 前台渲染成 PNG 存磁盘，小部件只读磁盘 PNG。

**代码**（关键部分）：

```kotlin
class WebIconRenderer(private val context: Context, private val host: ViewGroup) {
    private val handler = Handler(Looper.getMainLooper())

    fun renderToFile(url: String, size: Int, onDone: (Boolean) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { renderToFile(url, size, onDone) }
            return
        }

        var wv: WebView? = null
        var holder: FrameLayout? = null
        var finished = false

        fun finish(ok: Boolean, reason: String = "") {
            if (finished) return
            finished = true
            runCatching { holder?.removeView(wv) }
            runCatching { host.removeView(holder) }
            runCatching { wv?.destroy() }
            onDone(ok)
        }

        // ① 1×1、alpha=0 的宿主，挂进 Activity 的 contentView
        holder = FrameLayout(context).apply {
            alpha = 0f
            layoutParams = ViewGroup.LayoutParams(1, 1)
        }
        host.addView(holder)

        // ② WebView 用真实尺寸
        val w = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.blockNetworkImage = false
            settings.loadsImagesAutomatically = true
            settings.allowFileAccess = false
            setBackgroundColor(0x00000000)
            layoutParams = ViewGroup.LayoutParams(size, size)
        }
        wv = w
        holder.addView(w)

        w.measure(
            View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
        )
        w.layout(0, 0, size, size)

        val html = "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
            "<style>html,body{margin:0;padding:0;background:transparent;overflow:hidden}" +
            "img{width:${size}px;height:${size}px;object-fit:contain;display:block}</style>" +
            "</head><body><img src=\"$url\"></body></html>"

        w.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, u: String?) {
                // pollImageReady: 轮询 img.complete && img.naturalWidth > 0，200ms × 15 次
                pollImageReady(view, 0) { ready ->
                    if (!ready) { finish(false, "图片未加载"); return@pollImageReady }
                    handler.postDelayed({
                        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                        runCatching { view?.draw(Canvas(bmp)) }
                        if (isBlank(bmp)) { finish(false, "绘制结果全透明"); return@postDelayed }
                        // 写磁盘
                        File(dir, keyOf(url)).outputStream().use {
                            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
                        }
                        finish(true)
                    }, 120)
                }
            }
        }

        w.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        handler.postDelayed({ finish(false, "8秒超时") }, 8000)
    }

    private fun isBlank(bmp: Bitmap): Boolean {
        var stepX = Math.max(1, bmp.width / 10)
        var stepY = Math.max(1, bmp.height / 10)
        var x = 0
        while (x < bmp.width) {
            var y = 0
            while (y < bmp.height) {
                if (Color.alpha(bmp.getPixel(x, y)) > 8) return false
                y += stepY
            }
            x += stepX
        }
        return true
    }
}
```

**结果（真机测试，12 个图标）**：

| 失败原因 | 数量 | 说明 |
|---|---|---|
| 图片未加载(naturalWidth=0) | 4 | WebView 拉不到图（疑似防盗链 / 需要 Referer） |
| 绘制结果全透明 | 3 | 图片加载了但画不出（疑似 `currentColor` 在 `<img>` 隔离文档里没颜色） |
| 8秒超时 | 2 | 慢 |
| 成功 | 3 | 只有部分成功 |

**已经做过的修正**：

1. **WebView 必须挂进视图树**（1×1 alpha=0 的 FrameLayout 加到 `findViewById(android.R.id.content)`）—— 否则 `draw()` 永远得到透明位图（这一步很关键，之前 100% 失败）
2. `onPageFinished` 后用 `evaluateJavascript` 轮询 `document.querySelector('img').complete && naturalWidth > 0`
3. 8 秒硬超时
4. 绘制后 120ms 延迟（等合成器出帧）

**仍然失败的问题**：

- **防盗链**：`loadDataWithBaseURL(null, ...)` 的 baseUrl 是 null → 没有 Referer → jsDelivr / 某些站点返回 403？
- **currentColor**：`<img src="xxx.svg">` 是隔离文档，注入的 CSS 影响不到 SVG 内部
  `<path fill="currentColor">` 在孤立文档里解析成 `canvastext`（黑色）或透明
- **1×1 宿主是否真的让 WebView 走完整绘制？** 我在 Activity 里加，理论上应该 OK，但可能因为 alpha=0 被跳过绘制？

---

## 四、明确请求

**给我一个方案，能让这个 App 在真机上把下面这些全部渲染成 96×96 的 Bitmap**：

```
1. https://cdn.jsdelivr.net/gh/alist-org/logo@main/logo.svg
2. https://docs.newapi.pro/assets/newapi.svg
3. https://api.iconify.design/mdi/nas.svg?height=96
4. https://api.iconify.design/logos/docker-icon.svg
5. {server}/api/app/icon/{uid}   （返回可能是 SVG 或 ICO，需 Bearer）
6. http://xxx/favicon.ico
```

**约束**：

- **不改后端**（App 端解决）
- 目标 `minSdk 26` / `compileSdk 36` / AGP 9.3.1 / Kotlin
- 依赖可以加（希望 < 5MB）
- 渲染可以慢（App 前台异步，5~10 秒能接受）

---

## 五、我自己想到但还没试的方向

### 方向 A：先下载字节，再内联到 HTML

不用 `<img src>`，而是：

```kotlin
val svgText = downloadAsText(url)             // 自己下载（带 UA + Referer）
val fixed = svgText.replace("currentColor", "#FFFFFF")   // 解决 currentColor
val html = "<html><body style=\"margin:0\">$fixed</body></html>"
wv.loadDataWithBaseURL(serverUrl, html, "text/html", "utf-8", null)
```

**优点**：
- 绕过防盗链（自己下载能控制头）
- 解决 `currentColor`
- 内联 SVG 不是隔离文档，CSS 能生效

**担心**：
- 内联的 SVG 可能很大（jsDelivr 那个 2676 字节，还好）
- 得判断是 SVG 还是 ICO（ICO 不能内联，得先转）

### 方向 B：用 `coil` + `coil-svg`

```kotlin
implementation("io.coil-kt:coil:2.6.0")
implementation("io.coil-kt:coil-svg:2.6.0")

val imageLoader = ImageLoader.Builder(context)
    .components { add(SvgDecoder.Factory()) }
    .build()

val request = ImageRequest.Builder(context).data(url).size(96).build()
val result = imageLoader.execute(request)   // 同步阻塞版
val bmp = (result as? SuccessResult)?.drawable?.toBitmap(96, 96)
```

**优点**：Coil 是成熟的图片加载库，`coil-svg` 用 AndroidSVG 解析，比自己写稳
**担心**：还是 `androidsvg` 内核，可能同样失败；ICO 仍不支持

### 方向 C：后端代理（用户暂时不想改后端，但如果必要可以说服）

```
GET /api/app/icon-proxy?src=<url>
→ 后端下载 → @resvg/resvg-js 转 PNG → icojs 转 ICO → 返回 image/png
```

**最可靠**，但要改后端。

---

## 六、环境信息

```
Android: minSdk 26 / targetSdk 36 / compileSdk 36
构建: AGP 9.3.1 / Gradle 9.5.0 / JDK 21
Kotlin + Retrofit 2.9.0 + OkHttp 4.12.0 + Gson
已有依赖: androidx.appcompat, com.google.android.material, androidx.work, com.caverock:androidsvg-aar:1.4
```

**请给出具体可编译的 Kotlin 代码，不要只给思路。**
