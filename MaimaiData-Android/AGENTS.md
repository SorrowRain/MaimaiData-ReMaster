# MaimaiData-Android 架构与开发规范 (Agent & Developer Guide)

本文档定义 `MaimaiData-Android`（Kotlin + Jetpack Compose + Material 3）的分层职责、设计令牌、公共组件选型及核心业务不变量。所有功能与业务规则与同级目录 `../MaimaiData-iOS` 及 `../SHARED_SPEC.md` 保持 1:1 严格对齐，同时在交互细节上遵循原生 Material Design 3 极简规范。

---

## 1. 目录结构与分层边界

```text
app/src/main/java/dev/sorrowrain/maimaidata/
├── MaimaiDataApplication.kt         # Application 入口（初始化全局 DataStore 单例与 Coil ImageLoader）
├── MainActivity.kt                  # Edge-to-Edge Activity 入口 + 落雪 OAuth Deep Link onNewIntent 分发
├── theme/
│   └── AppTheme.kt                  # Material 3 主题封装、锁定街机色板 Palette、间距 Space、圆角 Radius、字阶 AppTypography
├── components/                      # 跨页面复用的标准 Compose 组件（严禁在 views/ 内重复编写野生通用组件）
│   ├── Badges.kt                    # 胶囊标签、统计砖块、难度定数徽章、分类胶囊、谱面类型角标、封面框、筛选 Chip
│   ├── Buttons.kt                   # 主/次操作按钮、行内胶囊按钮 AppInlineButton、菜单触发胶囊 AppMenuCapsule、圆形图标按钮、共用底槽与滑动选中块 AppSegmentedTrack、单行分段选择器 AppSegmentedControl
│   ├── Checklist.kt                 # 进度表顶部完成度统计头 ChecklistStatsHeader（复用 AppSegmentedTrack 承载两行彩色统计分段）、自适应网格 ChecklistSongGrid 与曲绘网格单元 ChecklistSongTile
│   ├── Containers.kt                # AppCard / AppSectionCard、共用工具图标底块 AppIconTile、内嵌分组与行、AppExternalLinkRow
│   ├── RatingTierTable.kt           # 分段达成率与单曲分 / B50 净涨分三列对照表（详情页与计算器共用）
│   ├── Feedback.kt                    # 底部弹窗标题头 AppSheetHeader、底部轻提示 ToastState / StatusToastHost、同步横幅、弹窗 AppErrorDialog / AppConfirmDialog、加载与空状态
│   └── Forms.kt                       # 标准输入框 AppTextField / AppSecureField、带可选扫码与粘贴图标按钮输入框 AppPasteField、无刻度极简离散滑条 AppSlider、带标签滑条行 AppLabeledSliderRow
├── bridges/
│   └── SystemBridges.kt             # MediaStore 保存相册、FileProvider 系统分享、外部链接打开器 ExternalLinkLauncher、双指/双击缩放图片容器 ZoomableImageBox 与全屏预览弹窗 PhotoPreviewDialog 与二维码扫码弹窗 QRScannerDialog
├── models/
│   ├── SongData.kt                  # 曲目与谱面模型、物量解析 ResolvedChart、多源封面候选地址与同曲别名融合
│   ├── DifficultyType.kt            # 谱面难度枚举及浅色/深色对比度适配色
│   ├── MaimaiConstants.kt           # 分类、等级、三区服版本常量与 PRiSM / CiRCLE 评级贴图资源映射
│   ├── RatingCalculator.kt          # 单曲算分（含外服 AP +1）、目标总分二分反推、全曲库最大物量统计
│   ├── RecordModels.kt              # 成绩记录、进度统计、筛选条件模型及旧版 ScoreProfile（升级用）
│   ├── SyncModels.kt                # v3 PlayerIdentity 多渠道绑定模型（含 B50 玩家图片名称）、同步规划 SyncPlan、国服直连 DTO、上传摘要与历史快照模型
│   ├── LXNSModels.kt                # 落雪 OAuth / 成绩 / 曲库模型与三区服通用牌子范围模型 PlateCheckScope
│   └── Extensions.kt                # 颜色提亮扩展、版本号按段数值比较 VersionString
├── services/
│   ├── DataStore.kt                 # 全局状态中心（单飞同步任务追踪、双查分器并发最优合并、已删除国服曲目解析层、三级防刷、多区服与多渠道身份管理、B50 拆表）
│   ├── SyncDiagnostics.kt           # 脱敏同步/上传异步磁盘诊断日志
│   ├── BootstrapService.kt          # 已签名引导配置、公告与功能停用开关
│   ├── DirectSyncConfigService.kt   # 已签名国服直连配置与版本缓存
│   ├── SignedEnvelopeVerifier.kt    # P-256 信封验签
│   ├── FeedbackService.kt           # 主动反馈提交与附件脱敏
│   ├── CrashReportStore.kt          # 本机崩溃摘要
│   ├── SyncServiceConfig.kt         # 编译期注入的可选自定义同步服务配置解析（BuildConfig <- local.properties，不落盘、无 UI 入口）
│   ├── MaimaiAPI.kt                 # 无状态 OkHttp 网络层（国服直连后端、落雪公共/OAuth/上传、水鱼读写/拟合定数、Zetaraku & DXRating）
│   ├── ScoreSyncEngine.kt           # 纯函数成绩合并引擎（快速/完整/双端合并、水鱼/落雪纯净国服增量写回、CN Rating 快照、v2->v3 升级）
│   ├── SyncHistoryStore.kt          # 追加写 JSONL (`history_identity_<uuid>.jsonl`) 趋势快照存储
│   ├── LXNSCatalogConverter.kt      # 落雪公共曲库/双人宴谱转换、三区服牌子规则构建与落雪成绩转换纯函数
│   ├── ZetarakuCatalogConverter.kt  # 日服/国际服曲库转换器与已打过国服删除曲解析还原层 (`resolveDeletedCNSongs`)
│   ├── AccountCredentialStore.kt    # AndroidKeyStore (AES-256-GCM) v3 多渠道身份与分槽位凭据加密存储（含 loadFailed 写保护与 1:1 升级）
│   ├── ImageLoader.kt               # Coil 3 多源降级曲绘加载组件 CoverImageView 与磁盘缓存体积管理
│   ├── Best50Renderer.kt            # Best 50 成绩图原生 Bitmap + Canvas 离屏渲染引擎
│   ├── SongFilter.kt                # 纯函数曲库多维筛选与排序（支持 playedSongIds 过滤未打过的删除曲）
│   └── PreferenceKeys.kt            # SharedPreferences 键名常量
└── views/                           # 业务页面（仅负责页面级状态连接与标准组件组装）
    ├── MainTabView.kt               # Material 3 NavigationBar 底部三栏与全局 NavigationHost
    ├── SongListView.kt              # 曲库区服标题菜单、曲目列表（隐藏行内 BPM、标注国服已删除曲）、胶囊搜索栏、最近搜索与已筛选摘要
    ├── SearchFilterSheet.kt         # ModalBottomSheet 多维筛选弹窗
    ├── SongDetailView.kt            # 曲目详情、难度切换、拟合定数、物量条、宴谱说明与三列分段算分表
    ├── CoverZoomView.kt             # 高清封面全屏缩放预览、保存相册与系统分享弹窗
    ├── RatingToolsView.kt           # Rating 与查分主页（档案卡、2×2 功能卡、B35 / B15 分区卡内双列成绩、下拉同步与 B50 图片生成预览）
    ├── RatingCalculatorView.kt      # 定数双滑块分段算分 + 目标总分反推二级页
    ├── VersionCheckView.kt          # 国服 / 国际服 / 日服统一牌子进度表（右上切换牌子、完成度栏切换难度）
    ├── LevelCheckView.kt            # 1～15 级定数分组全难度进度表
    ├── FinaleToDxView.kt            # 旧框判定换算 DX 达成率工具（保留实现，待后续重构挂载）
    ├── SettingsView.kt              # 顶部成绩档案卡 + 2 组 5 行设置页（检索与显示、数据与缓存、隐私与统计、反馈与交流、关于 Re:MaiData 二级页）
    ├── AccountManagementView.kt     # L1 成绩档案列表（单行名称/当前标识/绑定摘要 + 添加档案与切换激活档案）
    ├── IdentityDetailView.kt        # L2 成绩档案详情页（ID、B50 玩家图片名称开关、上次同步时间、SyncPlan 动态同步区、上传查分器与渠道管理）
    └── LoginSheet.kt                # L3 ModalBottomSheet 弹窗（AddIdentitySheet 新增档案、主/次分层 ChannelBindSheet 渠道绑定、FullSyncSheet 完整同步）
```

