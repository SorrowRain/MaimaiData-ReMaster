# MaimaiData Re:Master 双端共享业务与接口契约

本文档只约束双端必须一致的数据源、算分、同步与安全硬契约；页面排版、坐标与组件实现以源码为准。任一端变更须双端同步并通过对应单元测试。

## 1. 数据源与节流

| 数据类别 | 接口地址 | 本地种子 / 缓存 | 自动更新 | 手动冷却 |
| :--- | :--- | :--- | :--- | :--- |
| 国服曲库与物量 | `https://maimai.lxns.net/api/v0/maimai/song/list?notes=true` | 内置 `songdata_seed.json` -> `songdata.json` | 7 天 | 10 分钟 |
| 国服歌曲别名 | `https://maimai.lxns.net/api/v0/maimai/alias/list` | 合并入 `songdata.json` | 7 天 | 10 分钟 |
| 国服官方牌子规则 | `https://maimai.lxns.net/api/v0/maimai/plate/list` | 内置 `plate_rules_seed.json` -> `plate_rules.json` | 7 天 | 10 分钟 |
| 国服 2027 定数兜底 | 内置 `cn_2027_ds_fallback.json`（CiRCLE PLUS 生效定数经 DXRating 交叉校验） | 随包预留 | 随包更新 | 落雪曲库达 26000 后自动停用、改以落雪为准 |
| 日服/国际服曲库 | `https://dp4p6x0xfi5o9.cloudfront.net/maimai/data.json` | `zetaraku_data.json` | 7 天（首次切外服自动拉取） | 10 分钟 |
| 外服独占曲目 ID | `https://miruku.dxrating.net/api/v1/dxdata` | `dxdata_id_map.json` | 随 Zetaraku 并发更新 | 10 分钟 |
| 水鱼拟合定数 | `https://www.diving-fish.com/api/maimaidxprober/chart_stats` | `chart_stats.json` | 5 天 | 5 分钟 |
| 曲绘 CDN 优先级 | 国服曲：`assets2.lxns.net/maimai/jacket/{baseId}.png` -> 水鱼 5 位补零兜底；外服独占曲：Zetaraku CloudFront `img/cover/{imageName}` | 内存 + 磁盘双层永久缓存 | 按需懒加载 | 手动清除缓存 |
| 客户端版本检查 | 已配置 Edge 时并发读取签名 `/v1/bootstrap` 与 GitHub Atom `https://github.com/SorrowRain/MaimaiData-ReMaster/releases.atom` | `PreferenceKeys.appUpdateCheck` | 冷启动即检 + 前台 2 小时节流（Android 全渠道；iOS TestFlight 与自签/开发渠道） | 「设置与数据」手动点击即时检测 |

