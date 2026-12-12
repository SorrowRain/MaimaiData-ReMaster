# MaimaiData Re:Master 双端共享业务与接口契约 (iOS & Android Parity Spec)

本文档约束 `MaimaiData-iOS`（SwiftUI）与 `MaimaiData-Android`（Jetpack Compose）在数据源、算分公式、多区服切换、牌子规则及防刷节流上的 **100% 行为一致性**。任何一端变更以下规则时，必须双端同步更新并通过对应单元测试。

---

## 1. 数据源与三级节流策略

| 数据类别 | 接口地址 | 本地种子 / 缓存 | 自动更新周期 | 手动触发冷却 |
| :--- | :--- | :--- | :--- | :--- |
| **国服曲库与物量** | `https://maimai.lxns.net/api/v0/maimai/song/list?notes=true` | 内置 `songdata_seed.json` -> `songdata.json` | 7 天 | 10 分钟 |
| **国服歌曲别名** | `https://maimai.lxns.net/api/v0/maimai/alias/list` | 合并入 `songdata.json` | 7 天 | 10 分钟 |
| **国服官方牌子规则** | `https://maimai.lxns.net/api/v0/maimai/plate/list` | 内置 `plate_rules_seed.json` -> `plate_rules.json` | 7 天 | 10 分钟 |
| **日服/国际服曲库** | `https://dp4p6x0xfi5o9.cloudfront.net/maimai/data.json` | `zetaraku_data.json` | 7 天（首次切外服自动拉取） | 10 分钟 |
| **外服独占曲目 ID** | `https://miruku.dxrating.net/api/v1/dxdata` | `dxdata_id_map.json` | 随 Zetaraku 并发更新 | 10 分钟 |
| **水鱼拟合定数** | `https://www.diving-fish.com/api/maimaidxprober/chart_stats` | `chart_stats.json` | 5 天 | 5 分钟 |
| **曲绘 CDN 优先级** | 国服曲：`assets2.lxns.net/maimai/jacket/{baseId}.png` -> 水鱼 5 位补零兜底；外服独占曲：Zetaraku CloudFront `img/cover/{imageName}` | 内存 + 磁盘双层永久缓存 | 按需懒加载 | 手动清除缓存 |
| **客户端版本检查** | 已配置 Edge 时并发读取签名 `/v1/bootstrap` 与 GitHub Atom `https://github.com/SorrowRain/MaimaiData-ReMaster/releases.atom` | `PreferenceKeys.appUpdateCheck` | 冷启动即检 + 前台 2 小时节流（Android 全渠道；iOS TestFlight 与自签/开发渠道） | 「关于」页手动点击即时检测 |

- 节流命中提示统一为 **`当前已是最新数据`**，全量曲库与规则更新成功提示统一为 **`已更新至最新数据`**，拟合定数刷新成功提示统一为 **`拟合定数已刷新`**。
- 已配置 Edge 时，客户端并发读取签名 `bootstrap` 与 GitHub Atom，任一源成功即可继续，先按 `VersionString.compare` 比较版本号，同版本再比较整数 Build，版本号与 Build 都相同时优先 Edge（Android 使用 R2 APK 镜像）。TestFlight 优先 TestFlight 链接，自签使用 GitHub Release；App Store 渠道不显示外部下载更新。
- `latestRelease.build` 为可选正整数，与 iOS `CFBundleVersion` / Android `VERSION_CODE` 对应。缺少 Build 的历史发布按 `0` 参与比较，仍可提示更高版本号，本机 Build 同样按整数读取。双端正式发布使用统一且持续递增的 Build。
- GitHub Atom 同时识别稳定标签 `vX.Y.Z` 与构建标签 `vX.Y.Z-build.N`（`N` 为正的 32 位整数），按版本号、Build 选择最新条目。
- 更新弹窗显示 `vX.Y.Z (N)`，未知 Build 时显示 `vX.Y.Z`。弹窗身份及「忽略此更新」记录使用 `version#build`，历史无 Build 的忽略记录仍使用 `version`，带 Build 的后续更新独立提示。手动检查更新可重新显示已忽略的更新。

---

## 2. 多源玩家身份、国服直连与凭据安全