---

## 2. 核心设计规范与不变量

1. **禁止野生通用组件 & 实色收敛卡片**：凡在 2 个及以上页面复用的 UI 单元，一律沉淀在 `components/`；禁止在 `views/` 中散落手写 `Color(0xFF...)` 字面量，统一使用 `AppTheme` 与 `MaterialTheme.colorScheme`。主次按钮使用实色语义填充，去掉多余外描边。
2. **内嵌列表几何规范**：`AppInsetGroup` 采用无描边柔和实底填充并统一裁切 `Radius.inset`（`12.dp`），行间统一使用通栏 `HorizontalDivider`（禁止左侧缩进留白），选中态统一使用 `Modifier.appInsetRowHighlight` 绘制显式矩形底色。
3. **中文输入法与并发不变量**：
   - `SongFilterCriteria.isActive` 严禁包含 `keyword.isNotEmpty()`，防止中文输入法上屏瞬间筛选摘要卡片闪动。
   - 落雪 OAuth `refresh_token` 严格使用按档案 UUID 隔离的 `Mutex` 单飞刷新并立即落盘。
   - 下拉刷新网络请求运行在独立的 `SupervisorJob` 作用域中，防止界面重绘取消请求；异步加载本地成绩缓存受 `recordsEpoch` 保护。
