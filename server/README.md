# AlarmClock 服务端（Cloudflare Worker）

- 域名：`https://alarm.jorinedu.top`
- KV binding：`SCHEDULE_KV`
- R2 bucket：`alarmclock-schedules`（binding `SCHEDULE_R2`）
- 管理令牌：Cloudflare secret `ADMIN_TOKEN`（本机保存在 `~/.alarmclock/admin_token`，不要提交）

## 命令

```bash
npm install
npm test                 # node --test，解析/校验/diff 测试
npx wrangler dev         # 本地（读取 .dev.vars）
npx wrangler deploy      # 部署并绑定自定义域名 alarm.jorinedu.top
node scripts/seed.js     # 用管理接口导入 2026-12 与 2027 数据
```

## 接口

- `GET /health`
- `GET /api/v1/schedule/latest?year=2027`（ETag / `If-None-Match` → 304）
- `GET /api/v1/schedule/versions?year=2027`
- `GET /api/v1/schedule/versions/:revision?year=2027`
- `GET /admin` 管理页面（上传 Excel → 预览/校验/diff → 发布 → 版本/回滚）
- `POST /admin/api/schedule/preview`（multipart：`file`、`mode=replace|merge`、`year`、可选 `baseRevision`）
- `POST /admin/api/schedule/publish`（JSON：`stagedId`、`baseRevision`、`note`）
- `POST /admin/api/schedule/rollback`（JSON：`year`、`revision`、`note`）
- `POST /admin/api/schedule/import`（JSON：`snapshot`、`note`，用于种子数据/手工补充）

管理接口需要 `Authorization: Bearer <ADMIN_TOKEN>`。第一版约定单管理员、单发布流程；`baseRevision` 是应用层检查，不是 KV 原子事务。

## 存储顺序

发布时先写 KV 不可变历史版本（`schedule:versions:<year>:<revision>`）和 R2 原始文件，再写版本索引，最后更新 `schedule:latest:<year>` 指针；回滚生成新 revision，不修改历史。