- **统一成绩档案 (`PlayerIdentity` v3)**：
  - 每个本地成绩档案拥有独立的 UUID（小写），并可同时绑定 **国服直连 (`selfHosted`)**、**落雪咖啡屋 (`lxns`)**、**水鱼查分器 (`divingFish`)** 三个渠道，共享同一份本地成绩单，支持按档案独立设置自定义名称 (`customNickname`) 与 B50 玩家图片名称 (`b50PlayerName`)。
  - **加密隔离存储与旧同步后端配置**：旧同步后端域名与密钥于编译期通过 `Local.xcconfig`（iOS `Info.plist`）/ `local.properties`（Android `BuildConfig`）注入并由 `SyncServiceConfig` 解析，界面不暴露任何服务器地址/密钥输入；启动时主动清理历史遗留的 `self_hosted_endpoint_v1` 槽位。档案元数据存入 `player_identities_v3`，各渠道密钥/令牌分别隔离存入 `identity_sh_<uuid>` / `identity_lxns_<uuid>` / `identity_df_<uuid>`（iOS Keychain / AndroidKeyStore AES-256-GCM）。读取安全存储失败时触发 `loadFailed` 写保护锁，禁止覆写档案与凭据。
  - **成绩与趋势快照隔离**：本地成绩缓存按档案 UUID 隔离为 `records_identity_<uuid>.json`（由 v2 `ScoreProfile` 1:1 无启发式升级而来），每次同步后仅在国服曲库已加载时追加纯净国服 `cnSongsById` B50 趋势快照至 `history_identity_<uuid>.jsonl`（`SyncHistoryStore`，写入前修复残缺尾行，首次完整同步标记 `isBadgeBaseline = true`）；历史遗留全局 `customNickname` 通过 `migrateLegacyB50Nickname` 自动迁移至所有未设置自定义名称的档案（无覆写）；各档案通过 `hasMixedScoreSources` 标记防止解绑或切端后丢失其它渠道成绩。
  - **严格按当前区服曲库展示与纯净国服上传过滤**：三个区服（国服/国际服/日服）均严格以当前服务器有效曲库为准，曲目列表隐藏所有 `isDisabled == true` 曲目，B50 与排序列表自动过滤屏蔽不在当前区服曲库中的删除曲或跨服曲目（不再展示删除曲占位或曲库不匹配警告）；绑定查分器写入云端前仍严格 Fail-Closed 校验 `cnSongsById` 非空且单曲可上传（水鱼写回需先成功拉取 `music_data` 曲名映射；排除 `0%`、已删除曲与 `isDisabled` 谱面），并在 `WritebackSummary` 中统计跳过条数。
  - **玩家头像 (`iconId`)**：`SelfHostedBinding.iconId`（国服绑定/完整同步返回的 `profile.iconId`）与 `LXNSBinding.iconId`（落雪 `player.icon.id`）均为可选正整数，旧 `player_identities_v3` JSON 缺失该字段可正常解码；快速同步（不返回图标）与同步结果无有效图标时保留既有值。`PlayerIdentity.resolvedIconId` 按国服直连优先于落雪解析。设置页档案卡以 `48×48`、`12pt/12dp` 连续圆角方块展示真头像 `https://assets2.lxns.net/maimai/icon/{iconId}.png`，与曲绘共用内存/磁盘缓存但键隔离为 `player_icon_{iconId}`；无档案、无图标或加载失败时回退为显示名首字（ASCII 转大写）或人形图标。