- 统一 Toast：节流命中 **`当前已是最新数据`**；全量曲库与规则更新成功 **`已更新至最新数据`**；拟合定数刷新成功 **`拟合定数已刷新`**。
- **缓存有效性与刷新**。国服曲库、合入曲库的别名、牌子规则、外服曲库与拟合统计独立计时，仅在该数据集校验并写盘成功后更新。国服种子首次安装缓存成功后沿用表中静默期。缓存缺失、损坏或为空时清除相应时间戳，回退种子后仍可自动刷新。先发布内存数据，磁盘满时保留可用种子并记录脱敏错误。更新拒绝空数据，原数据至少 100 条时拒绝不足原数量一半的新数据，曲库按转换后条数计算。国服按每 500 个版本号分代，服务端版本表和转换后曲目都不能回退到本地曲库的上一代。主曲库、别名和牌子分别判断成功状态，补充数据可单独重试。
- **曲库失败提示**。首次拉取外服曲库失败时提示稍后重试。自动拉取或手动重试只有在当前区服已加载至少一首可用歌曲且该区曲库拉取失败时才提示正在使用本地缓存。其他区服的歌曲、空结果和仅补充数据失败均不满足此条件。
- **曲绘**。视图取消后不得回填旧图或旧背景。Android 同曲同尺寸可共用内存缓存，磁盘缓存须区分候选 URL，首源解码失败后继续尝试下一源。
- **版本检查**。手动检查时须区分在线结果与本地回退。Edge 验签成功的 200、结合已验签本地信封的 304 或有效 GitHub Atom 响应可确认本次检查。两源均不可用时，旧缓存不能证明当前已是最新版本，也不刷新成功检查时间。若缓存或本次进程曾确认有可用更新，仍可展示该更新，否则提示检查失败。Android 优先采用验签通过且链接可用的 Edge 发布，未签名 Atom 的更高版本或 Build 不能覆盖它。直链可选的 `androidSha256` 仅接受 64 位十六进制，随对应 APK 链接传递，格式错误则禁用该直链。iOS 仍在两源之间先比版本再比 Build，全等时优先 Edge。`latestRelease.build` 为可选正整数，对应 `CFBundleVersion` / `VERSION_CODE`（缺失按 0），正式发布统一递增。GitHub Atom 同时识别 `vX.Y.Z` 与 `vX.Y.Z-build.N`。弹窗展示 `vX.Y.Z (N)`，忽略键为 `version#build`（无 Build 时用 `version`），关闭弹窗不清除本次进程已发现的版本，仍可从「应用更新」查看；忽略只停止该版本的自动提醒。App Store 渠道不展示外部更新。

- **国服随包基线**。2026-12-31 根据落雪当期曲库、别名和姓名框规则生成两端相同的 26000 种子。使用未叠加修正的上一代曲库生成 `old_ds`，保留原有成绩与历史。临时版本分组转为正式牌子时，优先恢复精确的分组 ID。若旧的 `current_<版本名>` 不在列表中，按国服版本资源匹配正式组，匹配不到才回到首组。

## 2. 多源玩家身份、国服直连与凭据安全

