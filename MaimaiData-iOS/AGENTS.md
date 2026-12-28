# MaimaiData-iOS 架构与开发规范

本文件只记录 iOS 平台分层、设计令牌使用铁律与防回归不变量。共享业务/算分/同步契约见 `../SHARED_SPEC.md`；字阶与组件清单以源码为准（`Theme/AppTheme.swift`、`Components/`），不在此抄表。改 UI 前必须按根 `AGENTS.md` 与 Android 对端源码逐块对照。

## 1. 分层边界

顶层仅分层、不逐文件注释：

| 目录 | 职责 |
| :--- | :--- |
| `Theme/`（`AppTheme.swift`） | 唯一设计令牌源：品牌/领域色、间距、圆角、语义字阶、页面背景 |
| `Components/` | 跨页面标准组件（卡片/按钮/徽章/表单/反馈等）；严禁在 `Views/` 手写通用组件 |
| `Bridges/`（`UIKitBridges.swift`） | 相册保存、系统分享、图片缩放、扫码等 UIKit 桥接 |
| `Models/` | 曲目/成绩/身份模型、算分与筛选纯函数、版本比较 |
| `Services/` | `DataStore`、`MaimaiAPI`、凭据存储、图片缓存、B50 渲染、引导/直连配置、诊断 |
| `Views/` | 仅页面组装与页面私有子视图 |

依赖单向：`Views/` → `Components/`、`Theme/`、`Models/`、`Services/`；`Components/` 只依赖 `Theme/`、`Models/`、`Bridges/`（及底层 `CoverImageView`），除既有 `SyncStatusBanner` 外不得耦合具体页面状态。复杂计算、排序、解析优先抽至 `Models/`/`Services/` 纯函数并补 `MaimaiDataTests/`，禁止埋入 `View` 私有方法。跨 2+ 页面复用的视觉单元必须下沉 `Components/` 对应文件。

## 2. 设计令牌与组件铁律（查阅源码，不抄表）

- **令牌唯一源**：颜色、圆角、间距、字号字重一律取自 `AppTheme.swift`（含 `Palette`/`Space`/`Radius`/`Typography`）。中性背景与容器统一使用冷灰蓝（cool-slate）色系；`Palette` 街机领域色已做深浅对比度校准，其十六进制值仍锁定，严禁在业务视图散写 `Color(hex:)`。彩色小字上深色容器用标准组件提亮或 `accentText`，保证对比度。
- **字阶**：业务视图禁用裸 `.font(.system(...))` 等字面量；已绑定语义令牌的 `Text` 不再叠加 `.fontWeight` / `.monospacedDigit`，需等宽数字直接选对应语义令牌。唯一例外：`Best50Renderer` 固定像素离屏画布。禁止为单视图在 `Typography` 堆一次性令牌。具体层级查 `AppTheme.Typography`。
- **圆角**：所有 `RoundedRectangle` 必须 `.continuous` 且取 `Radius` 语义令牌；间距优先 `Space` 阶梯，禁随意魔数（已确认光学例外见源码）。
- **液态玻璃与背景**：根容器统一 `.appPageBackground(tint:)`；玻璃只经 `Components/Feedback.swift` 的 `appGlass` 入口（全项目唯一 `.glassEffect` 调用点，iOS 26+ 原生 Liquid Glass、iOS 17/18 回退 `.ultraThinMaterial`+品牌着色），业务视图禁散写 `#available(iOS 26.0,*)`，长滚动普通卡片禁挂实时模糊（保 120fps）。
- **组件先查后写**：新增界面先查 `Components/`（`Containers/Buttons/Badges/Forms/Feedback/Checklist/RatingTierTable`）与 `Bridges/` 既有标准件（卡片组、内嵌组与通栏分割、分段控件、主/次/行内/菜单/圆形按钮、徽章与曲绘框、输入框与滑条、Toast/横幅/错误弹窗、相册/分享/缩放/预览脚手架），优先复用；禁把零散 `padding`/`opacity`/`font` 透传塞给标准件，确需变体在组件内加语义 `Style` 枚举。曲绘只能经 `CoverImageView`，见下条。
- **无障碍**：纯图标按钮与状态贴图必须提供准确中文 `accessibilityLabel`，不得以文字说明代替。