- **同步模式、多端并发合并与管理层级**：
  1. **统一同步调度 (`SyncPlan` / `pullMergedProbers`)**：
     - 已绑定国服直连时，「同步成绩」默认执行国服直连 **快速同步**；仅绑定双查分器且未绑定国服直连时，并发拉取落雪与水鱼成绩并执行本地最优合并 (`PULL_MERGED`)，单一渠道失败仍保留另一端成功结果。
     - **绑定保护与诊断日志**：已绑定国服直连状态下绑定或刷新查分器时禁止覆写国服本地权威成绩；同步与写回过程关键事件与脱敏摘要统一记录至 `SyncDiagnostics`（可在设置页复制导出）。
  2. **国服直连 (`selfHosted`)**：
     - 绑定和完整同步的玩家二维码支持相机本地扫码或粘贴文本，扫码填入输入框后由用户手动提交。相机画面不保存、不上传。
     - 首次绑定默认开启 **完整同步 (`full`)**；后续在档案详情页 (`IdentityDetailView`) 显式区分 **快速同步** 与 **完整同步**。
     - **快速同步 (`quick`)**：配置 Edge 时使用已绑定的 `externalUserId` 直读游戏端公开对手成绩（旧档案无需重新绑定）；未配置 Edge 时沿用旧后端 `syncToken`。由 `ScoreSyncEngine.mergeQuickSync` 与本地已有成绩合并，保留较高达成率、DX 分数与本地已有 FC/FS 徽章（若 `achievements >= 101.0000%` 自动提升为 `app`）。
     - **完整同步 (`full`)**：客户端将有效二维码发送至上游鉴权接口换取一次性凭据，确认 UID 与当前档案一致后登录上游游戏接口并获取成绩；使用同一个会话终端配置完成会话，登录成功或结果不明确时独立尝试退出。完整成绩覆盖本地状态（含权威 FC/FS）；不因配置更新重试二维码流程。未配置 Edge 时沿用旧后端。
     - Edge 的 `cn_direct` 停用标记阻止新的直连同步。解绑或删除档案仅对旧后端令牌发出解绑请求，不发送 `direct:` 本地标识。
     - **未知新曲兜底**：同步结果含本地未知 `songId` 时，触发带 **12 小时冷却**的国服曲库刷新与删除曲解析并重投射当前激活成绩。
  3. **落雪咖啡屋 (`lxns`)**：
     - 主认证方式为 **OAuth 2.0 + PKCE (S256)**（使用编译期配置的 OAuth 客户端标识与 `maimaidata://oauth/lxns` 回调，Scopes = `read_player write_player openid profile`），二级入口提供 **个人 API 密钥**（`X-User-Token`）；`refresh_token` 严格执行**按档案 ID 单飞互斥轮换**并立即持久化；若仅授予只读 Scope 则禁止上传并提示重授。
     - **增量上传**：`POST /api/v0/user/maimai/player/scores`，支持宴谱 `id >= 100000` (`type = "utage"`, `level_index = 0`，Buddy 1P/2P 归并去重)、仅上传严格优于云端的记录且绝不降级云端徽章，跳过 `0%` 及国服删除曲。
  4. **水鱼查分器 (`divingFish`)**：
     - 主认证方式为 **账号密码登录**（`POST /api/maimaidxprober/login` 提取 `jwt_token` Cookie，拉取 `/player/records`），二级入口提供 **成绩导入密钥**（请求头 `Import-Token`）；上传调用 `POST /api/maimaidxprober/player/update_records`（自动过滤宴谱、`0%` 及国服删除曲，`400` 数据错误不重试登录，仅 `401/403` 尝试重登）。
- **宴谱规范索引与区服投射**：宴谱记录统一使用 `levelIndex = 10`（单人/1P）与 `11`（Buddy 2P）、`type = "utage"`、`computedRating = 0`；展示曲目、定数与算分规则仍由外层游戏区服（国服 `cn` / 国际服 `intl` / 日服 `jp`）实时投射决定，切服查曲不污染本地国服成绩归属。

---

## 3. 多区服算分与牌子规则

谱面类型角标随当前曲库区服切换：国服使用 `ic_deluxe_cn` 和 `ic_standard_cn`；日服和国际服保留 `ic_deluxe` 和 `ic_standard`。

1. **B15 与 AP 加分**：
   - 国服（`cn`）：`isNew == true`（现行大版本），无 AP 额外加分。
   - 日服（`jp`）：`MAGiCAL` + `CiRCLE PLUS` 两代半版本计入 B15，`AP / AP+` 单曲 Rating 额外 `+1`。
   - 国际服（`intl`）：`CiRCLE PLUS` + `CiRCLE`（及未来 `MAGiCAL`）计入 B15，`AP / AP+` 单曲 Rating 额外 `+1`。
   - 只要存在激活成绩档案（`isLoggedIn`），三个区服下的歌曲详情页「分段 Rating 对照」均完整展示三列（`达成率 / 等级`、`单曲分`、`B50 可加`）。
