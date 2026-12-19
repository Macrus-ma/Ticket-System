# 接口文档（统一 Swagger 入口）

## 入口

服务全部启动后，浏览器打开：

```
http://localhost:8080/swagger-ui.html
```

右上角下拉框切换服务，左侧按 Tag 分组（`用户认证`、`节目服务`、`订单服务`、`内部-订单` …）。
监控中心页面另在 `http://localhost:8080/api/admin/monitor/index.html`（需 ADMIN 角色）；MCP 工具服务已内置在 `ticket-agent-service`（8086），通过 `/mcp` 供 agent 客户端连接，不经网关暴露。

## 票务服务接口

Swagger 下拉框选择 `ticket`（`/api-docs/ticket/v3/api-docs`）。经网关访问时路径前缀为 `/api`：

| 分组 | 方法与路径 | 说明 |
|---|---|---|
| 电子票 | `GET /ticket/tickets`、`GET /ticket/tickets/{ticketCode}` | 我的票夹分页（可按状态筛选）与票面详情，仅票主可查 |
| 电子票 | `GET /ticket/tickets/{ticketCode}/qrcode` | 返回签名二维码内容与 PNG Base64 |
| 退票 | `GET /ticket/tickets/{ticketCode}/refund-quote`、`POST .../refund`、`GET /ticket/refunds/{refundNo}` | 手续费试算、按票退票、查询本人退款申请 |
| 改签 | `GET /ticket/tickets/{ticketCode}/change-options`、`POST .../change`、`GET /ticket/changes/{changeNo}` | 同节目任意可售场次/票档与票价差、提交改签（`toShowTimeId`、`toCategoryId`、`toSeatNos`、可选补款渠道；服务端重算差额）、查询本人改签申请（含待补款 payUrl/过期时间、退差状态） |
| 核销 | `POST /ticket/verify`、`POST /ticket/verify/revoke`、`GET /ticket/verify/records` | 实名核销（CHECKER/ADMIN）、管理员撤销、核销记录 |
| 管理端 | `/ticket/admin/purchase-rules`、`/ticket/admin/risk/rules|blacklist|decisions`、`/ticket/admin/backfill`、`/ticket/admin/verifiers` | 限购覆盖、风控规则/黑名单/决策、补票、核销员授权（ADMIN） |
| 用户角色 | `GET /user/admin/users`、`PUT /user/admin/users/{userId}/role` | 搜索用户、调整 `USER/CHECKER/ADMIN` 角色（ADMIN；角色变更撤销会话） |

服务间内部接口（网关不路由 `/internal/**`，需要 `X-Service-Token`）：

- 票务：`/internal/tickets/purchase-admissions`、`.../{orderNumber}/release`、`/internal/tickets/orders/{orderNumber}/issued`；
- 订单：`/internal/orders/paid`、`/internal/orders/refunds`；
- 节目：`/internal/programs/stock/ticket-deduct`、`/internal/programs/stock/ticket-release`；
- 支付：`/internal/refunds`（`refundRequestNo` 非空为票级/改签/迟到支付退款，支持跨支付单聚合拆分）与 `/internal/refunds/requests/{refundRequestNo}`；改签专用 `POST /internal/payments/change`（`CHANGE_DIFF` 支付单）与 `GET /internal/payments/out-orders/{outOrderNo}`（轮询补款状态/收银台地址）。

更完整的流程与状态约束见 [票务闭环设计](architecture/05-ticket-lifecycle.md)。

## 通知服务接口

Swagger 下拉框选择 `notification`（`/api-docs/notification/v3/api-docs`）；经网关时前缀同样为 `/api`。
站内信与通知管理接口都要求登录，管理端死信接口还要求 ADMIN：

