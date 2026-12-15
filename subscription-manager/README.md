# Z10 BOX 订阅源管理服务（Subscription Manager）

独立、零依赖（Node.js 24 原生）的 Z10 BOX 远端订阅源管理后台与公开下发服务。修改播放源、排序、启停或切换默认源后，车机端 Z10 BOX 无需重新打包发版即可通过 `ETag` 增量热更新。

## 快速启动

### 方式一：本机直接运行
```bash
cd subscription-manager
ADMIN_USER=admin ADMIN_PASS=你的密码 PORT=8787 node server.mjs
```
访问管理台：`http://127.0.0.1:8787`（默认账号 `admin`，默认密码 `z10box2026`）。

### 方式二：Docker Compose 一键部署
```bash
cd subscription-manager
cp .env.example .env
# 编辑 .env 修改 ADMIN_PASS / SESSION_SECRET / PUBLIC_BASE_URL
docker compose up -d --build
```

## 公开订阅接口（供 Z10 BOX 拉取，免登录，支持 ETag / 304）

- `GET /api/sub/manifest.json`：订阅版本与摘要元数据
- `GET /api/sub/vod.json`：标准 FongMi/TVBox 点播配置 JSON（含 `z10Meta.version` 与 `z10Meta.defaultHome`）
- `GET /api/sub/live.json`：直播源配置 JSON（含 `z10Meta.defaultLive` 与 `lives`）
- `GET /healthz`：健康检查

## Z10 BOX 车机接入方式

1. **运行时配置（推荐测试/随时切换）**：在车机 Z10 BOX 进入 **设置 → 订阅源管理**，填写服务根地址（例如 `https://sub.yourdomain.com` 或局域网 `http://192.168.1.10:8787`），点击「保存并立即同步」。
2. **编译期预置默认订阅地址（正式发版）**：在项目根目录 `local.properties` 中添加：
   ```properties
   z10SubscriptionUrl=https://sub.yourdomain.com
   ```
   然后重新打包 Release APK，所有安装该版本的车机将自动连接你的订阅服务器，离线时自动回退到本地缓存与内置源。