2. **三区服牌子进度表**：
   - **国服官方规则解析**：读取 `plate_rules.json`（由 `/api/v0/maimai/plate/list` 的 `required` 提取）+ 当代在稼动版本预览。解析 `required` 时严格按 `req.difficulties` 归类（`{4}` 归入 `Re:MASTER`，`⊆ {0,1,2,3}` 归入 `Basic..Master`，兼容任意配列顺序），并在旧缓存含 `"舞 / 覇者 · 旧框全曲"` 时规范化为独立牌子。
   - **`舞` 与 `覇者` 拆分**：三区服均将旧框全曲拆分为 **「`舞 · 旧框全曲`」（SSS / FC / AP / FSD 目标，含旧框 `Re:MASTER`）** 与 **「`覇者 · 旧框全曲`」（Clear 目标，达成条件为 `achievements >= 80.0%`，同样覆盖 `Basic..Master` + 旧框 `Re:MASTER`）**；历史偏好下标按非 `覇者` 顺序无损迁移至持久化 `scope.id`。`真 · maimai ~ PLUS` 无「将」牌，`hasJiangBadge = false` 时底部注明 `真代无「将」牌，SSS 仅作统计`。
   - **日服与国际服范围**：完整支持旧框 `真`（排除 `70` `ジングルベル`）、`超`～`紫`、`菫`（排除 `853` `前前前世`）、`白`～`輝`、`舞`、`覇者`（排除 `前前前世`，且仅开放旧框时代 65 首 `Re:MASTER` = 国服 59 首 `∪ [146, 668, 731, 792, 826, 827]`），以及 DX 时代每半代一牌（`熊`、`華`、`爽`、`煌`、`宙`、`星`、`祭`、`祝`、`双`、`宴`、`鏡`、`彩`、`丸`、`廻`）与当代新作预览。
   - **单难度统计、难度下拉与三态谱面编码**：完成度统计卡片在「仅看未达成」旁保留难度切换下拉（默认 `MAS`，需白谱的牌子包含 `Re:MAS`），顶部首数与 四段统计切换按当前选定难度的谱面数统计；单曲方块按「未游玩全亮无遮罩 -> 已游玩未达成 34% 暗罩（仅 SSS/CLEAR 模式叠 `52×24` 评级图，FC/AP/FSD 模式不画评级图与低阶标）-> 已达成 60% 暗罩 + 对应徽标（`52×24` / `32×32`）+ 右下角绿色完成对勾」编码，`Re:MASTER` 使用外紫 + 内淡紫白双层 3pt/3dp 边框以与 `Master` 明确区分。
3. **三区服曲库默认排序**：国服（LXNS 谱面级 `release_date` 回退歌曲 `release_date`）与日服/国际服（Zetaraku `releaseDate`，跨版本新增 DX 谱或国际服版本覆盖回退对应版本首日）统一按 **上线日期 (`YYYY-MM-DD`) 倒序** 排列，同日按 `defaultSortKey` / `numericId` 倒序稳定兜底；老版本本地国服缓存缺失 `release_date` 时启动自动触发一次增量同步回填。


### Rating 首页与曲库区服入口

- Rating 首页按公告、档案卡、功能卡、旧版本 B35 分区卡、现行版本 B15 分区卡排列。仅展示 `best50Summary` 中的 Best 成绩（该拆表仅在成绩、曲库或区服变化时重算），分区副标题通过双端同名纯函数 `bestRatingStatistics` 按 `computedRating` 计算最低值与一位小数平均值。
- 档案卡展示名称、上次同步时间、总 Rating 及 B35/B15 合计。两分区都没有成绩时三项数字显示「—」，外服在总分上方展示「按日服规则换算」或「按国际服规则换算」。
- 功能卡内按 2×2 排列「生成 B50」「牌子进度」「等级进度」「Ra 计算器」。生成动作使用既有 Best50Renderer 与全屏预览流程，无成绩时仍可点击并展示既有失败提示。
- 同步按钮、下拉刷新及已绑定档案无本地成绩时的自动刷新共用首页同步函数，取消与同步进行中静默处理。无档案展示添加引导卡，无成绩展示「暂无成绩数据」「下拉刷新获取最新成绩」。
- 设置页档案卡始终进入成绩档案管理，未添加时显示添加提示。曲库导航标题为 `shortName + 曲库`，标题菜单仅含三个 `displayName` 区服选项及当前项勾选，通过 `switchServerRegion` 切换。