| 分组 | 方法与路径 | 说明 |
|---|---|---|
| 站内信 | `GET /notification/notifications?page=&size=`、`GET /notification/notifications/unread-count` | 我的通知分页（时间倒序、size 最大 100）与铃铛未读数 |
| 已读 | `POST /notification/notifications/{id}/read`、`POST /notification/notifications/read-all` | 只能操作本人通知；重复标记幂等，返回实际更新数量 |
| 偏好 | `GET /notification/preferences`、`PUT /notification/preferences` | 当前用户邮件/短信开关；body `{emailEnabled,smsEnabled}`，未保存默认两项开启 |
| 实时 | `GET /notification/notifications/stream` | SSE `text/event-stream`；事件名 `unread`，data 为当前未读数；首帧立即返回，事务提交后推送变化，Redis Pub/Sub 跨实例广播 |
| 管理端 | `GET /notification/admin/dead-letters?page=&size=`、`POST /notification/admin/dead-letters/{id}/replay` | 管理员查看消费死信、把原始消息重放回主队列 |
| 管理端 | `GET /notification/admin/deliveries?page=&size=`、`POST /notification/admin/deliveries/{id}/retry` | 管理员查看最终失败的邮件/短信投递并交由后台重试；仅 FAILED 可重试 |
| 管理端 | `GET /notification/admin/audits?page=&size=&action=&result=&operatorId=` | 查询死信重放、失败投递重试和偏好变更审计；包含操作人、结果和前后状态 |
| 管理端 | `GET /notification/admin/retention/preview`、`POST /notification/admin/retention/cleanup` | 通知库数据保留清理预览与手动执行；仅清理到期历史数据 |
| 管理端 | `GET/POST /ticket/admin/notification-outbox/retention/preview`、`/cleanup` | 交易服务提供的通知 Outbox 已中继事件清理预览与手动执行；只处理 SENT |

通知运维台静态页：`http://localhost:8080/api/notification/admin/index.html`（管理员，经网关同源访问，需要登录 Cookie/ADMIN 角色），包含死信管理、失败投递、管理操作审计和数据保留清理四个区域。短信仍为 Mock 渠道；邮件支持 Mock/SMTP 开关（`NOTIFICATION_EMAIL_PROVIDER`），SMTP 需要 `NOTIFICATION_MAIL_*` 配置并通过用户服务内部接口解析真实邮箱；用户偏好对之后消费的事件生效，也会在待投递任务发送前取消关闭渠道的任务，已 SENT/FAILED 记录不回溯修改。投递失败与死信计数、Outbox/投递/死信积压 Gauge 见 `/actuator/metrics`（`ticket.notification.*`、`ticket.trade.notification.outbox.*`）。事件类型由交易核心发布，通道路由、Resilience4j 超时/熔断参数与保留期由 yml/Nacos 控制。

## 支付渠道对账接口

Swagger 下拉框选择 `pay`（`/api-docs/pay/v3/api-docs`）；经网关时前缀为 `/api`，以下接口均要求 ADMIN：

| 分组 | 方法与路径 | 说明 |
|---|---|---|
| 渠道对账 | `POST /pay/admin/reconcile` | 手动执行渠道对账；body `{channel, from, to}`，为空时默认 `ALIPAY` 与前一自然日，主对账只报告不改状态 |
| 渠道对账 | `GET /pay/admin/reconcile/batches?limit=50` | 最近对账批次列表（批次号、来源、窗口、状态、扫描数、差异数） |
| 渠道对账 | `GET /pay/admin/reconcile/batches/{batchNo}` | 按批次查看差异明细 |

只读运维页：前端 `/admin/pay-reconcile`（管理员可见）。账单优先 `alipay.data.dataservice.bill.downloadurl.query`，不可用时降级逐笔查询并标记 `BILL_FALLBACK`；差异只报告不自动修复。详见 [支付宝接入](alipay-integration.md)。

## AI 知识库管理接口

Swagger 下拉框选择 `agent`（`/api-docs/agent/v3/api-docs`）；经网关前缀为 `/api`，以下接口均要求 ADMIN：

