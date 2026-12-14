# Ticket System 前端

Vue 3 + Vite + vue-router 4，无 UI 组件库。接口统一走 `/api`，开发服务器把 `/api` 代理到
`http://localhost:8080`（统一网关）。

## 启动

```powershell
cd frontend
npm install
npm run dev
```

打开 http://localhost:5173 。在后端为该来源设置 `BROWSER_ORIGINS`，本地 HTTP 可设置 `SESSION_COOKIE_SECURE=false`。运行 `npm test` 验证订单轮询和请求取消，运行 `npm run build` 构建生产包。

## 已实现页面

| 路由 | 页面 | 说明 |
|---|---|---|
| `/login` | 登录/注册 | 手机号/邮箱 tab、图形验证码、登录态与角色持久化 |
| `/programs` | 演出列表 | 城市/分类/关键词/排序 + 分页 |
| `/programs/:id` | 演出详情 | 场次、票档、三态座位图、实名购票人、自动配座、下单 |
| `/orders` | 我的订单 | 状态筛选、详情、取消、Mock 支付演示 |
| `/ai-chat` | AI 助手 | 贴心/规则/运维三个 tab、SSE、模型选择、MCP 状态 |
| `/admin` | 管理后台 | 节目 CRUD 与上下架、ES 重建/状态、限流规则 CRUD、渠道 CRUD |
| `/monitor` | 监控中心 | 管理员通过网关同源访问，支持内嵌和新窗口 |

## 关键约定

- 统一响应体为 `{ code, message, data, traceId }`，`code !== 0` 视为业务失败。
- 浏览器通过 Cookie 携带会话，刷新后调用 `GET /user/me` 恢复用户信息。旧版 `localStorage` 登录字段在启动时清理。
- 后端雪花主键是 19 位整数，直接 `JSON.parse` 会丢精度。`src/api/http.js` 在解析前把超出
  JS 安全整数范围的 JSON 整数字面量转成字符串，页面统一按字符串使用 ID。
- AI 流式接口使用 `POST /agent/chat`，响应格式为 `text/event-stream`。
- 首次加载订单详情若收到 `pending=true`，订单页会轮询 `GET /order/orders/{orderNumber}/status`。确认建单后再查完整详情，失败时直接展示原因。切换或关闭详情会取消尚未完成的查询。
- 本地演示支付调用 `POST /pay/callback/mock`。
- 场次接口使用 `GET /program/programs/{id}/show-times`，返回结构按当前后端
  `ShowTimeDTO { id, programId, showTime, status }` 展示。无场次数据时只展示节目开演时间，不能购买。
- 渠道管理通过 `/api/base-data/channel/admin/channels` 访问，后端已保留带 `/base-data` 前缀的映射。
- 节目编辑接口当前只更新节目基础信息，不处理票档；管理页在编辑态因此只读展示现有票档。
