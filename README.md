# OneApp · OnePanel 桌面小部件

> OnePanel 的 Android 桌面小部件。把书签直接渲染到手机桌面，**不用开浏览器、不用登录**，滑到那一页点一下就直达。

---

## 为什么不用登录

OnePanel 后端提供了一套专门给 App 用的只读 API：

```
GET  /api/app/ping          联通性测试（无需鉴权）
GET  /api/app/snapshot      全量快照（ETag/304 增量，最省流量）
GET  /api/app/bookmarks     只读书签（最小请求）
GET  /api/app/icon/{uid}    本地图标二进制（快照里超 2KB 的 data: 会被剥离）
GET  /api/app/nodes         节点列表（带在线状态，可测速选最快）
POST /api/app/token         用管理员 Cookie 换长期 token
```

认证方式：`Authorization: Bearer <token>`
Token 在面板 **设置 → API 接口 → 生成 App Token** 拿到（30 天有效，可撤销）。

---

## 快照数据结构

```json
{
  "version": 42,
  "updatedAt": "2026-12-04 12:00:00",
  "bookmarks": [
    {
      "id": 1,
      "uid": "abc123",
      "name": "NAS",
      "group": "服务器",
      "icon": "mdi:nas",
      "hasLocalIcon": false,
      "desc": "群晖",
      "url": "https://nas.local",
      "openMethod": "new_tab",
      "urls": [{ "label": "主地址", "url": "https://nas.local" }],
      "isPinned": false,
      "gridY": null,
      "gridX": null,
      "order": 0
    }
  ],
  "nodes": [
    { "nodeId": "...", "name": "美西", "urls": ["https://onemg.xtay.cn"], "role": "self", "status": "active" }
  ],
  "groups": ["书签", "服务器"],
  "themeAccent": "#3b82f6",
  "selfNodeId": "..."
}
```

**icon 字段三种形态**：
- `mdi:nas` —— 图标库代码（客户端用内置 MDI 子集或在线 Iconify 渲染）
- `https://...` —— 网络直链
- `""` + `hasLocalIcon: true` —— 本地大图，需再请求 `/api/app/icon/{uid}`

---

## 功能（对齐 SunPanelWidget）

- **全屏小部件**：GridView 展示所有书签，列数自适应
- **分组**：按 `groups` 顺序分组显示，组头可折叠（可选）
- **图标缓存**：内存 → 磁盘 → 网络三级
- **一键跳转**：点击直接打开浏览器（可选强制 Chrome）
- **定时刷新**：WorkManager 每小时同步一次快照（304 时不耗流量）
- **手动刷新**：App 里点一下立即同步
- **断网兜底**：用本地缓存快照渲染

---

## 开发环境

| 工具 | 版本 |
|---|---|
| Android Studio | Ladybug 2024.2+ |
| JDK | 17+ |
| Gradle | 8.14.5（wrapper） |
| AGP | 9.3.1 |
| compileSdk / targetSdk | 36 |
| minSdk | 26 (Android 8.0) |

---

## 项目结构

```
oneapp/
├── app/
│   ├── build.gradle.kts
│   └── src/main/
│       ├── java/com/oneapp/widget/
│       │   ├── MainActivity.kt              # 设置页：服务器地址 + Token + 刷新
│       │   ├── OnePanelApp.kt               # Application 入口
│       │   ├── OnePanelWidgetProvider.kt    # 小部件 Provider
│       │   ├── OnePanelRemoteViewsService.kt # RemoteViewsService + Factory
│       │   ├── api/OnePanelApi.kt           # Retrofit 接口 + 客户端工厂
│       │   └── data/
│       │       ├── Models.kt                # 快照数据结构
│       │       ├── PreferencesManager.kt    # 本地配置 + 快照缓存
│       │       └── IconCache.kt             # 图标三级缓存
│       └── res/
│           ├── layout/                      # activity_settings / widget_layout / widget_item
│           ├── drawable/                    # 背景、图标
│           ├── values/                      # colors / strings / themes
│           └── xml/                         # onepanel_widget_info
├── build.gradle.kts
├── settings.gradle.kts
└── gradle.properties
```

---

## 构建

```bash
./gradlew assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`

---

## 与 OnePanel 的关系

**只需要后端已有的 API，不需要改后端**。

如果要用 `/api/app/icon/{uid}`，需要满足：
- 保险库已解锁（服务端返回 423 表示锁定）
- 卡片图标是 `data:` 且长度 > 2KB

**其余接口全部不受保险库影响**，App 可以随时拉快照。

---

## License

MIT