## 4. Edge Bootstrap、应用公告、零 ID 活跃统计与直连配置

- 编译期注入 `EDGE_SERVICE_BASE_URL` 与 `EDGE_PUBLIC_KEY_K1/K2`，仅允许 HTTPS 或本机 HTTP，且至少配置一把公钥；未配置时 Edge 请求静默跳过。
- `/v1/bootstrap` 总超时 8 秒，缓存有效期 6 小时（负时间差视为过期），原始签名信封原子落盘至 `bootstrap_envelope_v1.json`。每次读盘重新验证 `bootstrap` audience、P-256 签名及历史最高 `configVersion`，拒绝回退。仅在磁盘存在已验证缓存时携带 ETag，304 更新检查时间并复用该缓存，错误静默回退。
- 公告按 global / sync 位置、平台、安装渠道、版本范围和时间窗口筛选，强制可解析 `expiresAt`，有效期截断至 `(startsAt ?? issuedAt) + 30 天`（二者均缺失时忽略该公告）。按优先级降序、ID 升序每个位置展示一条，以 `id:revision` 记录关闭且剪除失效键。正文使用最多 500 字的纯文本，只接受 HTTPS 操作链接，App Store 渠道屏蔽 APK / GitHub Releases 下载链接。
- 匿名统计默认开启，可通过持久化 `enableAnonymousTelemetry` 关闭。启用时仅发送 `X-App-Platform`、`X-App-Version`、`X-OS-Major` 和非空 `X-Active`，不创建用户或设备标识。按 UTC 日、ISO 周、月边界，仅将发生变化的 `d,w,m` 以逗号连接；成功处理 HTTP 200 / 304 后才保存各边界标记。

### Stage 2：隐私、反馈与轻量崩溃摘要

- 设置页顶部采用成绩档案卡，下面为「偏好与数据」「支持与关于」两组五行结构，二级页包含「隐私与统计」「反馈与交流」「数据与缓存」和「关于 Re:MaiData」。匿名统计可在「隐私与统计」中通过 `enableAnonymousTelemetry` 持久化开关关闭。
- 反馈请求使用 `POST /v1/feedback`，类别为 `sync` / `bug` / `suggestion` / `other`，消息必填且不超过 4000 字，联系方式不超过 200 字，序列化 UTF-8 请求体不超过 131072 字节。可选日志与崩溃摘要逐行脱敏，上传日志最多 65536 字符。
- 反馈客户端使用 12 秒超时和本地 60 秒提交冷却。负时钟偏移视为冷却已过期，仅在 HTTP 201 成功后写入 `feedbackLastSubmittedAt`，成功响应保存 `receiptId`。
- iOS 通过 MetricKit 接收崩溃诊断并写入 `last_crash_summary.txt`。Android 同步写入未捕获异常摘要，并在 API 30 及以上合并最近异常进程退出原因。两端摘要均限制为 16 KB，并在上传前再次脱敏。

### Stage 3：国服直连协议热更新

- 仅在绑定、快速或完整同步时从 `GET /v1/config/s1.json` 加载（总超时 12 秒），不在冷启动读取或请求。使用 `config` audience 验证 P-256 签名和最高已接受 `configVersion`，并检查 `minAppVersion`。原始签名信封原子保存至 `direct_sync_config_envelope_v1.json`，每次读盘重新验证。
- 正常检查周期为 24 小时（负时差视为过期）；仅随已验证的磁盘信封携带 ETag，304 更新时间。拉取失败可复用已验证且兼容的配置。快速同步遇到游戏端解密失败或 HTTP 4xx/5xx 时，单飞强制刷新（持久化 10 分钟冷却，负时差视为过期），仅在获得更高版本时重试一次。绑定与完整同步遇到可刷新配置错误时刷新配置，若版本严格更新则提示重新获取二维码。国服直连前使用 15 分钟短 TTL 检查引导配置与即时停用开关。
- 直连请求使用系统网络安全校验与可选的自定义 CA 信任链，并支持通过已签名配置按需覆盖可选协议参数。共享协议测试向量使用测试密钥与占位地址，签名确保完整性与真实性，不提供保密性；配置不包含玩家信息，不将玩家数据、二维码、凭据或成绩发送到 Edge。