## 3. iOS 防回归不变量

1. **曲绘 CDN 与缓存隔离（禁 `AsyncImage`）**：官方源 TLS 链不完整，`URLSession` 校验失败。国服曲（`numericId > 0`）优先 `assets2.lxns.net/maimai/jacket/{baseJacketId}.png`，水鱼五位补零兜底，缓存键 `jacket_{baseJacketId}`；外服独占曲（`numericId == 0`）走 Zetaraku CloudFront，键 `jacket_remote_{stem}`，严禁与国服取模 ID 混用。曲绘只能经 `CoverImageView`，严禁系统 `AsyncImage`。
2. **搜索 IME（`isActive` 禁含 `keyword`）**：`SongFilterCriteria.isActive` 绝对不能包含 `keyword`，否则中文输入法选词清拼音瞬间触发筛选摘要反复挂载导致列表跳动。搜索历史卡由聚焦变化驱动展开/收起，页面消失时重置焦点。
3. **凭据与落雪单飞**：档案元数据 `player_identities_v3` 与分渠道密钥 `identity_sh_/lxns_/df_<uuid>` 只存 Keychain；安全存储读取失败触发 `loadFailed` 写保护锁写操作。旧后端配置为编译期 `SyncServiceConfig`（`Info.plist` ← Base/Local.xcconfig，不落盘、无 UI），遗留 `self_hosted_endpoint_v1` 槽位仅启动清理、不是现行配置存储。落雪 `refresh_token` 单次轮换，`DataStore.validLXNSAccessToken` 以 `inFlightTokenRefreshTasks` 按档案单飞、新令牌立即落盘，严禁并发刷新。添加档案须区分认证失败与认证后首拉失败（`recordSyncFailedAfterLogin`）；展示名走 `DataStore.displayPlayerName`。
4. **下拉刷新与竞态锁**：`DataStore.performSyncRecords` 用非结构化 `Task` 承载网络，防 `.refreshable` 重绘取消请求（`NSURLErrorCancelled`）；切档案异步回填受单调 `recordsEpoch` 保护，不得覆盖网络新鲜成绩。
5. **导航与缩放**：`SongDetailRoute` 目标页只在根 `RatingToolsView` 注册 `.navigationDestination`，子工具页严禁重复注册同类型；`ZoomableImageScrollView` 的 `UIImageView` 须绑定四边 `contentLayoutGuide` + 宽高 `frameLayoutGuide` 共 6 约束，支持 `1.0x–4.5x` 双指/双击缩放。
6. **渲染期零全量重算**：B35/B15 由 `DataStore.best50Summary` 缓存，仅成绩/曲库/区服变化重建，`body` 及其调用函数禁再全量排序遍历；`AppSegmentedPager` 逐帧位置放小范围引用对象，禁作页面 `@State` 否则每帧重建全页。
7. **工程与测试隔离**：增删源码/资源或改构建配置须同步 `project.yml` 与 `MaimaiData.xcodeproj/project.pbxproj`；工程固定 iPhone 竖屏（`TARGETED_DEVICE_FAMILY = 1`）、最低 iOS 17.0。`MaimaiDataApp` 以 `XCTestConfigurationFilePath` 环境变量跳过 `store.bootstrap()`，保单元测试宿主纯净、无真实网络。

## 4. 提交前自检（DoD）

- [ ] 标准组件复用/已下沉，无页面手写野生通用件；未向标准件塞零散透传参数。
- [ ] 令牌零字面量逃逸：圆角连续+语义令牌，字号走语义字阶且不叠权重/等宽，颜色走 `AppTheme`/语义色。
- [ ] 浅/深色均检查对比度；玻璃只经 `appGlass`，长列表卡片不用实时模糊。
- [ ] 纯图标与状态贴图均有中文无障碍标签。
- [ ] `project.yml` 与 `.xcodeproj` 已同步；核心逻辑有单元测试，`xcodebuild test` 零警告通过。
