# Ticket System 前端

Vue 3 + Vite + vue-router 4，无 UI 组件库。接口统一走 `/api`（可用 `VITE_API_BASE_URL` 覆盖），开发服务器把
`/api` 代理到 `http://localhost:8080`（统一网关，可用 `TICKET_GATEWAY_URL` 覆盖）。

## 启动

需要 Node.js 20+。

```powershell
cd frontend
npm install
npm run dev
```

打开 http://localhost:5173 。本地 HTTP 联调时在后端为该来源设置 `BROWSER_ORIGINS`，并按需设置
`SESSION_COOKIE_SECURE=false`。运行 `npm test` 验证订单轮询和请求取消，运行 `npm run build` 构建生产包。

## 已实现页面

| 路由 | 页面 | 说明 |
|---|---|---|
| `/login` | 登录/注册 | 手机号/邮箱 tab、图形验证码；登录调用 `POST /api/user/auth/browser-login`，会话由 HttpOnly Cookie 承载，页面不保存 token |
| `/programs` | 演出列表 | 城市/分类/关键词/排序 + 分页 |
| `/programs/:id` | 演出详情 | 场次、票档、三态座位图、实名购票人、自动配座、clientToken 幂等下单 |
| `/orders` | 我的订单 | 状态筛选、详情、取消、Mock 支付演示、异步建单 pending 轮询 |
| `/notifications` | 通知中心 | 顶栏铃铛角标、通知分页、单条/全部标为已读、邮件/短信偏好；未读数经 SSE 实时更新 |
| `/ai-chat` | AI 助手 | 贴心/规则/运维三个 tab、SSE 流式、模型选择、MCP 状态、停止生成 |
| `/admin` | 管理后台 | 节目与搜索（节目 CRUD/上下架、ES 状态与重建）、限流规则 CRUD、渠道 CRUD；编辑节目时票档只读 |
| `/monitor` | 监控中心 | 管理员通过网关同源访问 `/api/admin/monitor/index.html`，支持内嵌和新窗口 |

AI 观测（今日统计/调用链/会话统计）与 RAG 评测目前只有接口，前端没有对应页面；前端已接的 AI 接口只有
`/agent/chat`、`/agent/models`、`/agent/observability/mcp`。

## 关键约定

- 统一响应体为 `{ code, message, data, traceId }`，`code !== 0` 视为业务失败。
- 登录态：`POST /api/user/auth/browser-login` 成功后后端下发 `ticket_session` HttpOnly Cookie
  （`path=/api`、`SameSite=Lax`，`Secure` 由 `SESSION_COOKIE_SECURE` 控制），前端不读写 token。
  刷新后由 `useAuth.restoreSession()` 调 `GET /api/user/me` 恢复用户，模块加载时清理旧版 `localStorage` 登录字段。
  路由守卫在未登录访问 `requiresAuth` 页面时跳 `/login?redirect=...`，非管理员访问 `requiresAdmin` 页面时回
  `/programs?notice=forbidden`。
- 401 处理：`src/api/http.js` 同时识别 HTTP 401 与业务码 `40100/40101`，清理旧登录字段并带 `redirect` 跳登录
  （并发只跳一次）；`/user/me`、`/logout` 关闭自动跳转。SSE 请求在 `src/api/agent.js` 中同样处理 401 和
  非 SSE 的 JSON 响应。
- 后端雪花主键是 19 位整数，直接 `JSON.parse` 会丢精度。`src/api/http.js` 在解析前把超出
  JS 安全整数范围的 JSON 整数字面量转成字符串，页面统一按字符串使用 ID。
- 异步建单：订单页从下单跳转（`/orders?created=...`）或点击重试时，首次查详情；若收到 `pending=true`，
  改为轮询 `GET /api/order/orders/{orderNumber}/status`（最多 5 轮、每轮间隔 1.2 秒），确认建单后再查一次完整详情，
  失败时直接展示原因。仅网络错误、HTTP 5xx 或业务码 `40402` 才重试；切换或关闭详情会取消尚未完成的查询。
- 本地演示支付调用 `POST /api/pay/callback/mock`。
- 通知未读数：登录后由 `src/composables/useNotifications.js` 建立同源 `EventSource`，监听
  `GET /api/notification/notifications/stream` 的 `unread` 事件；同时用 `/unread-count` 兜底首帧。
  断线由浏览器重连，SSE 连接彻底关闭时会回查一次未读接口。通知列表、单条已读、全部已读走普通 HTTP；
  通知页的偏好设置读写 `GET/PUT /api/notification/preferences`，关闭的邮件/短信只影响之后产生的新通知，
  站内信始终接收。偏好保存成功使用页面顶部提示，读取失败在偏好区域单独展示。
  请求失败按统一错误文案展示。通知管理页是后端托管静态页
  `/api/notification/admin/index.html`（仅管理员，包含死信与失败投递），不在 Vue 路由内。
- 场次接口使用 `GET /api/program/programs/{id}/show-times`，返回结构按当前后端
  `ShowTimeDTO { id, programId, showTime, status }` 展示。无场次数据时页面提示「场次信息待补充」，不加载票档、不能下单。
- 渠道管理通过 `/api/base-data/channel/admin/channels` 访问，后端已保留带 `/base-data` 前缀的映射。
- 节目编辑接口当前只更新节目基础信息，不处理票档和场次；管理页编辑态因此只读展示现有票档。管理端没有演出场次
  （show-times）编辑入口，节目表单里的「开演时间」是节目基础字段。

## AI 接口（经网关 `/api` 转发到 agent 服务）

| 接口 | 说明 |
|---|---|
| `POST /api/agent/chat` | SSE 流式聊天，请求体 `{ "type": "assistant", "message": "...", "chatId": "可选", "model": "可选" }`；`type` 取 `assistant` / `rule` / `ops`，`message` 必填且不超过 2000 字 |
| `POST /api/agent/chat/sync` | 非流式聊天，返回 `{ chatId, answer, sources }` |
| `GET /api/agent/models` | 可切换模型，返回 `{ id, model, defaultModel, available }`；`available=false` 的模型选中后会回退默认模型 |
| `GET /api/agent/rag/search?q=` | 混合检索调试，返回 `mode` 与每个片段的 `score/coverage/vectorSimilarity/rrfScore` |
| `GET /api/agent/chat/sessions`、`GET .../sessions/{chatId}/messages`、`DELETE .../sessions/{chatId}` | 我的会话列表、消息与删除，仅能访问自己的会话 |
| `POST /api/agent/structured/intent`、`POST /api/agent/structured/recommend` | 结构化意图识别/推荐条件解析；模型不可用时降级为确定性规则 |
| `GET /api/agent/observability/today`、`traces`、`conversations`、`mcp` | 今日统计、最近调用链、会话统计与 MCP 连接状态 |
| `POST /api/agent/admin/rag/eval?k=&topK=`、`POST /api/agent/admin/rag/answer-quality` | RAG 离线评测、拒答率与幻觉率评测，需要 ADMIN 角色 |

SSE 响应为 `text/event-stream`：`message` 事件携带回答增量文本（规则助手的引用块也作为普通 `message` 事件追加在末尾），
`done` 事件携带 `{"chatId": "..."}`；前端用 `fetch` 流式读取并手写解析，可用 `AbortController` 停止生成。