- **身份 v3（`PlayerIdentity`）**：每档案独立小写 UUID，可同时绑定直连（`selfHosted`）、落雪（`lxns`）、水鱼（`divingFish`），三个来源共用档案内的一份本地成绩，按档案分别存入 `ScoreArchives/<uuid>.sqlite`。元数据存 `player_identities_v3`，三渠道密钥隔离存 `identity_sh_/lxns_/df_<uuid>` 至 Keychain / AndroidKeyStore（AES-256-GCM）；读取失败触发 `loadFailed` 写保护、禁止覆写。旧后端配置编译期注入（`Local.xcconfig`/`Info.plist`、`local.properties`/`BuildConfig`，经 `SyncServiceConfig`），界面无输入框，启动清理遗留槽位 `self_hosted_endpoint_v1`。
- **档案与密钥写保护**。任一档案解码失败或 UUID 重复时允许读取有效条目，禁止把部分结果覆写回档案列表。渠道密钥区分命中、确实不存在和读取失败，失败时保护写入，前台恢复后重试。用户确认重置后清除该存储范围内的所有凭据槽位。绑定与重绑先保存带账号标识的密钥，再保存元数据，失败时还原原密钥。Android 原子写入并同步文件，AES-GCM 用槽名作 AAD，旧格式仍可解密，下次保存自动升级。旧版未含账号标识的密钥跟随已有绑定，带标识的密钥必须匹配。
- **同步与删除**。Store 托管同步，离开视图或取消下拉刷新不会中断正在进行的同步。删档与解绑先使该档所有渠道的写入许可失效，取消并等待相关任务退出，先持久化解除绑定的元数据，再删除密钥。延迟返回的凭据、成绩、历史与授权回调均须核对档案和绑定代际。成绩保存成功后才更新 `lastSyncedAt`。
- **单库迁移**。iOS 使用 GRDB 7.12.1，Android 使用 AndroidX SQLite Framework 2.6.2，JVM 测试用 SQLite JDBC。两端使用同一版 SQLite 表结构和系统 SQLite。启动逐档准备，切换、读取、写入和回传也检查。旧成绩 JSON、备份和历史 JSONL 仅在迁移时读取。先在同目录临时库中事务导入，校验归属、行数、基线、成绩回读和完整性，再原子改名。独立的 `.ready` 标记只含档案与库的随机标识，便于区分新档与丢失的库。校验成功后清理旧文件，失败留待重试。切换后禁止双写或从旧文件回退。
- **迁移异常**。导入前检查旧档案 UUID 合法及唯一性。完整主文件优先，局部损坏时只用后备数据补缺，差异行保留在 `legacy_variants`。旧用户名文件须有可靠归属才能导入或删除。整份旧成绩无法恢复时保留原件、拒绝快速合并，允许用非空完整同步恢复。历史坏行逐条计数，发现属于另一档案的记录则终止迁移。已完成迁移的库丢失、损坏、归属异常或版本超前时停止访问。删除与重置通过独立标记恢复未完成的清理。
- **防止误覆盖**。水鱼 2xx 必须有 records 数组。落雪 404 提示没有玩家数据，缺失或空值 data 为协议错误。非合并拉取返回空列表不得清空已有非空成绩。国服校验返回身份、分页游标、明细数组、声明条数与重复谱面，失败不替换旧成绩。凭据已保存而首次成绩同步失败时明确提示已绑定，允许稍后重试同步。
- **统一成绩和来源事实**。每次成功同步按操作 UUID 幂等提交，`batches`、`display_scores`、`observations`、`chart_versions`、`profile_versions`、`profile_fields` 和 `scopes` 同事务更新。各渠道合并前收集本次实际读取的来源、绑定编号与代际、观测时间、解析版本、覆盖情况和谱面顺序。旧缓存仅作为本地合并基线。展示和查分器回传使用统一成绩，映射和比较沿用各平台规则，不把归档字段或其他平台的账号资料一起上传。
- **可追溯的变化**。统一成绩按谱面和生效批次区间保存。来源按版本保存变化，数值下降和仅游玩次数变化也保留。国服完整同步在过滤未游玩谱面前收集次数和原始状态，快速同步未返回的次数不能当作 0，不跨来源累加。只记录同步时观测到的累计值，不能反推每局时间和成绩。玩家资料与游戏内设置按字段、类型和版本入库，保留缺失、显式空值、零、空列表与槽位下标的区别。国服字段白名单见 [player_fields_v1.json](shared_archive/player_fields_v1.json)。二维码、令牌、账号标识、支付和地点信息不进入来源历史。
- **档案同步历史**。迁入所有有效历史，保留同时间戳的不同记录。最近查询最多返回 100 条已计算摘要，基线检查覆盖全库。国服曲库缺失时先提交事实，曲库就绪后使用当批成绩补算，记录曲库修订和规则版本。B50 页面与历史共用筛选和排序。解绑保留成绩和历史，同渠道换绑其他玩家须另开档案。删除档案清理该档成绩、来源历史与关联凭据。
- **设备与备份边界**。收藏、推分置顶和排除、搜索历史、区服等属于本机设置。档案与密钥分开存储，成绩库排除系统自动备份。本版无云备份、恢复或跨设备同步入口。后续备份分别处理玩家档案与应用偏好，凭据和本地绑定校验材料不随档案导出。
- **统一调度（`SyncPlan`）**：已绑直连默认快速同步；仅绑双查分器时并发合并（`PULL_MERGED`），单端失败保留另一端且不得覆写直连权威成绩。展示以当前曲库为准，隐藏 `isDisabled` 并过滤跨服/删除曲。
- **成绩同步状态**：同步失败只在内存记录对应档案；开始或成功同步、切档或删除对应档案时清除。取消和 `SYNC_IN_PROGRESS` 不记为失败；切档前发起的请求不恢复旧提示。Rating 自动同步失败仅显示状态行，手动同步仍可展示错误。
- **国服玩家码**：相机扫码、相册选图或粘贴后手动提交。取消选图或关闭相机保留输入。收到新扫码结果或选中图片即清除旧码，读取、识别或校验失败时提示原因。多码优先使用有效玩家码，无有效码时保留过期提示。识别时检查格式和 600 秒有效期，未来时间戳的容差与粘贴一致，提交时按已验签配置 `qrClockSkewSec` 校验。画面不保存、不上传。
- **国服直连**：首绑默认完整（`full`），后续分快速（`quick`）/完整。快速：Edge 用 `externalUserId` 直读公开对手成绩（旧档案免重绑），否则旧后端 `syncToken`；`mergeQuickSync` 保留较高达成率/DX 分与本地 FC/FS（`>=101%` 升 `app`）。完整：二维码换一次性凭据、核对 UID 登录取成绩、成功或不明时独立退出，覆盖本地（含 FC/FS），配置更新不重试二维码；无 Edge 沿用旧后端。Edge `cn_direct` 停用标记阻止新直连同步；解绑/删档仅对旧后端令牌解绑，不发 `direct:` 本地标识。同步含未知 `songId` 时触发 **12 小时冷却**的国服曲库刷新与删除曲解析并重投射。
- **落雪（OAuth PKCE + 单飞轮换 + Fail-Closed 写回）**：OAuth 2.0 + PKCE S256（编译期客户端标识、回调 `maimaidata://oauth/lxns`、Scopes `read_player write_player openid profile`），二级入口个人密钥 `X-User-Token`；`refresh_token` 按档案单飞互斥轮换并立即落盘，刷新失败或仅只读 Scope 时 Fail-Closed 禁止上传/写回。上传 `POST /api/v0/user/maimai/player/scores`：宴谱 `id>=100000`（`type="utage"`、Buddy 归并），仅优于云端才上传、不降徽章，跳过 `0%`/删除曲。
- **水鱼写回**：账号密码登录取 `jwt_token` Cookie 拉成绩，二级入口 `Import-Token`；上传 `POST /api/maimaidxprober/player/update_records`，过滤宴谱/`0%`/国服删除曲，写入前 Fail-Closed 校验 `cnSongsById` 非空且单曲可映射（排除 `isDisabled`），跳过数计入 `WritebackSummary`；`400` 不重登，仅 `401/403` 尝试重登。
- **查分器鉴权与写回**。鉴权客户端拒绝重定向，禁止显式 Cookie、Import-Token、X-User-Token、X-Access-Key 跨站转发。iOS 使用无 Cookie 存储、无 URL 缓存的临时会话，升级时一次性清理查分器共享 Cookie 和旧响应缓存。水鱼读取、写前读取与上传只允许 HTTP 401/403 触发一次密码重登，400 原样报错。落雪授权核验完整回调 scheme、host、path 和唯一 state/code，刷新明确返回 scope 时重算写权限并在上传前检查。仅对幂等读取的临时失败做一次重试。超时不得整体重放登录、刷新令牌或上传操作。Android 在打开浏览器前保存临时授权，回调由 Store 消费，进程恢复后仍需核对 15 分钟有效期、目标档案与绑定版本。两端上传遇 `status: "error"` 或 `success: false` 均按失败处理。
- **宴谱索引**：统一 `levelIndex=10`（单人/1P）、`11`（Buddy 2P）、`type="utage"`、`computedRating=0`；定数与算分由外层区服（`cn`/`intl`/`jp`）投射，切服不污染本地国服归属。