| 分组 | 方法与路径 | 说明 |
|---|---|---|
| 知识库 | `GET /agent/admin/knowledge/status` | 当前 active 版本、Embedding/检索后端与配置状态 |
| 知识库 | `GET /agent/admin/knowledge/versions` | 版本列表（DRAFT/ACTIVE/RETIRED、片段数、创建/发布时间） |
| 知识库 | `POST /agent/admin/knowledge/versions` | 创建草稿；请求体 `documents` 为空时从 classpath 知识库导入，否则上传 Markdown 文档 |
| 知识库 | `POST /agent/admin/knowledge/versions/{versionId}/publish` | 向量化并原子发布 active 版本，同步 ES/Redis |
| 知识库 | `POST /agent/admin/knowledge/versions/{versionId}/rollback` | 回滚到指定版本，复用已持久化向量/ES 索引并原子切换 |
| 知识库 | `POST /agent/admin/knowledge/versions/{versionId}/reindex?reembed=false` | 重建索引（默认复用已存向量；`reembed=true` 重新调用 embedding） |

知识库管理页：前端 `/admin/knowledge`（管理员可见）。向量主检索为 ES 3 节点 kNN，Redis 快照作为语义降级，Redis 也不可用时退回关键词；发布/回滚后各实例短轮询 active 版本自动生效。实现与评测口径见 [RAG 知识库与向量存储](rag-vector-store.md) 与 [AI 评测基线](ai-eval.md)。

## 这是怎么做的

```
浏览器 ──► 网关 :8080
             ├── GET /swagger-ui.html          静态页面（ticket-gateway/src/main/resources/static/）
             ├── GET /webjars/swagger-ui/**    Swagger UI 静态资源（webjar）
             └── GET /api-docs/{service}/v3/api-docs
                        └─ StripPrefix=2 ──► lb://ticket-{service}-service 的 /v3/api-docs
```

三个关键点：

1. **页面和 spec 同源**。Swagger UI 和 `/v3/api-docs` 都由 `:8080` 提供，浏览器不会跨域，
   不需要给每个服务配 CORS。
2. **不需要给网关引 springdoc**。网关是 WebFlux，`springdoc-openapi-starter-webmvc-ui` 用不了；
   离线仓库里也没有 `webflux-ui`，所以只引 `org.webjars:swagger-ui` 的静态资源，页面手写。
3. **Try it out 的服务器地址由 `springdoc` 的 `servers` 决定**。每个服务的 controller 路径是
   `/user/auth/login` 这种带服务前缀的形式，而网关要求 `/api` 前缀，所以
   `ticket-common-web` 里的 `OpenApiConfig` 统一把第一个 server 设成 `/api`（相对路径，跟随页面 origin）。

## 服务直连端口不提供可用的 Swagger

各业务服务（user/program/trade/notification/pay/agent/admin）端口上虽然仍保留 springdoc 的 `/swagger-ui.html` 与 `/v3/api-docs`，但当前 `ticket-common-web` 的 `TicketRequestContextFilter` 会对所有非 `/actuator/**`、非内部路径的请求校验网关注入的 `X-Ticket-Gateway-Token`，所以直接打开 `http://localhost:8091/swagger-ui.html` 或直接请求服务会得到 403。统一使用网关 8080 的入口。

内部接口 `/internal/**` 没有网关路由，且由 `ServiceIdentityFilter` 校验 `X-Service-Token`；它不适合从浏览器或 Swagger 直接调试，请通过 Feign、`ticket-integration` 集成测试或带完整服务身份凭证的脚本验证。文档 spec 里保留的「直连本服务」server 仅用于描述接口，当前鉴权模型下浏览器直连也会 403。

## 怎么用