4. **组合过程不重算全量派生数据**：B35 / B15 拆表由 `DataStore.best50Summary`（`derivedStateOf`）缓存，仅在成绩、曲库或区服变化时重算；Composable 直接读取，禁止在组合过程中对全量成绩排序或遍历。

设置页当前由顶部成绩档案卡、两组五行目录与「检索与显示」「数据与缓存」「隐私与统计」「反馈与交流」「关于 Re:MaiData」二级页组成。直连配置、引导停用开关、反馈与崩溃摘要分别由 `services/DirectSyncConfigService.kt`、`services/BootstrapService.kt`、`services/FeedbackService.kt` 与 `services/CrashReportStore.kt` 维护。

## 3. 语义字阶与页面组件约定

字阶遵循 **34sp Rating > 20sp Hero > 17sp Card Title > 15sp Row / Input > 13sp Cell > 12sp Caption / Inline Action > 11sp Badge**，所有业务视图使用 `AppTheme.AppTypography`。

| 令牌 | 定义 | 用途 |
| :--- | :--- | :--- |
| `ratingDisplay` | 34sp Bold，等宽数字 | Rating 首页总分 |
| `heroTitle` / `metricDisplay` | 20sp Bold | 核心标题与指标 |
| `cardTitle` / `sectionMetric` | 17sp SemiBold / Bold | 档案与分区标题、统计 |
| `songTitle` / `rowTitle` / `rowMetric` | 15sp SemiBold / Medium / Bold | 常规列表与行内数值 |
| `cellTitle` | 13sp SemiBold | B35 / B15 成绩格曲名 |
| `cellMetric` | 13sp Medium，等宽数字 | B35 / B15 成绩格达成率 |
| `caption` / `inlineAction` / `captionMetaBold` | 12sp Normal / SemiBold / Bold | 辅助说明与单曲 Rating |
| `badge` / `caption2Bold` | 11sp Bold | 紧凑徽章 |

- `AppIconTile` 在 `Containers.kt` 中统一工具行与首页功能卡的图标底块，功能卡尺寸为 36dp。
- `AppSectionCard` 承载 B35 / B15 分区标题及最低 / 平均副标题。卡内双列成绩格列间距 16dp、行间距 24dp，封面 56dp。三行文字的 3dp 与 5dp 间距为已确认的光学间距例外。
- `AppTopBar` 的可选 `titleMenu` 为曲库标题提供下拉箭头与原生 DropdownMenu，菜单仅含三个区服选项并勾选当前项。
- Rating 首页使用 PullToRefreshBox、AppEmptyState、PhotoPreviewDialog 与既有同步 / 图片渲染入口。设置页档案卡整卡进入成绩档案管理。
- `AppSegmentedTrack` 统一详情页 Tab、计算器模式与进度表统计分段，复用 `AppInsetGroup(padding = 2.dp)` 底槽，整条仅有一个 `Radius.tile` 圆角、1dp 阴影的滑动选中块，浅色使用 `surface`、深色使用 `raisedDark`。外部连续位置直接跟随分页偏移，内部切换使用 200ms 动画，各等宽分段提供 Tab 角色与选中语义。
- `AppSegmentedControl` 使用 `inlineAction` 单行文本和 36dp 最小高度，文字随选中位置在 `onSurfaceVariant` 与 `onSurface` 间插值。`ChecklistStatsHeader` 保留 44dp 最小高度、彩色标题与统计数值、字号缩放和无障碍进度文案，CLEAR 目标使用 `AppStatTile`。