## 3. 多区服算分与牌子规则

1. **B15 与 AP 加分（三区服统一 `AP/AP+ +1`）**：国服 2027（`26000`）起 B15 两代不清空（`isNew` 覆盖 2026 `25500`+2027 `26000`），此前仅现行大版本；日服 `MAGiCAL`+`CiRCLE PLUS`、国际服 `CiRCLE PLUS`+`CiRCLE`（及未来 `MAGiCAL`）计入 B15；三区服 `AP/AP+` 单曲 Rating 均额外 `+1`。有激活档案时三区服详情页分段 Rating 对照均完整三列。
2. **成绩投射权威源**：当前曲库 `ds`/`level`/`title` 为唯一权威（含兜底），缺失才回退缓存；`rate`/`ra` 本地计算（`ds<=0`/宴谱为 0），不信任远端值。
3. **2027 定数兜底退场**：落雪 `<26000` 时 `cn_2027_ds_fallback.json`（`targetVersion: 26000`，按 `songId`，`ds`/`level`/谱面数一致才覆盖、原 2026 值存 `oldDs`）叠加生效定数；`>=26000` 后整体退场。生成以 `internalId` 为主、元组为辅（同名曲如 `Link` 131/383 不错配）。
4. **牌子核心规则**：
   - 国服读 `plate_rules.json`（`plate/list` 的 `required` 按 `req.difficulties` 归类：`{4}`→Re:MASTER，`⊆{0,1,2,3}`→Basic..Master）。
   - **预览与 `isNew` 解耦**：国服有效曲库（排除宴谱/禁用/零 ID）按 `from` 聚合非旧框版本，依 `cnVersionRegistry` 顺序对官方列表尚无对应标题/版本的每一代各追加 `current_<版本名>` 预览牌子；禁用 `isNew` 筛选，否则两代同入 B15 会把 2026/2027 混成同一牌子。
   - **`舞`/`覇者` 拆分**：`舞 · 旧框全曲`=SSS/FC/AP/FSD 目标（含旧框 Re:MASTER）；`覇者 · 旧框全曲`=Clear 目标（`>=80.0%`，Basic..Master+旧框 Re:MASTER）。`真 · maimai ~ PLUS` 无将牌（`hasJiangBadge=false`，注明「真代无「将」牌，SSS 仅作统计」）。
   - 日/国际服含旧框真（除 70）/超～紫/菫（除 853）/白～輝/舞/覇者（旧框 65 首 = 国服 59 ∪ `[146,668,731,792,826,827]`）与 DX 每半代牌（熊華爽煌宙星祭祝双宴鏡彩丸廻）及预览。
