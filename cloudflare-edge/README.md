# Starfold Cloudflare Worker

可选服务，提供签名更新、公告、国服直连配置、匿名活跃统计和问题反馈。自行构建的客户端需配置服务地址和验签公钥，才能在正式版使用国服直连和应用内反馈。私钥、生产配置及反馈内容不得入库。

公开曲库、收藏品和图片由[独立目录](catalog/README.md)分发。签名清单由 `edge.0xsr.dev` 提供。资源域名 `assets.0xsr.dev` 直连目录的公开 R2 桶，不配置 Worker 路由。保留原有 Worker 对象地址，供旧清单和应急回切使用。

## 本地检查

使用 Node.js 24，在本目录执行 `npm install`、`npm run typecheck` 和 `npm test`。部署时复制 [配置模板](wrangler.toml.example) 为 `wrangler.toml`，替换为自己的域名、R2 存储桶和 Analytics Engine 数据集。

存放更新和反馈的 R2 桶保持私有，为 `feedback/` 配置 90 天的生命周期规则。生产环境对 `POST /v1/feedback` 和 `GET /v1/config/*` 启用速率限制。可选通知只发送回执号、平台和类别。统计为活跃上报次数，可能重复。

## 发布更新

1. 两端统一递增构建号。首次发布使用 `vX.Y.Z`，同版本追加构建使用 `vX.Y.Z-build.N`。
2. 先上传安装包，实际下载并核对 APK 的 SHA-256。按[引导示例](bootstrap.example.json)填写版本、构建号、短更新日志、下载链接和 `androidSha256`。
3. 递增 `configVersion`，用[签名工具](scripts/sign-envelope.mjs)离线签名并验签，再上传至 R2 的 `bootstrap/s1.json`。修改已发布内容也须递增版本并重新签名。签名工具沿用现有的签名域以兼容已发布客户端。