1. **浏览器/前端登录**：`POST /api/user/auth/browser-login`。成功后凭证写入 HttpOnly、SameSite=Lax、Path=/api 的 Cookie，响应体不返回 token；前端请求统一带 `credentials: 'include'`。页面登录态就是这个 Cookie，应用不读取、也不保存 token 到 localStorage。浏览器登录及携带 Cookie 的写请求要求 `Origin` 在 `BROWSER_ORIGINS` 中，否则 403。
2. **Swagger / 脚本登录**：`POST /api/user/auth/login`，请求体为 `{"account":"手机号或邮箱","password":"..."}`（旧字段 `mobile` 仍兼容；登录本身不需要图形验证码，验证码用于手机号注册）。从 `data.token` 取 JWT；脚本也可以放在 `Authorization: Bearer <token>` 或 `token` 请求头。
3. 点右上角 **Authorize**，粘贴 token 本身（不要带 `Bearer ` 前缀），确认。之后 Swagger 请求自动带 `Authorization: Bearer <token>`；不点 Authorize 时，公共接口（节目列表、地区、登录注册）照常可调，受保护接口返回 401。
4. Swagger UI 的 `persistAuthorization: true` 只影响文档页自己记住手工粘贴的授权；它不是应用登录态。旧的 `ticket_token` / `ticket_role` / `ticket_user` localStorage 键已不再保存登录信息，前端只在 401 时清理它们。文档调试请用 Bearer token；Cookie 方式的写请求因 Origin 白名单通常不适用于 Swagger 页面。

## 新增一个服务/接口

新增服务时三步：

1. **网关路由**（`ticket-services/ticket-gateway/src/main/resources/application.yml`）：
   复制一条 `api-docs-xxx`，`uri` 指向新服务、`Path=/api-docs/xxx/v3/api-docs` 和 `Method=GET`、`StripPrefix=2`。
2. **页面下拉框**（`ticket-gateway/src/main/resources/static/swagger-ui.html`）：
   在 `urls` 数组里追加一项 `{name, url: "/api-docs/xxx/v3/api-docs"}`。
3. **白名单**：`GET /api-docs/*/v3/api-docs` 已在 `JwtAuthGlobalFilter` 里放行，新服务不需要再改。

新增接口时，只要 controller 上有 `@Tag` / `@Operation` 就会自动出现在文档里；
没有注解也能看到路径和方法，但只有方法名，没有中文说明。

## 常见问题

| 现象 | 原因 |
|---|---|
| 页面空白、下拉框转圈 | 对应服务没启动，或没注册到 Eureka；看网关日志 `/api-docs/xxx` 是否 503 |
| 点 Try it out 后 403 | 请求被发到了服务直连端口（缺网关凭证），或 Cookie 写请求的 Origin 不在 `BROWSER_ORIGINS`。把 server 切回“统一网关（公共接口）”，并使用 `/login` 返回的 Bearer token |
| 下拉框能选，但所有请求 404 | 使用了服务直连地址或缺少 `/api` 前缀；请从统一网关入口请求 |
| 内部接口（`/internal/**`）无法调试 / 404 | 内部接口没有网关路由，且服务端口要求 `X-Service-Token`；请走 Feign/集成测试或服务身份凭证 |
| 浏览器登录 / Cookie 写请求 403 | `Origin` 不在 `BROWSER_ORIGINS`，或请求未携带 Origin。配置前端来源并保持同源部署 |
| 全部 401 | 没点 Authorize、token 过期（默认 120 分钟），或 Redis 会话已失效（登出、改密、禁用、过期） |
| 请求 429 | 命中网关限流规则，响应头 `Retry-After` 是等待秒数 |

## 还没做的（后续可选）

- 没有在 CI 里导出 `openapi.json` 做接口变更 diff。要做的话在 `tools/ci/` 加一个
  `springdoc-openapi-maven-plugin` 的导出步骤，把每个服务的 `target/openapi.json` 汇总到 `docs/api/`。
- `/internal/mcp/tools` 是需服务身份的内部调试路径，不能匿名访问；MCP 的正式入口是服务端口的 `/mcp`。