5. **默认排序**：三区服按上线日期倒序（国服 LXNS 谱面级 `release_date` 回退歌曲级；外服 Zetaraku `releaseDate`，新增/覆盖谱回退对应版本首日），同日按 `defaultSortKey` / `numericId` 倒序兜底；老国服缓存缺失日期时启动自动增量回填。
6. **`oldDs` 与定数调整筛选**：
   - 胶囊 Expert（2 红）/ Master（3 紫）/ Re:MASTER（4 白）多选 OR，选中显「已选 N 项」可清空；`hasConstantChange(in:)` 忽略 Basic（0）/ Advanced（1），要求 `current > 0 && old > 0 && abs(old - current) >= 0.05`。
   - `oldDs` 按本区服当前 vs 上一版本、绝不跨区：国服取上一大版本（兜底期取 2026 值）；日服取末位（现 MAGiCAL）对前位（现 CiRCLE PLUS）；国际服取最新有效（现 CiRCLE PLUS）对前位（现 CiRCLE）。外服源 DXRating `versionConstantsByKey`（仅近 4 版，缺失视为与当前相同，以增量作用于 Zetaraku 生效值）。上一版无此谱记 `oldDs = 0`、整曲新记 `nil`、宴谱记 `nil`；旧缓存缺字段兼容解码并自动补拉。
   - 筛选实时计数与列表使用同一匹配规则。区服须与已加载曲库一致，查询条件、曲库修订及相关收藏集合均匹配后才展示数量并允许打开结果；「重置选项」与「清空筛选」清除含仅收藏在内的所有筛选，保留关键词。无匹配结果页可清除关键词与筛选。
