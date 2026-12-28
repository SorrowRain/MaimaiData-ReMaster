# MaimaiData-Android 架构与开发规范

本文件只记录 Android 平台分层、Compose/M3 规范与防回归不变量，与 iOS `AGENTS.md` 同构。共享业务/算分/同步契约见 `../SHARED_SPEC.md`；字阶与组件以源码为准（`theme/AppTheme.kt`、`components/`），不在此抄表。改 UI 前按根 `AGENTS.md` 与 iOS 对端源码逐块对照。

## 1. 分层边界

顶层仅分层、不逐文件注释：

| 目录 | 职责 |
| :--- | :--- |
| `theme/`（`AppTheme.kt`） | 唯一设计令牌源：M3 色板/锁定街机色、间距、圆角、字阶 |
| `components/` | 跨页面标准组件；严禁在 `views/` 手写野生通用组件 |
| `bridges/`（`SystemBridges.kt`） | 相册、分享、外链、图片缩放/预览、扫码桥接 |
| `models/` | 曲目/成绩/身份模型、算分纯函数、R8-safe 资源映射 |
| `services/` | `DataStore`（单飞同步/合并/三级防刷/B50 拆表）、网络、凭据存储、图片加载、B50 渲染、引导/直连配置 |
| `views/` | 仅页面状态连接与标准组件组装 |

依赖单向：`views/` → `components/`、`theme/`、`models/`、`services/`；`components/` 不得依赖页面状态。跨 2+ 页面复用的 UI 单元沉淀到 `components/`；复杂计算/排序/解析放 `models/`/`services/` 纯函数并补单元测试，禁埋入 Composable。

## 2. 设计规范（查阅源码，不抄表）

- **令牌与实色收敛**：中性背景与容器统一使用冷灰蓝（cool-slate）色系，街机领域色十六进制值仍锁定；禁在 `views/` 散写 `Color(0xFF...)`，颜色走 `AppTheme` 与 `MaterialTheme.colorScheme`；主次按钮用实色语义填充、去多余外描边。字号走 `AppTypography`，层级查 `theme/AppTheme.kt`，禁业务处裸字面量魔数。
- **内嵌列表**：`AppInsetGroup` 无描边柔和实底、统一裁切 `Radius.inset`，行间用通栏 `HorizontalDivider`（禁左缩进留白），选中态统一用 `Modifier.appInsetRowHighlight` 绘显式矩形底色，禁对行裸叠圆角背景。
- **组件先查后写**：先查 `components/`（容器/插入行、按钮与分段、徽章与曲绘、工具表格、进度表、表单含 `AppSlider`、反馈弹窗/Toast）与 `bridges/` 既有件，优先复用。`AppSegmentedTrack` 为详情/计算器/进度表共用底槽与滑动块，`AppSegmentedPager` 契约见第 3 节。
- **R8-safe 资源映射**：版本/贴图资源名到 `R.drawable` 的查找必须经编译期显式 `drawableMap`（`models/MaimaiConstants.kt`，零反射），禁反射或按名动态查资源（R8 下不安全）。
- **无障碍**：图标按钮、状态贴图与分段控件须提供内容描述/选中语义，不得只靠视觉提示。

## 3. Android 防回归不变量

1. **中文输入法**：`SongFilterCriteria.isActive` 严禁包含 `keyword.isNotEmpty()`，防 IME 上屏瞬间筛选摘要闪动（与 iOS 同理）。
2. **落雪单飞刷新**：`refresh_token` 按档案 UUID 用独立 `Mutex`（`tokenRefreshMutexes`）单飞轮换，拿到新令牌立即落盘，严禁并发刷新；规则细节见 `SHARED_SPEC.md`。
3. **下拉刷新与竞态**：同步网络跑独立 `SupervisorJob` 作用域（`storeScope`），防重组取消请求；异步本地缓存回填受 `recordsEpoch` 保护，不得覆写网络新鲜成绩。
4. **组合期零全量重算**：B35/B15 由 `DataStore.best50Summary`（`derivedStateOf`）缓存，仅成绩/曲库/区服变化重算；Composable 禁在组合过程全量排序遍历。
5. **`AppSegmentedPager` 受控契约**：提供受控（`selectedIndex`/`onSelect`，首帧落在初始页、`settledPage` 防乒乓回写）与非受控两种形态；水平边距由组件自身 `horizontalPadding` 管理，调用方外层禁再加横向 padding。
6. **凭据安全**：档案与三渠道密钥经 AndroidKeyStore AES-256-GCM 隔离存储，读取失败触发 `loadFailed` 写保护禁覆写。旧后端配置为编译期 `SyncServiceConfig`（`BuildConfig` ← `local.properties`，不落盘、无 UI），遗留端点槽位仅启动清理。

## 4. 提交前自检（DoD）

- [ ] 标准组件复用/已下沉，无野生通用件；无散写颜色/字号字面量，实色收敛合规。
- [ ] 内嵌组分割通栏、高亮走 `appInsetRowHighlight`；浅/深色对比度已查。
- [ ] 图标与状态均有无障碍描述/语义；分页分段无乒乓、边距不双加。
- [ ] 核心逻辑有单元测试，`./gradlew testDebugUnitTest assembleDebug` 零警告通过。
