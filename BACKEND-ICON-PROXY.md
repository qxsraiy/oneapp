# 后端需求：图标代理接口

## 为什么需要

Android 桌面小部件的 `RemoteViews` **只能显示位图**（`Bitmap`），
不能像浏览器那样直接渲染 SVG / ICO。

浏览器能做到，是因为它有完整的 SVG 引擎和 ICO 解码器。
App 端已经试过：
- `androidsvg` 解析 SVG → 部分 SVG（含 mask/滤镜/复杂 path）渲染失败
- `BitmapFactory` 不支持 ICO
- 第三方 favicon 服务（favicon.im）对某些域名会循环重定向

**结论：图标解码必须放到后端做。**

## 需求

新增一个接口：

```
GET /api/app/icon-proxy?src=<url>&token=...
```

**认证**：可以用 `Authorization: Bearer <appToken>`（和 /api/app/snapshot 一致），
或者为了简单，允许 query 参数 `?token=` 也行（App 端更方便拿 ImageView 直接绑定）。

**参数**：
- `src`：原始图标 URL（会被 URL 编码）

**返回**：
- `Content-Type: image/png`
- 二进制 PNG 数据

**处理流程**：

```
1. 下载 src（8 秒超时，跟随最多 3 次重定向）
2. 根据响应判断格式：
   - SVG（text 以 <svg 开头，或 Content-Type 含 svg）
     → 用 @resvg/resvg-js 转 PNG（96×96）
   - ICO（文件头 00 00 01 00）
     → 用 icojs 取最大尺寸帧，转 PNG
   - PNG / JPEG / WebP / GIF
     → 直接透传
   - 其他（HTML 等）→ 404
3. 磁盘缓存：`${OP_DATA_DIR}/icon-cache/${md5(src)}.png`
   - 缓存 30 天
   - 命中直接返回文件
4. 返回 PNG
```

## 依赖（2 个，都不大）

```json
{
  "dependencies": {
    "@resvg/resvg-js": "^2.6.2",
    "icojs": "^0.19.0"
  }
}
```

- `@resvg/resvg-js`：Rust 编译的 SVG 渲染器，约 3MB（含各平台二进制）
- `icojs`：纯 JS 的 ICO 解析，约 200KB

## 参考实现

```js
const { Resvg } = require('@resvg/resvg-js');
const icojs = require('icojs');

app.get('/api/app/icon-proxy', authenticateApp, ah(async (req, res) => {
  const src = String(req.query.src || '');
  if (!/^https?:\/\//i.test(src)) return res.status(400).json({ error: 'bad src' });

  // ① 缓存
  const hash = crypto.createHash('md5').update(src).digest('hex');
  const cacheDir = path.join(OP_DATA_DIR, 'icon-cache');
  const cacheFile = path.join(cacheDir, hash + '.png');
  if (fs.existsSync(cacheFile)) {
    res.setHeader('Content-Type', 'image/png');
    res.setHeader('Cache-Control', 'public, max-age=2592000');
    return res.sendFile(cacheFile);
  }

  // ② 下载
  const ac = new AbortController();
  const timer = setTimeout(() => ac.abort(), 8000);
  let bytes, ct;
  try {
    const r = await fetch(src, { signal: ac.signal, redirect: 'follow',
      headers: { 'User-Agent': 'OnePanel/2.0 icon-proxy' } });
    if (!r.ok) return res.status(404).end();
    ct = r.headers.get('content-type') || '';
    bytes = Buffer.from(await r.arrayBuffer());
  } catch { return res.status(502).end(); }
  finally { clearTimeout(timer); }

  // ③ 转 PNG
  let png;
  try {
    if (/svg/i.test(ct) || bytes.slice(0, 200).toString('utf8').includes('<svg')) {
      const svg = bytes.toString('utf8');
      const resvg = new Resvg(svg, { fitTo: { mode: 'width', value: 96 } });
      png = resvg.render().asPng();
    } else if (bytes[0] === 0 && bytes[1] === 0 && bytes[2] === 1 && bytes[3] === 0) {
      // ICO
      const images = await icojs.parse(bytes, 'image/png');
      const best = images.sort((a, b) => b.width - a.width)[0];
      png = Buffer.from(best.buffer);
    } else {
      png = bytes;   // PNG/JPEG/WebP 直接透传
    }
  } catch (e) {
    return res.status(415).json({ error: 'decode failed: ' + e.message });
  }

  // ④ 写缓存
  fs.mkdirSync(cacheDir, { recursive: true });
  fs.writeFileSync(cacheFile, png);

  res.setHeader('Content-Type', 'image/png');
  res.setHeader('Cache-Control', 'public, max-age=2592000');
  res.send(png);
}));
```

## App 端会怎么用

```kotlin
// IconCache.resolveSource
item.icon.startsWith("http") || item.icon.contains(":") -> {
    val raw = if (item.icon.contains(":")) {
        val p = item.icon.split(":", limit = 2)
        "https://api.iconify.design/${p[0]}/${p[1]}.svg?height=96"
    } else item.icon
    serverUrl + "/api/app/icon-proxy?src=" + URLEncoder.encode(raw, "UTF-8")
}
```

**这样 App 只需要 `BitmapFactory.decodeByteArray`，不需要任何 SVG/ICO 解析。**

## 兼容性

- 后端没有这个接口时：App 回退到直连（现状）
- 后端上线后：App 自动走代理

**建议：这个接口能让图标问题彻底消失，且 App 侧不用再折腾。**