7. **段位认定、推分规划与 B50**：
   - 段位认定内置 `courses_cn_2027.json`（CN1.60 / CiRCLE，22 段 × 4 轨 = 88 轨，含难度与 LIFE 规则），普通/真分段；无段位默认十段、普通默认十段、真默认真初段，已有段位优先定位下一挑战段位。
   - 推分规划 `ScoreRecommender` 纯函数基于水鱼客观数据。硬过滤：排除宴谱、禁用曲、非当前桶与已排除谱面（截断前排除补位，系统推荐行重复排除只生效一次）；满桶 `deltaRa ∈ +1...+5`，未满桶 `ds <= min(15.0, medianDs + 0.5)` 且 `deltaRa >= 1`。排序后按 **20 / 30 / 50 档位**切「优先 / 常规 / 备选」（Tier1 `score >= 60`、Tier2 `>= 45`；30 首为 6 / 9 / 15）。详情页「Rating与推分」页签顶置「推分规划」卡片（与下方「分段 Rating 对照」同页展示），固定按白→紫→红降序，仅在可推难度 ≥2 时标「推荐」，每谱面最多展示最近 1–3 个正收益档位；统一复用 `ScoreRecommender.pushPotential`（评价红/紫/白谱 S–SSS+ 正收益，不含 AP `+1`）及 `bucketBaselineRating`。
   - 曲目分享卡（`SongCardRenderer`）：390 逻辑宽 @3x（1170px 手机视口宽 PNG，固定浅色主题），1:1 沿用详情页视觉与全套美术素材：Hero 卡片（高清曲绘 + 同款柔光模糊背景 + 官方 DX/标准素材 + `BPM / 歌曲分类 / 歌曲 ID` 三栏条）、全难度切换条（`Re:MAS → BAS` 同款高亮）、`谱面信息` 卡（`谱面定数 / 水鱼拟合定数 / 收录版本 Logo` + `谱面作者`）、`物量分布` 五色条形图、`容错参考`（Tap/Hold/Slide + Break 2-3-2 + SD FiNALE 理论值）、`分段 Rating` 3×2 官方评级素材网格（`SSS+`～`S`）及社区别名，底部仅留极简品牌水印；预览页底部提供便捷难度切换器即时重绘，仅成功渲染的难度与当前选择一致时允许分享或保存。封面拉取 4 秒超时回退占位图。
   - 别名展示、别名搜索与曲师/谱师搜索三项能力固定常开，设置根页收束为 2 卡（档案卡 + 曲库与数据/支持与反馈/关于与隐私），启动时清理历史开关偏好键。
   - 首页六入口：生成 B50、Ra 计算器、推分规划、牌子进度、等级进度、段位认定；`best50Summary` 仅变化时重算，无成绩显「暂无成绩数据」。
   - CiRCLE B50：1400×1600 逻辑画布（2800×3200 输出）、B35 上 B15 下，复用 `best50Summary`。全同步 `GetUserDataApi` 优先、`GetUserPreviewApi` 兜底抓档案（失败不阻断），快速同步缺失保留旧值。国服 Logo `b50_logo_cn.webp`、外服 `b50_logo.webp` 框内等比居中；兜底图标 `509506` / 姓名框 `550101`；称号仅同 `trophyId` 合并。
   - B50 网络预取共用 12 秒截止时间（含装饰），按谱面格实时报告进度；同曲只请求一次，未取到曲绘用占位并报告缺失格数。`DataStore` 缓存最近一张（有序 B35/B15、区服、玩家名、装饰、曲库修订），重新生成跳过成图缓存；完成时不抢占其他页面。

## 4. Edge、公告统计、反馈与 Stage 3 直连热更新

- 两端仅在 Debug 构建注入旧后端地址和访问密钥。Release 不包含这两个值，国服同步使用已验签的 Edge 配置。有旧后端绑定的用户升级前，须另行核对旧服务端令牌的撤销策略。
- 反馈的同步日志和崩溃摘要默认均不选中，分别由用户选择。附件预览与实际发送使用同一选择。可选通知仅传平台、类别和回执号，保留在私有 R2 的反馈正文、联系方式与附件不转发至通知渠道。

