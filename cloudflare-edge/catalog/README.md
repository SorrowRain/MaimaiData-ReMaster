# Starfold 公共目录

应用从[签名清单](https://edge.0xsr.dev/v1/catalog/manifest.json)读取公开数据。客户端只取当前区服和功能需要的文件。登录、玩家码、账号资料、成绩与回传均不经过目录服务。

## 内容与时效

| 来源 | 内容 | 计划检查间隔 |
| --- | --- | --- |
| 落雪、水鱼 | 国服现行曲库、谱面、物量 | 2 小时 |
| 落雪、水鱼 | 别名、拟合与成绩分布 | 6 小时 |
| Zetaraku、DXRating | 外服曲库、版本、跨服映射及标签 | 6 小时 |
| 落雪 | 历史曲目、分类、头像、姓名框、底板、称号及段位 | 每天 |

[工作流](../../.github/workflows/catalog.yml)在主分支运行。每个 UTC 偶数小时的第 23 分钟触发，零点检查全部来源。图片与元数据按同一计划时段选取，排队延迟不会改变检查范围。

两个独立的 GitHub 托管运行器分别处理图片和发布。前者无云端密钥，只交接经筛选的公开图片增量与索引，保留一天。后者重新采集元数据，核验数据集、资源归属及文件摘要。某个源失败时，关联数据一起沿用上次成功结果，任务标红。单一来源连续七天未通过核验会阻止正常发布。上游只提供低分辨率时保留实际像素。

清单有效期 14 天，至少每 7 天续签一次。每个来源的 `verifiedAt` 是成功请求的开始时间。业务数据包括与客户端兼容的来源投影和五份归一化数据。

| 键 | 用途 |
| --- | --- |
| `catalog` | 曲目、谱面、分区可用性、版本定数和来源冲突 |
| `links` | 原始身份、成绩位置、别名与统一曲目的关联 |
| `fitting` | 有效统计与缺失槽位 |
| `collections` | 收藏品及获取条件 |
| `game` | 版本、分类、标签等元数据 |

资源按国服曲绘、外服曲绘、头像、姓名框、底板、角色、搭档立绘、搭档小图和权利标识分组。每项包含原图、WebP 缩略图的单文件引用和在组内 ZIP 中的偏移。ZIP 使用 STORE，客户端核验整包与单项摘要，按需读取切片。按来源和身份匹配，不按标题猜测归属。

## 运维

[Actions](https://github.com/SorrowRain/Starfold/actions/workflows/catalog.yml) 的 **Run workflow** 提供以下操作。仅允许在主分支执行。

| 操作 | 参数与效果 |
| --- | --- |
| `verify` | 无需密钥，核验全部公开数据、每个整包、包内逐项摘要并抽查独立图片 |
| `sync` | 立即检查全部来源，按内容增量发布，最后切换签名清单 |
| `refresh` | 指定已有资源，如 `jacket/8`，从固定来源重新抓取，重建受影响的索引和包 |
| `rollback` | 指定 45 天内已生效的旧版本号，核验归档并使用更大的序号重新发布。国服大版本回退会被拒绝 |
| `prune-preview` | 无写入演练，列出可回收对象数和字节数 |
| `prune` | 重新核实签名版本链，回收过期生成物和多余检查点。每周日 UTC 01:17 也会独立执行 |

先运行 `verify` 定位异常。若上游仍有问题，先执行 `rollback` 并复核结果，再暂停该工作流，避免下次定时检查重新引入变化。修正后重新启用并执行 `sync`。手动操作和定时任务共用一个工作流。清单缓存最长 60 秒。单个不可变文件对应 `objects/<sha256>.<ext>`，不能覆写同一地址。未经验证的响应不会替换有效数据。

- 超过发布预算时，执行 `prune-preview`，确认可回收空间，再执行 `prune` 和 `sync`。维护与发布共用并发锁。清理以最近一次成功发布为时间基准。若长期未更新且存在更高版本的发布记录，先核对清单和归档的一致性。
- 单次自动导入最多 80 张新图。若遇到大批新增或上游缺图，检查 `artwork` 作业的类别和 ID，按约定的本地素材布局补齐。暂停工作流后由可信环境用新的全量采集结果和 `--images` 或 `--supplements` 在现有版本上演练、发布并核验。不加 `--bootstrap`，不放宽数量和来源校验。
- 私有原始文件缺失时，`sync` 只会用摘要完全匹配的响应补写。损坏或已变化时需要从独立备份核对恢复，不可直接覆盖。若仅当前公开投影损坏，回滚可使用经原始响应和投影双重校验的私有副本进行兼容性检查。

### 存储边界

- Worker 的 `PUBLIC_CATALOG` 只绑定公开投影桶。两个目录桶均关闭公共存储桶地址。Worker 仅处理列明的 GET、HEAD 路由，不绑定私有历史桶。
- 私有桶保留按内容寻址的原始响应、签名发布记录、最近两个 SQLite 检查点及封存分片。事实有效区间为 `since <= v AND (until IS NULL OR v < until)`。高频统计在活动库保留最近 16 次有效变化，完整快照可按原始响应恢复。
- 若 DXRating 仅改变 `updatedAt`，且替换该值能逐字节重现新响应，发布报告将其列入 `clockOnly`。私有桶在 `observations/dxrating/` 保存签名差量，验签后可用 `snapshot.restore_observation` 还原并核对摘要。此变化本身不会触发公开文件更新或新建检查点。
- 每周回收超过 60 天且不在保留版本内的生成物，补清中断发布遗留的普通检查点。保留原图、单张缩略图、活动检查点、重放基线和已封存分片。常规发布按两桶合计 7.5 GB 估算上限，回滚和续签预留至 8.5 GB。其他桶的用量及 Workers 请求额度需在账户面板另行查看。
- 仅发布步骤可用专属 P-256 签名密钥 `CATALOG_SIGNING_KEY`。另外三个 Secrets 为 `CATALOG_R2_ACCOUNT`、`CATALOG_R2_ACCESS_KEY_ID` 和 `CATALOG_R2_SECRET_ACCESS_KEY`，限定两只目录桶。轮换签名密钥要先让两端支持新公钥和密钥编号，保留旧清单及归档验签能力。应用更新签名和配置独立管理。

### 本地核验

在本目录用 Python 3.12 运行。以下命令不需要生产凭据。

```sh
python3.12 -m venv .venv
. .venv/bin/activate
python -m pip install --require-hashes --only-binary=:all: -r requirements.txt -r requirements-test.txt
python -m pytest -q
python -m starfold_catalog verify --full
```

自托管时需替换域名、桶名、仓库判断和双端公钥。首次导入只接受白名单目录与文件名，命令中的路径应在仓库外。首次演练检查覆盖数和缺失项后，去掉 `--dry-run` 才会写入。已有清单时不得再使用 `--bootstrap`。本地导入不可与工作流同时发布。

```sh
python -m starfold_catalog collect --incoming "$WORK/incoming"
python -m starfold_catalog publish --bootstrap --dry-run --work "$WORK" \
  --incoming "$WORK/incoming" --images "$IMAGES" --supplements "$SUPPLEMENTS"
```
