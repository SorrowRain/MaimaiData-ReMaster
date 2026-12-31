# Cloudflare 边缘服务

## 首次部署

1. 在 Cloudflare 创建 R2 存储桶 `remaidata-edge`，启用 Workers Analytics Engine。
2. 为存储桶创建对象生命周期规则，将 `feedback/` 前缀下的对象在 90 天后删除。
3. 将 `wrangler.toml.example` 复制为 `wrangler.toml`，填写自定义域名路由并在 Cloudflare 配置该域名。
4. 生产环境必须配置 Cloudflare WAF 速率限制，覆盖 `POST /v1/feedback` 与 `GET /v1/config/*`。Worker 自带的缓存计数为尽力限制，各数据中心和并发请求之间不会严格同步。
5. 安装开发依赖，按需设置通知地址并部署。通知只包含回执号、平台和类别，正文、联系方式和附件保存在私有 R2 中。升级已有通用 Webhook 时，请确认接收端支持这三项字段。可用 Node.js 24 执行 `node --test test/*.test.mjs` 离线核对通知内容。

   ```sh
   npm install
   npx wrangler secret put FEEDBACK_WEBHOOK_URL # 可选
   npm run deploy
   ```

## 签名与发布

在安全的离线环境生成密钥，备份私钥并保持其私密。将输出的公钥加入客户端信任列表，`keyId` 与客户端配置一致。

```sh
node scripts/sign-envelope.mjs keygen /secure/keys
node scripts/sign-envelope.mjs sign bootstrap.example.json /secure/keys/private.pem k1 /tmp/s1.json
node scripts/sign-envelope.mjs verify /tmp/s1.json "$(cat /secure/keys/public_spki_b64.txt)" bootstrap
npx wrangler r2 object put remaidata-edge/bootstrap/s1.json --file /tmp/s1.json --content-type "application/json; charset=utf-8"
```

日常发布时更新输入 JSON 的 `configVersion` 和内容，重新签名并上传。配置文件使用 `audience: "config"`，上传路径使用 `config/s1.json` 等版本文件。签名覆盖输入文件的原始字节，上传后不要修改信封内容。

## 应用版本发布

- `payload.latestRelease.version` 填写应用版本号（如 `1.2.5`），`build` 填写双端对应的整数构建号（如 `12`）。同版本继续递增 Build 时，客户端也会提示更新。
- GitHub 首次版本发布使用 `v1.2.5`，同版本后续构建使用 `v1.2.5-build.13` 等标签。APK 文件名包含版本号与 Build，以对应独立下载地址。
- 先上传并核验 APK，再更新 `androidDownloadUrl`、`androidSha256`、发布说明与 GitHub / TestFlight 入口，最后递增 `configVersion`、签名并上传 `bootstrap/s1.json`：

```sh
npx wrangler r2 object put remaidata-edge/releases/ReMaiData-v1.2.5-build.12-android.apk \
  --file /tmp/ReMaiData-v1.2.5-build.12-android.apk \
  --content-type "application/vnd.android.package-archive"
node scripts/sign-envelope.mjs sign /tmp/bootstrap.json /secure/keys/private.pem k1 /tmp/bootstrap-s1.json
node scripts/sign-envelope.mjs verify /tmp/bootstrap-s1.json "$(cat /secure/keys/public_spki_b64.txt)" bootstrap
npx wrangler r2 object put remaidata-edge/bootstrap/s1.json \
  --file /tmp/bootstrap-s1.json \
  --content-type "application/json; charset=utf-8"
```

## 直连配置换钥（`config/s1.json`）

国服协议换代或轮换直连密钥时，保留现网已验证的 `aimeDBUrl`、`aimeDBCommonKey`、`aimeCaCertPem`、`titleApiEndpoint` 与 `keychips`，仅更新目标字段（如 `titleAesKey`、`titleAesIv`、`titleObfuscateParam`、`titleMaiEncoding` 及必要时的 `minAppVersion`），严格递增 `configVersion`，离线签名验签后上传，并清理本地临时明文文件（**严禁将生产密钥写入仓库**）：

```sh
node scripts/sign-envelope.mjs sign /tmp/config.json /secure/keys/private.pem k1 /tmp/config-s1.json
node scripts/sign-envelope.mjs verify /tmp/config-s1.json "$(cat /secure/keys/public_spki_b64.txt)" config
npx wrangler r2 object put remaidata-edge/config/s1.json \
  --file /tmp/config-s1.json \
  --content-type "application/json; charset=utf-8"
rm -f /tmp/config.json /tmp/config-s1.json
```

## Analytics Engine 查询

以下查询使用 Cloudflare Analytics Engine SQL API。计数是请求中上报活跃标记的加权总量，客户端重复上报会重复计数。`_sample_interval` 修正采样。

```sql
SELECT toDate(timestamp) AS day,
       SUM(double2 * _sample_interval) AS dau_reports,
       SUM(double3 * _sample_interval) AS wau_reports,
       SUM(double4 * _sample_interval) AS mau_reports
FROM remaidata_metrics
GROUP BY day
ORDER BY day DESC
```

```sql
SELECT blob1 AS platform, blob2 AS app_version,
       SUM(double1 * _sample_interval) AS requests
FROM remaidata_metrics
WHERE timestamp >= NOW() - INTERVAL '7' DAY
GROUP BY platform, app_version
ORDER BY requests DESC
```