- **Bootstrap 安全校验**：注入 `EDGE_SERVICE_BASE_URL` / `EDGE_PUBLIC_KEY_K1/K2`（仅 HTTPS / 本机 HTTP，至少一公钥，未配置跳过）。`/v1/bootstrap` 超时 8 秒、缓存 6 小时，信封存 `bootstrap_envelope_v1.json`，读盘重验 `audience` / P-256 / 最高 `configVersion` 拒回退；仅已验缓存带 ETag，304 复用，错误回退。
- **公告窗口**：按位置 / 平台 / 渠道 / 版本 / 时间窗筛选，`expiresAt` 须可解析，有效期截断 `(startsAt ?? issuedAt) + 30 天`；优先级降序、ID 升序每位置一条，`id:revision` 记关闭；正文 ≤500 字、仅 HTTPS，App Store 屏蔽下载链接。
- **零 ID 统计**：默认开，`enableAnonymousTelemetry` 可关；仅发 `X-App-Platform` / `X-App-Version` / `X-OS-Major` / 非空 `X-Active`，无标识；按 UTC 日 / ISO 周 / 月仅发变化 `d,w,m`，200 / 304 后存标记。Edge 仅在返回 200 / 304 时统计，统计异常不得阻止引导数据返回。
- **反馈限额与冷却**：`POST /v1/feedback` 类别 `sync / bug / suggestion / other`，消息 ≤4000 字、联系方式 ≤200 字、请求体 ≤131072 字节，日志脱敏 ≤65536 字符；超时 12 秒、冷却 60 秒，仅 201 且回执号非空后存 `feedbackLastSubmittedAt` / `receiptId`。仅在勾选崩溃摘要且内容与已提交版本一致时清除本地摘要。
- **诊断脱敏**。日志写入、导出和反馈组包时过滤令牌、裸 MAID 或 SGWCMAID 二维码（不区分大小写）、邮箱、userId、friendCode、Basic/Bearer、code_verifier、Cookie 全部键值、password/passwd/pwd 的整行剩余内容、URL 和连接失败主机。用户明确填写的联系方式单独保留。双端共用 `shared_test_vectors/infra_security_vectors.json`。
- **崩溃摘要**：iOS MetricKit 写 `last_crash_summary.txt`，Android 未捕获异常摘要（API 30+ 合并异常退出原因），均 ≤16 KB 且上传前再脱敏。
- **Stage 3 直连配置**：仅绑定/同步时加载 `GET /v1/config/s1.json`（12 秒，冷启不请求）；`config` 验签 / 最高版本 / `minAppVersion`，信封存 `direct_sync_config_envelope_v1.json` 读盘重验。周期 24 小时，失败复用已验配置；快速遇 TLS / 解密失败 / 4xx / 5xx 单飞强刷（10 分钟冷却）仅更高版重试一次，绑定/完整错误时刷新；直连前 15 分钟 TTL 查停用开关。系统 TLS + 可选 CA，参数可签名覆盖；**CN 1.60 `UserLogoutApi` 固定携带登录 `token`（`type=4`，含兜底登出）**。不向 Edge 发玩家数据 / 二维码 / 凭据 / 成绩。客户端继续接受已验签的无 `expiresAt` 信封。
- **直连请求边界**。AimeDB 兑换一次性玩家码时，传输失败也不得自动重放。仅可重试的只读请求允许传输或解密失败后重试一次。iOS 自定义 CA 拒绝引发的取消归为 TLS，普通用户取消不触发自愈。登录请求发出后 TLS 失败按登录结果不明处理并独立兜底登出，只有能确认发包前握手已失败时才跳过。单个响应体流式限制 16 MiB，成绩最多 200 页、累计 50,000 条，超限整次失败并保留本地数据。
