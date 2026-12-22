# 部署与冒烟测试

## 1. 环境要求

| 软件 | 版本 | 说明 |
|---|---|---|
| JDK | 21+ | 编译目标 21；本机用 25 编译也可以（`--release 21`） |
| Maven | 3.9+ | 多模块构建 |
| Docker Desktop | 24+ | 含 Docker Compose v2 |
| 内存 | ≥ 16GB（3 节点 ES 建议） | 默认 16 个容器：9 个 Java 应用（eureka/gateway/user/program/trade/notification/pay/agent/admin）+ 7 个中间件（mysql/redis/rabbitmq/3 节点 elasticsearch/nacos）；Jaeger 可选 |

## 2. 目录与端口

| 服务 | 端口 | 数据库 |
|---|---|---|
| ticket-gateway | 8080 | — |
| ticket-user-service | 8091 | ticket_user（含原 base-data 的 d_area/d_channel） |
| ticket-program-service | 8083 | ticket_program |
| ticket-trade-service | 8084 | ticket_order_0 / ticket_order_1（订单分片 + 票务单表，原 order + ticket） |
| ticket-notification-service | 8089 | ticket_notification（站内信/通道投递/死信/用户偏好） |
| ticket-pay-service | 8085 | ticket_pay_0 / ticket_pay_1（分片） |
| ticket-agent-service | 8086 | ticket_agent（含内置 MCP 工具服务，`/mcp`） |
| ticket-admin-service | 10082 | ticket_admin（监控中心 + 限流规则，原 customize） |
| ticket-eureka-server | 8761 | — |
| Nacos | 8848（HTTP）/ 9848（gRPC） | 配置中心，standalone + 内嵌存储 |
| MySQL | 3306（容器内）/ 13306（宿主机） | 9 个库：user/program/agent/admin/notification + ticket_order_0/1 + ticket_pay_0/1；`single-db` 回退另用 ticket_order/ticket_pay |
| Redis | 6379（容器内）/ 26379（宿主机） | — |
| RabbitMQ | 5672（AMQP）/ 15672（management），容器内端口；宿主映射默认 127.0.0.1:5672 / 127.0.0.1:15672 | 仅通知中心；经典 RabbitMQ（`rabbitmq:4-management`） |

> 宿主机端口默认避开 3306/6379，是因为本机经常已有其它项目的 MySQL/Redis 占用。
> 需要改回时设置环境变量 `TICKET_MYSQL_HOST_PORT` / `TICKET_REDIS_HOST_PORT`
> 再执行 `docker compose -f docker/docker-compose.yml up -d`。容器之间始终用服务名 + 容器端口互通，不受影响。
>
> 支付服务默认以 `local` profile 启动（Compose 的 `PAY_PROFILES` 默认 `local`，本地脚本自动带 `local`），
> 只有该 profile 注册 Mock 渠道与 Mock 回调。支付宝渠道默认关闭；设置 `PAY_ALIPAY_ENABLED=true` 并配置
> `ALIPAY_*` 环境变量后会注册电脑网站支付渠道（沙箱网关默认）。本地演示默认仍走 Mock，真实沙箱步骤见
> [支付宝接入](alipay-integration.md)。

## 3. Docker 一键部署（推荐）

```powershell
cd E:\code\Ticket-System

# 首次：准备环境变量
copy docker\.env.example docker\.env
notepad docker\.env      # 填 MYSQL_ROOT_PASSWORD / MYSQL_PASSWORD / REDIS_PASSWORD / RABBITMQ_USER / RABBITMQ_PASSWORD / JWT_SECRET / DATA_KEY / TICKET_ID_HMAC_KEY / TICKET_QR_SIGNING_KEY / AI_API_KEY

# 打包 + 构建镜像 + 启动
.\docker\build-and-run.ps1
```

说明：

- MySQL 首次初始化时执行 `sql/` 根目录下的初始化文件。已有数据卷按「已有部署更新」处理（本项目允许重建数据库）。
- 业务账号 `ticket` 由 MySQL 官方镜像根据 `.env` 创建，`sql/07_grants.sql` 负责授权。
- 业务服务通过容器网络访问。默认只有网关对外监听，基础设施调试端口绑定 `127.0.0.1`。需要从宿主机调试服务时，叠加 `docker-compose.verify.yml` 使用回环端口。
- RabbitMQ 默认以 `.env` 的 `RABBITMQ_USER` / `RABBITMQ_PASSWORD` 启动；它是通知中心的异步依赖，不参与支付/出票/退款/改签主事务。通知中心与交易核心都声明主队列/死信队列拓扑（参数保持一致）。
- `build-and-run.ps1` 在 Nacos 就绪后会自动执行 `tools/nacos/seed-config.ps1`，
  把 `docker/nacos/config/` 下的默认配置发布到 Nacos（group=`ticket-system`）；
  Nacos 控制台：http://localhost:8848/nacos （演示环境未开鉴权，直接进入）。
  服务启动日志会打印 `[Nacos Config] 加载配置成功 ...` 表示已从配置中心拉到配置。

常用命令：

```powershell
docker compose -f docker/docker-compose.yml ps
docker compose -f docker/docker-compose.yml logs -f gateway
docker compose -f docker/docker-compose.yml logs -f trade-service
docker compose -f docker/docker-compose.yml logs -f notification-service
docker compose -f docker/docker-compose.yml restart trade-service
docker compose -f docker/docker-compose.yml down          # 停止，保留数据
```

## 已有部署更新

本次架构收敛（2026-12-19，见 [ADR-0003](adr/0003-service-consolidation.md)）把 12 个部署单元合并为 8 个，
并删除了 Kafka 与发件箱链路。`docker-compose.yml` 中的服务名、端口、Nacos dataId、数据库布局都发生变化：

- 原 `order-service` 与 `ticket-service` 合并为 `trade-service`（8084）；原 `base-data-service` 并入 `user-service`（8091）；
- 原 `mcp-server` 并入 `agent-service`（8086，`/mcp` 端点不变）；原 `customize-service` 并入 `admin-service`（10082）；
- Kafka 容器与 `order-create` / `order-paid` 主题、发件箱表 `d_order_event` / `d_order_paid_event` 已删除；
- 数据库：`ticket_base_data` 并入 `ticket_user`，`ticket_ticket` 票务单表并入 `ticket_order_0`（`!SINGLE` 规则），
  `ticket_customize` 改名为 `ticket_admin`，票务单表与订单分片表共享交易核心数据源。

> 后续通知中心（2026-12-19，[ADR-0004](adr/0004-notification-center.md)）：在 8 个单元基础上新增
> `ticket-notification-service`（8089）与 `ticket_notification` 库；新增 RabbitMQ 容器（`rabbitmq:4-management`）
> 和交易核心通知发件箱 `d_trade_notification_outbox`。这是通知副作用边界，不恢复被删除的 Kafka。
> 升级已有部署时还需：给 `docker/.env` 补 `RABBITMQ_USER` / `RABBITMQ_PASSWORD`；重建通知库并执行 `sql/08_ticket_notification.sql`
> （已有通知库则补执行 `sql/migrations/20261219-notification-preference.sql` 与
> `sql/migrations/20261219-notification-audit.sql`）；
> 在交易库/单库补 `d_trade_notification_outbox`；发布 `docker/nacos/config/ticket-notification-service.yml`；
> 启动 `rabbitmq` 与 `notification-service`（以及重新构建 trade 以写入通知 Outbox）。

> AI RAG/reranker 升级（2026-12-20）：
> - 已发布知识版本需重建到新的 `-cjk` ES 索引：`POST /api/agent/admin/knowledge/versions/{versionId}/reindex?reembed=false`；
>   否则应用启动后会出现 active 索引缺失 WARN，ES 检索会按既有链路降级。
> - 安装并校验 reranker 模型（`python tools/rag/download_reranker_model.py`），或显式关闭 CE 接受启发式回退。
> - 小语料/单实例部署可显式设置 `RAG_RETRIEVAL_MODE=memory` 使用内存 BM25 + 内存向量 + CE；默认 `es` 仍优先 ES。
> - 发布后检查 `GET /api/agent/observability/rag` 的 `rerankerActive`、`esIndexReady`、`indexMappingVersion`，
>   以及 Micrometer `rag.reranker.active` gauge；`/actuator/health` 默认不因 CE 缺模型置 DOWN。
> - 完整 checklist 见 [rag-reranker.md](rag-reranker.md) 第 9 节。

> 工具结果跨轮历史（2026-12-22，Phase2）：
> - 已有 `ticket_agent` 库执行 `sql/migrations/20261222-agent-tool-archive.sql`（幂等），新增长期归档表 `d_agent_tool_archive`；
>   新库由 `sql/05_ticket_agent.sql` 直接建表。
> - 设置环境变量 `AGENT_TOOL_ARCHIVE_KEY`（Base64 编码的 32 字节 AES-256-GCM 密钥）；未设置或非法时服务仍可启动，
>   但只保留脱敏归档，不写未脱敏密文。管理员解密方式见 §4.4。

### 1. 数据库处理（演示/本地环境可直接重建）

本仓库允许重建开发数据库，推荐直接重新初始化，避免旧表/旧库残留：

```powershell
Set-Location E:\code\Ticket-System
docker compose --env-file docker/.env -f docker/docker-compose.yml down --remove-orphans -v
docker compose --env-file docker/.env -f docker/docker-compose.yml up -d
```

`-v` 会删除 MySQL/Redis/ES/Nacos 数据卷；生产或其他需要保留数据的环境不要直接执行，应先备份并按下述映射迁移：

| 旧数据 | 新位置 |
|---|---|
| `ticket_base_data.d_area` / `d_channel` | `ticket_user.d_area` / `d_channel` |
| `ticket_ticket` 的 12 张单表（含 `d_ticket`、`d_ticket_quota_*`、`d_risk_*`、`d_ticket_verify_log`、`d_ticket_refund`、`d_ticket_change`） | `ticket_order_0` 同名表（仅 ds_0） |
| `ticket_customize.d_rate_limit_rule` | `ticket_admin.d_rate_limit_rule` |
| `d_order_event` / `d_order_paid_event`（各分片） | 不再使用，迁移前确认无待处理任务后可丢弃 |
| 原 `ticket_order_*` / `ticket_pay_*` 分片表 | 结构不变；`sql/03_ticket_trade.sql` 已包含票务单表与删除旧发件箱表；通知发件箱 `d_trade_notification_outbox` 为新增单表 |
| `ticket_notification` 库（站内信/投递/死信/偏好/审计） | 新库执行 `sql/08_ticket_notification.sql`；已有通知库执行 `sql/migrations/20261219-notification-preference.sql` 与 `sql/migrations/20261219-notification-audit.sql` 补齐偏好和审计表；确认 `sql/07_grants.sql` 已授权业务账号 |
| 交易库通知发件箱 | `d_trade_notification_outbox` 位于 `ticket_order_0`（`ds_0` 单表）或单库 `ticket_order`；由 `sql/03_ticket_trade.sql` / `sql/single-db/04_ticket_order.sql` 创建 |

若必须保留已有数据，先停掉全部应用容器，按上表用 `INSERT ... SELECT` / 导出导入完成迁移，再执行
`sql/01_ticket_user.sql`、`sql/03_ticket_trade.sql`、`sql/06_ticket_admin.sql` 中缺失的建表语句并核对分片表。
`sql/migrations/` 下 2026-12-19 之前的脚本是旧版本增量升级记录，不覆盖 2026-12-19 的库合并和通知库新增，不能替代上面的迁移；
通知中心新增的用户偏好表和管理审计表可分别使用 `20261219-notification-preference.sql`、`20261219-notification-audit.sql` 在已有通知库上幂等补齐。
升级支付库（已有数据）时还需执行 `sql/migrations/20261219-pay-alipay-query-sharded.sql`（分片）或
`20261219-pay-alipay-query-single-db.sql`（单库），为支付宝查单补偿补充 `next_query_time`、`query_count` 列和 `idx_alipay_query` 索引。
渠道对账新增单表 `d_pay_channel_reconcile_batch`、`d_pay_channel_reconcile_finding`（`ds_0`），已有库执行
`sql/migrations/20261220-pay-channel-reconcile-sharded.sql`（分片）或
`20261220-pay-channel-reconcile-single-db.sql`（单库）；分片环境需保留支付服务配置中的 `single-tables` 两项单表映射。
AI 知识库版本化新增 `d_knowledge_version`、`d_knowledge_document`、`d_knowledge_chunk`（`ticket_agent`），
已有库执行 `sql/migrations/20261220-agent-knowledge.sql`；全新安装已由 `sql/05_ticket_agent.sql` 直接包含。
从旧单节点 ES 数据卷切换为 3 节点集群时，先备份/迁移数据或重建演示数据卷，再通过知识库管理端重新发布/重建索引。
改签补差价/退差价新增支付业务类型、退款聚合拆分、订单净实付与改签结算字段，已有库按部署形态执行
`sql/migrations/20261220-change-settlement-sharded.sql` 或 `20261220-change-settlement-single-db.sql`；
这些迁移脚本使用 `ALTER TABLE ... ADD COLUMN`，**非幂等，只能执行一次**（全新安装已由基础脚本包含）。

### 2. 打包并替换应用容器

Docker 镜像从每个应用的 `target/` 复制 JAR。仅执行 `docker compose restart` 会重新启动现有容器中的旧 JAR。沿用现有 `docker/.env`，并删除旧服务名（order-service/ticket-service/base-data-service/mcp-server/customize-service）的容器与镜像引用。

```powershell
Set-Location E:\code\Ticket-System
.\tools\use-java21.ps1
mvn -B -ntp -DskipTests package
# 服务身份：重新生成后只保留 gateway/trade/pay/agent 的密钥（旧 order/ticket 密钥不再被信任；通知服务只需公钥）
java ticket-framework/ticket-common-core/src/main/java/com/ticket/common/core/util/ServiceIdentityKeys.java .service-identities
$ticketApps = 'rabbitmq','gateway','user-service','program-service','trade-service','notification-service','pay-service','agent-service','admin-service'
docker compose --env-file docker/.env -f docker/docker-compose.yml up -d --build --remove-orphans --force-recreate $ticketApps
docker compose --env-file docker/.env -f docker/docker-compose.yml ps
```

`admin-service` 启动后会从 MySQL 重新发布限流规则，网关随后热加载。使用默认规则时，节目列表响应应包含 `X-RateLimit-Limit: 1200`。部署自定义额度时，以管理端配置为准。

```powershell
curl.exe -si "http://localhost:8080/api/program/programs?page=1&size=10" | Select-String 'HTTP/|X-RateLimit-Limit'
```

Nacos 中的旧 dataId（ticket-order-service.yml、ticket-ticket-service.yml、ticket-base-data-service.yml、ticket-mcp-server.yml、ticket-customize-service.yml）可以删除；新默认配置由 `tools/nacos/seed-config.ps1` 发布（新增 `ticket-trade-service.yml`、`ticket-notification-service.yml`）。旧应用容器在 `down --remove-orphans` 或上面的 `--remove-orphans` 中清理。

### 3. 刷新前端

前端与对外接口未变；如之前没有启动 Vite，仍需在 `frontend/` 执行 `npm install` 后 `npm run dev`；静态部署使用 `npm run build` 发布新的 `frontend/dist/`。

2026-12-19 之前的历史迁移记录（2026-12-12 / 2026-12-18 等）已不适用于当前库布局，需要追溯旧版本升级时请查看对应 Git 提交中的 `sql/migrations/` 与旧文档；当前版本以本节和 `sql/` 根目录初始化脚本为准。

## 浏览器会话和监控

浏览器使用 `POST /api/user/auth/browser-login`（写入 HttpOnly、SameSite=Lax、Path=/api 的 Cookie），刷新时读取 `GET /api/user/me`。通过 `POST /api/user/auth/logout` 撤销当前会话。本人可用 `PUT /api/user/me/password`（`oldPassword`、`newPassword`）改密。管理员可用 `PUT /api/user/admin/users/{userId}/status`（`enabled`）禁用或恢复普通用户。改密和禁用会撤销该用户的全部会话。浏览器登录与携带 Cookie 的写请求会校验 `Origin`，来源必须出现在 `BROWSER_ORIGINS` 中，否则返回 403；脚本/自动化工具继续使用 `/login` 返回的 Bearer token。

前端和网关推荐同源部署。管理员可从前端监控入口进入，页面与监控 API 均在 `/api/admin/monitor/`。Webhook 失败批次会重试。如果发送结果未知，接收方可能收到重复通知。

## 4. 本地开发部署（不使用 Docker）

1. 启动 MySQL 8.4、Redis 7.4 与 RabbitMQ 4（或复用已有实例；RabbitMQ 可用 `docker compose -f docker/docker-compose.yml up -d rabbitmq` 启动，账号与 `docker/.env` 一致）。首次安装执行 `sql/` 根目录的 01~08 初始化脚本（**推荐在空库上执行**；本次架构收敛改变了库布局，已有库请按「已有部署更新」迁移或重建）；
`03_ticket_trade.sql` 创建**交易核心分片库** `ticket_order_0/1`（订单分片表 + 票务单表 + 通知发件箱），`04_ticket_pay.sql` 创建支付分片库；`01_ticket_user.sql` 含用户与地区/渠道，`06_ticket_admin.sql` 建运维库，`08_ticket_notification.sql` 创建通知库（站内信/投递/死信/偏好）；`single-db` 回退 profile 使用 `ticket_order` / `ticket_pay` 单库，建表脚本在 `sql/single-db/`（`04_ticket_order.sql` 为交易/票务/通知发件箱单库表、`05_ticket_pay.sql` 为支付单库表）；
2. 启动 Nacos 配置中心（可选，但不启动时服务只能用本地配置运行）：
   - Docker：`docker compose -f docker/docker-compose.yml up -d nacos`
   - 或复用本机已有 Nacos（standalone），默认地址 `http://localhost:8848`；
   - 首次启动后发布默认配置：`powershell -File tools\nacos\seed-config.ps1`；
   - 服务端地址通过 `NACOS_SERVER_ADDR` 注入，默认值就是 `127.0.0.1:8848`。

3. 准备服务身份密钥并安装本地依赖。服务是按模块 `spring-boot:run` 单独启动的，框架和 API 模块必须先装进本地仓库；手动启动还要配置 RSA 服务身份（详见 [4.3 服务身份与链路追踪](#43-服务身份与链路追踪)，`docker\start-local.ps1` 会自动完成这两步）：

```powershell
# 在仓库根目录生成/复用服务身份密钥，然后安装本地依赖
java ticket-framework/ticket-common-core/src/main/java/com/ticket/common/core/util/ServiceIdentityKeys.java .service-identities
mvn -B -DskipTests install
```

4. 按顺序启动（每个服务一个终端，共 9 个进程：eureka + gateway/user/program/trade/notification/pay/agent/admin）。每个终端先执行：

```powershell
. .\tools\local-env.ps1
$env:TICKET_SERVICE_IDENTITY_PUBLIC_KEYS = (Resolve-Path .service-identities/public).Path
```

仅 gateway/trade/pay/agent 的终端再设置各自私钥（其他服务不要设置）：

```powershell
# 以网关为例；trade/pay/agent 换成对应文件名（trade 使用 ticket-trade-service.key）
$env:TICKET_SERVICE_IDENTITY_PRIVATE_KEY = (Resolve-Path .service-identities/private/ticket-gateway.key).Path
```

每个服务一个终端，依次启动：

```powershell
# 1) 注册中心
mvn -q -pl ticket-services/ticket-eureka-server spring-boot:run
# 2) 网关与业务服务（分别开终端）
mvn -q -pl ticket-services/ticket-gateway spring-boot:run
mvn -q -pl ticket-services/ticket-user-service spring-boot:run
mvn -q -pl ticket-services/ticket-program-service spring-boot:run
mvn -q -pl ticket-services/ticket-trade-service spring-boot:run
# 通知中心：只需要公钥验签网关令牌，不需要私钥
mvn -q -pl ticket-services/ticket-notification-service spring-boot:run
# 支付服务必须带 local（或 test）profile 才注册 Mock 渠道与回调
mvn -q -pl ticket-services/ticket-pay-service -Dspring-boot.run.profiles=local spring-boot:run
mvn -q -pl ticket-services/ticket-agent-service spring-boot:run
mvn -q -pl ticket-services/ticket-admin-service spring-boot:run
```

> `MYSQL_PASSWORD`、`JWT_SECRET`、`DATA_KEY`、`TICKET_ID_HMAC_KEY`、`TICKET_QR_SIGNING_KEY`、`RABBITMQ_PASSWORD` 是本地脚本校验的必填项，其余变量在 `docker\.env` 里都有默认值（通知中心 RabbitMQ 连接读 `RABBITMQ_HOST/PORT/USER/PASSWORD/VHOST`）；
> `BROWSER_ORIGINS` 本地默认 `http://localhost:5173,http://127.0.0.1:5173`，`SESSION_COOKIE_SECURE` 本地默认 `false`。
> 建议直接使用 `.\docker\start-local.ps1`，它会读取 `docker\.env`、生成并注入身份密钥、自动安装依赖并轮询健康状态；
> 手动赋值时值必须用单引号，否则会报「无法将“xxx”项识别为 cmdlet」，变量根本没设上。

5. 验证注册：打开 http://localhost:8761 ，应看到 `TICKET-*` 服务全部 UP。

访问入口：

| 地址 | 说明 |
|---|---|
| http://localhost:8080 | 网关（根路径 302 到 `/swagger-ui.html`；Swagger UI 静态页面由网关托管） |
| http://localhost:8080/swagger-ui.html | 统一接口文档（全服务聚合） |
| http://localhost:5173 | 前端 UI（`cd frontend; npm run dev`，`/api` 代理到 8080） |
| http://localhost:8080/api/admin/monitor/index.html | 监控中心页面（仅 ADMIN；页面与 API 均走网关） |
| http://localhost:8080/api/notification/admin/index.html | 通知运维台（死信、失败投递、管理审计与保留清理，仅 ADMIN；页面经网关同源访问） |
| http://127.0.0.1:15672 | RabbitMQ management（账号为 `RABBITMQ_USER` / `RABBITMQ_PASSWORD`，仅本机监听） |

> 业务服务端口（8091/8083/8084/8089/8085/8086/10082）对所有非 `/actuator/**` 请求校验网关注入的
> `X-Ticket-Gateway-Token`，直接打开 `http://localhost:8083/swagger-ui.html` 或直接调用业务接口会得到 403；
> 调试统一经网关 8080。内部 `/internal/**` 没有网关路由，需带服务身份 `X-Service-Token`。

### 4.1 分库分表（默认开启）

订单与支付服务默认就是分片模式：启动日志里会出现

```text
ShardingSphere 分库分表已启用：2 个物理库 × 每逻辑表 4 张分表，绑定组 -
逻辑表 d_order → d_order_0..3 ，分片列 user_id,order_number
```

- 打开 SQL 日志：`$env:SHARDING_SQL_SHOW='true'`，可在控制台看到 `Actual SQL: ds_1 ::: INSERT INTO d_order_1 ...` 这样的路由结果；
- 回退单库对比排查：`--spring.profiles.active=single-db`（交易核心与支付分别使用 `ticket_order` / `ticket_pay` 单库；先执行 `sql/single-db/04_ticket_order.sql` 与 `05_ticket_pay.sql`）；
- 自检分片分布：

```sql
SELECT 'ds_0.d_order_1' AS shard, COUNT(*) FROM ticket_order_0.d_order_1
UNION ALL SELECT 'ds_1.d_order_1', COUNT(*) FROM ticket_order_1.d_order_1;
```

- 分布规则：`user_id % 4` 决定表号，`(user_id / 4) % 2` 决定库号；订单号末 4 位是 `user_id % 10000`，
  所以按订单号查询与按用户查询命中同一个分片。

### 4.2 配置中心（Nacos）

服务通过 Spring Boot ConfigData 扩展点接入 Nacos，写法与 Spring Cloud Alibaba 一致
（决策背景见 [ADR-0002](adr/0002-nacos-config-center.md)）：

```yaml
spring:
  config:
    import:
      - optional:nacos:ticket-common.yml?group=ticket-system
      - optional:nacos:${spring.application.name}.yml?group=ticket-system
  cloud:
    nacos:
      config:
        server-addr: ${NACOS_SERVER_ADDR:127.0.0.1:8848}
        group: ticket-system
        # remote：Nacos 覆盖本地 application.yml；local：本地优先（联调时用）
        preference: remote
```

- **dataId / group 约定**：`dataId=<服务名>.yml`，group 固定 `ticket-system`；
  所有服务先加载 `ticket-common.yml`，再加载自己的 `<服务名>.yml`；
- **优先级**：`preference=remote`（默认）表示 Nacos 覆盖本地 `application.yml` 的同名键，
  本地 yml 是“配置中心不可用时的默认值”。本地联调想临时压过远端，设 `NACOS_CONFIG_PREFERENCE=local`；
- **默认配置版本化**：`docker/nacos/config/*.yml` 是默认配置的 source of truth；
  改完执行 `powershell -File tools\nacos\seed-config.ps1` 发布（可反复执行，覆盖同名 dataId）；
- **启动日志**：`[Nacos Config] 加载配置成功 NacosConfig[dataId=..., group=...]，共 N 项，热更新=true`；
- **热更新**：在 Nacos 控制台改完发布 → 服务日志出现
  `[Nacos Config] 配置已热更新 dataId=..., group=..., 变更键=[...]`；
  `@ConfigurationProperties` 绑定会自动重新绑定，`@RefreshScope` bean 同步刷新；
- **降级**：import 都带 `optional:`，Nacos 不可用时只记 WARN，服务用本地配置正常启动；
  此时**本次启动不会注册热更新监听**（避免 Nacos 客户端空转重试刷 ERROR），Nacos 恢复后需重启服务；
- **排查配置来源**：服务默认只暴露 `health,info,metrics`，`/actuator/env` 并未开放；需要排查时在启动参数追加
  `--management.endpoints.web.exposure.include=health,info,metrics,env --management.endpoint.env.show-values=always`，
  再查看 `/actuator/env` 里的 `nacos-ticket-system-<dataId>` 属性源及其键值（生产不要长期暴露）；
- **什么不该放 Nacos**：密码/密钥/令牌（`JWT_SECRET`、服务身份私钥、`DATA_KEY`、`AI_API_KEY`、
  渠道私钥等）继续走环境变量，配置中心只放可调参数；生产请开启 Nacos 鉴权并收紧权限。

验证热更新（本机示例）：

```powershell
# 1) 在 Nacos 控制台修改某个 dataId 并发布，例如 ticket-admin-service.yml 的 ticket.admin.check-interval-ms
# 2) 看服务日志里的加载与热更新记录
Select-String -Path logs\*.log -Pattern 'Nacos Config' | Select-Object -Last 10
```

### 4.3 服务身份与链路追踪

项目使用 RSA 服务凭证。内部 Feign 调用验证服务签名和接收方，网关转发凭证额外绑定方法和下游路径。业务服务从网关凭证恢复用户和会话信息。浏览器通过 HttpOnly Cookie 登录，自动化工具继续使用 Bearer。

`docker/build-and-run.ps1` 和 `docker/start-local.ps1` 会在 `.service-identities/` 生成本地密钥。手动启动时在仓库根目录执行以下命令。

```powershell
java ticket-framework/ticket-common-core/src/main/java/com/ticket/common/core/util/ServiceIdentityKeys.java .service-identities
$env:TICKET_SERVICE_IDENTITY_PUBLIC_KEYS = (Resolve-Path .service-identities/public).Path
# 在每个签发服务自己的终端或 IDEA 启动配置设置，以下为订单服务示例。
$env:TICKET_SERVICE_IDENTITY_PRIVATE_KEY = (Resolve-Path .service-identities/private/ticket-trade-service.key).Path
```

用户、节目、交易核心、支付、通知中心、Agent 和运维台加载公钥目录。网关、交易核心、支付和 Agent 只挂载各自的私钥（原 order/ticket 密钥已合并为 `ticket-trade-service`；通知中心只验签、不需要私钥）。部署时先生成网关密钥对并分发公钥，随后协调发布网关、业务服务和前端。服务身份密钥只影响网关/服务间凭证，不影响已签发的用户 JWT；只有轮换 `JWT_SECRET` 时用户才需要重新登录。

网关和业务服务通过 HTTP `traceparent` 传播上下文（旧 Kafka 已移除）。库存确认与释放任务、支付和退款通知会保存上下文，重试时恢复原链路。通知事件经 RabbitMQ 投递的链路当前不携带 `traceparent`，通知侧以 `eventId`、日志和 Micrometer 指标观测；拿到响应头 `X-Trace-Id` 后，可在 Jaeger 按 trace ID 查看交易主链。

在 Compose 的 `docker/.env` 中设置 `TRACING_EXPORT_ENABLED=true`，用 `docker compose --env-file docker/.env -f docker/docker-compose.yml --profile tracing up -d` 启动 Jaeger 及服务。UI 地址是 `http://127.0.0.1:16686`。默认采样率为 10%，联调时可设 `TRACING_SAMPLE_RATE=1`。已有 OTLP 收集器时，设置 `TRACING_OTLP_ENDPOINT` 指向其 HTTP traces 端点。

### 4.4 工具结果归档与管理员解密

跨轮工具结果历史分两层存储：Redis 保存脱敏详情与最近索引，默认保留 24 小时；MySQL `ticket_agent.d_agent_tool_archive`
保存脱敏详情和 AES-256-GCM 加密的未脱敏原文，默认保留 30 天（每日清理过期记录）。两者可分别用
`TICKET_AI_TOOL_HISTORY_REDIS_TTL_HOURS` / `TICKET_AI_TOOL_HISTORY_MYSQL_RETENTION_DAYS` 调整。MySQL/Redis 归档失败只记录告警和指标，不阻断当前工具调用和回答。

- 迁移：已有 `ticket_agent` 库执行 `sql/migrations/20261222-agent-tool-archive.sql`（幂等）；新库由 `sql/05_ticket_agent.sql` 直接建表。
- 密钥：`AGENT_TOOL_ARCHIVE_KEY` 为 Base64 编码的 32 字节密钥，只通过环境变量注入，必须与 agent-service 归档时一致。
  未配置或格式非法时服务仍可启动，但只保留脱敏归档（`encrypted_raw_payload` 为空）；轮换密钥后旧密文无法解密，需要保留旧密钥或按运维流程处理。
- 可见范围：模型和前端只读取脱敏内容，看不到未脱敏原文；管理员只在运维终端手工解密，不提供 HTTP 接口。

管理员解密（普通用户无需使用）：

```powershell
# 在仓库根目录执行；密码和密钥只放环境变量，不要写进脚本或提交
. .\tools\local-env.ps1                    # 从 docker\.env 注入，需先在其中填写 AGENT_TOOL_ARCHIVE_KEY
$env:MYSQL_HOST = '127.0.0.1'
$env:MYSQL_PORT = '13306'                  # Docker Compose 宿主机映射端口（默认 13306）；直连本机 MySQL 用 3306

# 按 handle 输出未脱敏原文到标准输出；--help 查看环境变量与退出码
.\tools\agent\decrypt-tool-archive.ps1 <handle>
```

脚本自动查找 `%USERPROFILE%\.m2\repository\com\mysql\mysql-connector-j\` 下最新版本的驱动 jar，用 JDK 21 运行
`tools/agent/ToolArchiveAdmin.java`；缺少 `java`、驱动或环境变量时给出中文提示并返回非零退出码，不打印密码和密钥。
也可在仓库根目录直接运行 `java --class-path <mysql-connector-j.jar> tools/agent/ToolArchiveAdmin.java <handle>`。
退出码：0 成功、2 用法错误、3 配置缺失/非法、4 查无记录、5 记录无加密原文、6 解密失败、7 数据库访问失败。

## 5. 环境变量

> 本地脚本（`start-local.ps1` / `local-env.ps1`）校验 `MYSQL_PASSWORD`、`JWT_SECRET`、`DATA_KEY`、`TICKET_ID_HMAC_KEY`、`TICKET_QR_SIGNING_KEY`、`RABBITMQ_PASSWORD` 六个必填项；
> 其余变量有默认值或按需覆盖。Compose 使用的变量在 `docker/.env` 中设置。

| 变量 | 必填 | 说明 |
|---|---|---|
| MYSQL_ROOT_PASSWORD | Docker 部署 | MySQL root 密码（仅供容器初始化/健康检查） |
| MYSQL_DATABASE | Docker 部署 | MySQL 容器创建的初始库名（默认 `ticket_user`；业务库由 `sql/` 脚本各自创建） |
| MYSQL_USER / MYSQL_PASSWORD | 是（MYSQL_PASSWORD） | 业务账号，默认 `ticket` |
| MYSQL_HOST / MYSQL_PORT | 否 | 默认 127.0.0.1:3306（容器内 mysql:3306） |
| TICKET_MYSQL_HOST_PORT / TICKET_REDIS_HOST_PORT / TICKET_RABBITMQ_HOST_PORT / TICKET_RABBITMQ_MANAGEMENT_HOST_PORT | 否 | Compose 宿主机映射端口，默认 13306 / 26379 / 5672 / 15672 |
| REDIS_HOST / REDIS_PORT / REDIS_PASSWORD | 否 | 默认 127.0.0.1:6379；本机 Redis 无密码时留空 |
| RABBITMQ_USER / RABBITMQ_PASSWORD | 是（RABBITMQ_PASSWORD） | RabbitMQ 账号密码；Compose 同时用于创建 broker 用户，服务经 `RABBITMQ_HOST/PORT/USER/PASSWORD/VHOST` 连接 |
| RABBITMQ_HOST / RABBITMQ_PORT / RABBITMQ_VHOST | 否 | 默认 127.0.0.1:5672 / `/`；容器内主机名为 `rabbitmq` |
| NOTIFICATION_* | 否 | 通知消费重试、投递并发/超时/熔断、Mock 延迟、SSE 超时/心跳/Redis 频道、重放确认超时、数据保留期/清理 cron 等可调参数；默认值见 `ticket-notification-service/src/main/resources/application.yml` 与 `docker/nacos/config/ticket-notification-service.yml` |
| SHARDING_SQL_SHOW | 否 | 默认 false；设为 true 打印 ShardingSphere 实际路由 SQL |
| ORDER_TIMEOUT_MINUTES / ORDER_DELAY_SCAN_BATCH | 否 | 未支付订单自动关单时长/每轮到期扫描条数，默认 10 分钟 / 100 |
| ELASTICSEARCH_URIS | 否 | ES 地址；program-service 默认 `http://localhost:9200`（Docker 内 `http://elasticsearch:9200`）；agent-service 配置逗号分隔多节点（Compose 默认 `http://elasticsearch:9200,http://elasticsearch-2:9200,http://elasticsearch-3:9200`） |
| PROGRAM_ES_ENABLED | 否 | 默认 true；设为 false 时节目搜索全部走 MySQL |
| PROGRAM_ES_INDEX / PROGRAM_ES_REINDEX_ON_STARTUP | 否 | 索引名（默认 ticket_program）/ 启动是否全量重建（默认 true） |
| JWT_SECRET | 是 | ≥32 位随机串 |
| JWT_EXPIRE_MINUTES | 否 | 默认 120 |
| DATA_KEY | 是（user-service） | AES-GCM 密钥，Base64 32 字节；缺失或非法时 user-service 拒绝启动。升级使用原密钥 |
| TICKET_ID_HMAC_KEY | 是（trade-service） | 购票人证件哈希密钥，至少 32 字符；泄露后需轮换并接受历史额度/黑名单哈希不可复用 |
| TICKET_QR_SIGNING_KEY | 是（trade-service） | 电子票二维码 HMAC 签名密钥，至少 32 字符；轮换会使旧二维码全部失效 |
| TICKET_SERVICE_IDENTITY_PUBLIC_KEYS | 内部接口接收服务 | 可信服务的 RSA 公钥目录 |
| TICKET_SERVICE_IDENTITY_PRIVATE_KEY | gateway、trade、pay、agent | 本服务 RSA 私钥文件（trade 使用 `ticket-trade-service.key`）；通知中心只需公钥，不配置私钥 |
| BROWSER_ORIGINS | 浏览器部署 | 逗号分隔的完整来源，用于 CORS、浏览器登录和 Cookie 写请求的 Origin 校验；本地脚本默认 `http://localhost:5173,http://127.0.0.1:5173`，生产填前端 HTTPS 来源 |
| SESSION_COOKIE_SECURE | 否 | 默认 `true`；本地脚本默认 `false`。本机 HTTP 调试时需为 false |
| TRUSTED_IP_PROXIES | 否 | 默认为空，直接使用连接对端 IP。反向代理部署时填直接代理 IP，代理必须覆盖 `X-Forwarded-For` 并只写入单个客户端地址 |
| PAY_PROFILES | Compose 专有 | 默认 `local`，仅 `local`/`test` 注册 Mock 渠道与 Mock 回调；支付宝渠道由独立开关控制，不受 profile 影响 |
| PAY_DEFAULT_CHANNEL | 否 | 默认 `MOCK`；支付请求未显式指定 channel 时使用 |
| PAY_ALIPAY_ENABLED | 否 | 默认 false；开启后注册 `AlipayPaymentChannel`（page.pay/查单/退款/退款查询/回调验签），缺少密钥或回调地址会在启动期明确失败 |
| ALIPAY_APP_ID / ALIPAY_PRIVATE_KEY / ALIPAY_PUBLIC_KEY / ALIPAY_NOTIFY_URL / ALIPAY_RETURN_URL / ALIPAY_GATEWAY_URL | 开启支付宝时必填 | 支付宝沙箱/生产应用凭据与回调地址，只走环境变量；私钥为 PKCS8 Base64，公钥为 X509 Base64；默认沙箱网关 `https://openapi-sandbox.dl.alipaydev.com/gateway.do`；详见 [支付宝接入](alipay-integration.md) |
| PAY_CHANNEL_RECONCILE_ENABLED / PAY_CHANNEL_RECONCILE_CHANNEL / PAY_CHANNEL_RECONCILE_CRON | 否 | 渠道对账定时任务开关、渠道（默认 `ALIPAY`）与 cron（默认每日 02:20 对前一自然日）；达到扫描上限或账单降级见对账批次 |
| PAY_CHANNEL_RECONCILE_MAX_SCAN / PAY_CHANNEL_RECONCILE_MAX_WINDOW_DAYS / ALIPAY_BILL_MAX_BYTES | 否 | 单次扫描上限（默认 5000）、手动窗口最大天数（默认 7）、支付宝账单压缩包大小上限（默认 20MB） |
| TICKET_CHANGE_PAY_TIMEOUT_SECONDS | 否 | 改签补款等待支付超时秒数，默认 600（10 分钟）；超时自动撤销并恢复原票，迟到支付自动退款 |
| NOTIFICATION_EMAIL_PROVIDER | 否 | 默认 `mock`；`smtp` 时注册 SMTP 邮件渠道，同一时刻只注册一个 EMAIL Bean |
| NOTIFICATION_EMAIL_FROM / NOTIFICATION_EMAIL_FROM_NAME | 否 | SMTP 发件人地址与显示名，默认 `no-reply@tickets.local` / `Ticket System` |
| NOTIFICATION_MAIL_HOST / PORT / USERNAME / PASSWORD / SMTP_AUTH / SMTP_STARTTLS | `provider=smtp` 时 Host 必填 | SMTP 服务器与凭据，只走环境变量；连接/读写超时默认 5 秒，与投递 send-timeout 对齐；SMTP 测试使用 MailHog + Toxiproxy，命令见 `ticket-notification-service` 的 `SmtpNotificationIT` |
| GATEWAY_RATE_LIMIT_* / GATEWAY_SIGNATURE_ENABLED | 否 | 网关限流开关、fail-open、默认及分规则额度、验签开关；详见 `ticket-gateway/src/main/resources/application.yml` 与 Nacos `ticket-gateway.yml`。渠道验签当前仅为预留能力，仓库无 `/api/open/**` 控制器/路由 |
| ADMIN_ALERT_WEBHOOK | 否 | 监控中心告警 webhook（钉钉/企业微信）；留空时只打日志 |
| TRACING_EXPORT_ENABLED / TRACING_OTLP_ENDPOINT / TRACING_SAMPLE_RATE | 否 | Compose 的 OTLP 导出开关、HTTP 地址、采样比例 |
| AI_BASE_URL / AI_API_KEY / AI_MODEL | agent 服务 | 默认模型（DeepSeek）的 OpenAI 兼容接口；不配置时服务可启动，规则助手离线回答，其它助手返回未配置提示 |
| AI_DEFAULT_MODEL | 否 | 默认模型 id，默认 `deepseek-chat` |
| QWEN_BASE_URL / QWEN_API_KEY / QWEN_MODEL | 否 | 第二个可切换模型（千问），不配 Key 时该模型标记为不可用 |
| RAG_VERSION | 否 | `2`（默认）向量+关键词混合检索；`1` 纯关键词 |
| RAG_TOP_K / RAG_RRF_K / RAG_RERANK | 否 | 送模型的片段数 / RRF 常数 / 是否重排，默认 3 / 60 / true |
| EMBEDDING_PROVIDER | 否 | `openai`（默认，OpenAI 兼容 `/v1/embeddings`，支持本机 Ollama）/ `local`（本地哈希向量，离线降级） |
| EMBEDDING_BASE_URL / EMBEDDING_API_KEY / EMBEDDING_MODEL / EMBEDDING_DIMENSIONS | 否 | 默认 `http://localhost:11434/v1`、空（Ollama 不校验）、`qwen3-embedding:0.6b`、`1024`；远程不可用时回退本地哈希与关键词 |
| EMBEDDING_TIMEOUT_MS / EMBEDDING_QUERY_CACHE_* / EMBEDDING_CIRCUIT_* | 否 | 查询 embedding 超时（默认 5000ms）、查询向量缓存（默认开启、60 分钟、10000 条，仅非 PII）、按模型熔断（默认 3 次/30s）；失败后退化关键词 |
| RAG_KNOWLEDGE_VERSION_POLL_MS / RAG_ES_INDEX_PREFIX / RAG_SNAPSHOT_TTL_DAYS | 否 | 多实例 active 版本轮询（默认 2000ms）、ES 索引前缀 `ticket-knowledge`、Redis 快照保留天数 30 |
| RAG_GUARD_* / ANSWER_JUDGE_* / EVIDENCE_CHECK_MODE / ANSWER_JUDGE_EVIDENCE_FIDELITY_ENABLED | 否 | 检索门槛、生成后裁判与确定性证据检查（`off/shadow/enforce`，默认 `shadow`）。`ANSWER_JUDGE_EVIDENCE_FIDELITY_ENABLED` 默认 `true`，开启本地工具 JSON 契约、证据无损去空白和裁判优先级裁剪。普通裁判支持 `judge-model`、`judge-fallback-models` 与独立熔断；`independent-judge-model` 必须配置且不同于回答模型，高风险（工具调用）在 `enforce` 下缺失/失败 fail-closed |
| AGENT_TOOL_ARCHIVE_KEY | 否（启用未脱敏原文归档时需要） | 工具结果未脱敏原文的 AES-256-GCM 密钥，Base64 编码 32 字节，只走环境变量。未配置或非法时不写未脱敏密文、仅保留脱敏归档，不影响服务启动和工具调用；轮换后旧密文需用旧密钥解密 |
| TICKET_AI_TOOL_HISTORY_* | 否 | 跨轮工具结果历史：启用开关、Redis 短期详情/索引 TTL（默认 24 小时）、MySQL 归档保留天数（默认 30 天）、索引上限、详情字符上限与清理 cron；默认值见 `ticket-agent-service` 的 `application.yml` 与 Nacos 配置 |
| MCP_SERVER_URL | 否 | agent 连接的 MCP Server 地址，默认 `http://localhost:8086`（MCP 服务端已内置在 agent 同进程） |
| EUREKA_URL | 否 | 默认 http://localhost:8761/eureka/ |
| NACOS_SERVER_ADDR | 否 | 配置中心地址，默认 `127.0.0.1:8848`（容器内 `nacos:8848`）；不可用时服务降级用本地配置启动 |
| NACOS_NAMESPACE / NACOS_USERNAME / NACOS_PASSWORD | 否 | Nacos 命名空间与鉴权账号；演示环境未开鉴权，留空即可 |
| NACOS_CONFIG_PREFERENCE | 否 | `remote`（默认，Nacos 覆盖本地）/ `local`（本地优先，联调用） |
| NACOS_CONFIG_REFRESH_ENABLED | 否 | 默认 true；设 false 则只在启动时拉取一次，不监听变更 |
| NACOS_CONFIG_TIMEOUT_MS | 否 | 单次拉取配置超时（毫秒），默认 3000 |
| TICKET_WORKER_ID | Docker 部署 | 每个实例唯一，compose 已分配 |

> 上表是部署/排错最常调整的变量；其余可调项（管理端巡检查询、MCP、缓存、RAG/Embedding 等）见各服务 `application.yml` 与 `docker/nacos/config/*.yml`（Nacos 覆盖本地同名键）。

生成密钥示例（PowerShell）：

```powershell
$chars='ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'
-join (1..48 | ForEach-Object { $chars[(Get-Random -Maximum $chars.Length)] })
```

## 6. 冒烟测试（PowerShell）

> 以下命令假定网关地址 `http://localhost:8080`。返回体统一为 `{code,message,data,traceId}`，`code=0` 表示成功。

### 6.1 登录

```powershell
$body = @{ account='13900000000'; password='123456' } | ConvertTo-Json
$login = Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/user/auth/login' -ContentType 'application/json' -Body $body
$token = $login.data.token
$headers = @{ Authorization = "Bearer $token" }
$login
```

`account` 支持手机号或邮箱（旧字段 `mobile` 仍兼容）。浏览器/前端应使用 `POST /api/user/auth/browser-login`，凭证写入 HttpOnly Cookie 且响应体不返回 token（约定见 `docs/api-docs.md`）。

种子账号：
- 管理员：`13800000000 / Admin@123456`
- 普通用户：`13900000000 / 123456`

### 6.2 节目列表 / 详情 / 票档

```powershell
Invoke-RestMethod 'http://localhost:8080/api/program/programs?page=1&size=10'
Invoke-RestMethod 'http://localhost:8080/api/program/programs/1001'
Invoke-RestMethod 'http://localhost:8080/api/program/programs/1001/categories'
Invoke-RestMethod 'http://localhost:8080/api/base-data/areas/hot'
```

### 6.3 添加购票人并下单

```powershell
$tu = @{ name='张三'; idType=1; idNumber='110101199001011234'; mobile='13900000000' } | ConvertTo-Json
$created = Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/user/ticket-users' -Headers $headers -ContentType 'application/json' -Body $tu
$ticketUserId = $created.data.id

$order = @{ programId=1001; categoryId=2002; quantity=1; ticketUserIds=@($ticketUserId); clientToken=[guid]::NewGuid().ToString() } | ConvertTo-Json
$orderResp = Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/order/orders' -Headers $headers -ContentType 'application/json' -Body $order
$orderNumber = $orderResp.data.orderNumber
$orderResp
```

**幂等验证**：用同一个 `clientToken` 再请求一次，应返回同一个 `orderNumber`。

### 6.4 支付（Mock 渠道）

```powershell
$pay = Invoke-RestMethod -Method Post -Uri "http://localhost:8080/api/order/orders/$orderNumber/pay" -Headers $headers -ContentType 'application/json' -Body '{}'
$pay.data

# 模拟支付成功回调（需要 pay 服务带 local/test profile 启动；默认 MOCK 渠道）
$cb = @{ outOrderNo=$pay.data.outOrderNo; tradeNumber='MOCK20261208001'; amount=$pay.data.amount } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/pay/callback/mock' -ContentType 'application/json' -Body $cb

# 查询订单状态，应为 3（已支付）
Invoke-RestMethod -Uri "http://localhost:8080/api/order/orders/$orderNumber" -Headers $headers
```

支付宝渠道默认关闭。开启方式、沙箱凭据配置、回调地址、查单补偿与真实沙箱冒烟步骤见 [支付宝接入](alipay-integration.md)；开启前 `channel=alipay` 的请求会返回“不支持的支付渠道”，这是默认安全行为。

### 6.5 取消订单 / 超时关单

```powershell
# 新建一单后取消，库存应回补；$otherOrderNumber 为另一笔待支付订单
Invoke-RestMethod -Method Post -Uri "http://localhost:8080/api/order/orders/$otherOrderNumber/cancel" -Headers $headers
```

超时关单验证：把 order 服务配置 `ticket.order.timeout-minutes` 设为 1，下单后等待约 2 分钟，
订单自动取消且票档余量恢复。

### 6.6 AI 助手

以下网关路径均带 `/api` 前缀；服务内路径去掉 `/api`（例如服务内为 `/agent/**`）。请求体字段为 `type`（`assistant`/`rule`/`ops`，缺省 `assistant`）、`message`，可选 `chatId` 与 `model`。

```powershell
# 同步：Result.data 包含 chatId、answer、sources（引用来源）等
$chat = @{ type='assistant'; message='我在北京，推荐几场演唱会' } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/agent/chat/sync' -Headers $headers -ContentType 'application/json' -Body $chat

# 规则助手（RAG）
$rag = @{ type='rule'; message='退票政策是什么' } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/agent/chat/sync' -Headers $headers -ContentType 'application/json' -Body $rag

# 运维助手（指标/日志工具）
$ops = @{ type='ops'; message='现在有哪些微服务，订单服务健康吗' } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/agent/chat/sync' -Headers $headers -ContentType 'application/json' -Body $ops

# 模型清单 / RAG 检索调试 / MCP 连接状态
Invoke-RestMethod 'http://localhost:8080/api/agent/models' -Headers $headers
Invoke-RestMethod 'http://localhost:8080/api/agent/rag/search?q=退票手续费' -Headers $headers
Invoke-RestMethod 'http://localhost:8080/api/agent/observability/mcp' -Headers $headers

# 流式（SSE）：事件 message 为增量文本（引用块也以 message 发送），最后发送 done，data 为 {"chatId":"..."}
curl.exe -N -X POST 'http://localhost:8080/api/agent/chat' -H "Authorization: Bearer $token" -H 'Content-Type: application/json' -H 'Accept: text/event-stream' -d '{"type":"assistant","message":"推荐北京的演唱会"}'
```

未配置 `AI_API_KEY` 时服务仍可启动：**规则助手**仍走 RAG v2，用本地哈希 embedding 做混合检索并返回命中原文与引用来源（只有 `RAG_VERSION<2`、向量索引未就绪或向量检索异常才退回纯关键词）；**贴心/运维助手**的同步接口返回 `code=50005`，提示「AI 模型未配置：请设置环境变量 AI_API_KEY 后重试。」，流式接口则以 `message` 事件发送同一提示后结束。

### 6.7 MCP 工具服务

MCP 协议端点：`http://localhost:8086/mcp`（Streamable HTTP，本地启动时可直接访问；Compose 内为 `http://agent-service:8086/mcp`，默认不向宿主机暴露）。MCP 服务端与 agent 同进程，agent 通过 MCP 客户端连接自身。

`/internal/mcp/tools` 是内部调试路径，除服务身份令牌 `X-Service-Token` 外，还要求 agent 加载可信公钥目录（本地脚本与 Compose 均已挂载公钥卷）；匿名访问返回 403。常规验证请看 agent 的 `/api/agent/observability/mcp`（连接状态、工具数）、启动日志，或运行 `ticket-integration`；不要把直接匿名访问该路径当作验收条件。

### 6.8 座位图选座

```powershell
# 查询座位图（首次访问按节目/票档懒生成座位布局）
Invoke-RestMethod 'http://localhost:8080/api/program/programs/1001/seat-map?categoryId=2001'

# 指定/自动选座下单示例见 docs/seat-smoke-test.ps1；脚本会同时创建购票人并覆盖取消、支付、退款回退
```

完整自动化脚本：`docs/seat-smoke-test.ps1`（覆盖指定选座、重复锁定拒绝、取消回退、自动配座、支付转已售、退款回退；脚本内 `$ticketUserId` 等由脚本自行准备，不需要手工补充）。

### 6.9 Elasticsearch 搜索

```powershell
# 先用管理员账号登录，得到 $adminHeaders
$adminBody = @{ account='13800000000'; password='Admin@123456' } | ConvertTo-Json
$adminToken = (Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/user/auth/login' -ContentType 'application/json' -Body $adminBody).data.token
$adminHeaders = @{ Authorization = "Bearer $adminToken" }

# 全量重建索引（ADMIN）
Invoke-RestMethod -Method Post 'http://localhost:8080/api/program/admin/es/reindex' -Headers $adminHeaders

# ES 状态
Invoke-RestMethod 'http://localhost:8080/api/program/admin/es/status' -Headers $adminHeaders

# 中文关键词 / 城市 / 分类 / 排序
Invoke-RestMethod 'http://localhost:8080/api/program/programs?keyword=周杰伦'
Invoke-RestMethod 'http://localhost:8080/api/program/programs?cityId=2'
Invoke-RestMethod 'http://localhost:8080/api/program/programs?categoryId=3'
Invoke-RestMethod 'http://localhost:8080/api/program/programs?sort=priceAsc'

# 直接查看索引文档数
Invoke-RestMethod 'http://localhost:9200/ticket_program/_count'
```

完整脚本：`docs/es-smoke-test.ps1`（索引重建、中文搜索、过滤/排序/分页、新增节目实时索引、上下架过滤、ES 文档数校验）。
若 ES 容器停止，列表查询会自动降级 MySQL 并返回 200（日志有 warn），恢复 ES 后无需重启 program-service。

## 7. 常见问题

| 现象 | 原因 | 处理 |
|---|---|---|
| 启动报 `Spring Boot [x] is not compatible with this Spring Cloud release train` | Boot 与 Cloud 2026.0.0 不在同一矩阵 | 本项目已对齐 Boot 4.2.0；先确认根 POM `spring-boot.version` 未被覆盖，再运行 `tools/ci/verify-matrix.ps1` 定位漂移 |
| 服务注册不上 Eureka | 启动顺序/网络 | 先起 eureka，再起业务服务；容器内使用 `EUREKA_URL=http://eureka:8761/eureka/` |
| MySQL 初始化脚本没执行 | 数据卷已存在 | `docker compose down -v` 后重新 up |
| 访问接口 401 | 除白名单外都需要登录 | 浏览器通过 `browser-login` 的 HttpOnly Cookie；脚本用 `/login` 返回的 token 带 `Authorization: Bearer <token>` 或 `token` 头（见 §6.1） |
| 浏览器登录 / 携带 Cookie 的写请求 403 | `Origin` 不在 `BROWSER_ORIGINS` 中，或未带 `Origin` | 将前端完整来源写入 `BROWSER_ORIGINS`（本地脚本已默认放行 5173），保持前端与网关同源部署；跨域时让代理保持 Origin |
| 库存对不上 / 怀疑座位状态错误 | 库存权威在 MySQL，Redis 只是派生视图；可能是历史手工改库或任务积压 | 查 `d_stock_log`、`d_ticket_category.remain_stock`、`d_seat.sell_status` 与 `d_stock_cache_task`；用 `tools/chaos/assert-consistency.ps1` 核对，参考 `docs/chaos.md`，不要用重启服务“刷新”库存 |
| AI 返回未配置 | 未设置 `AI_API_KEY`；或 `AI_ENABLED=false`、无可用模型 | 在 `docker/.env` 填写 `AI_API_KEY` 后重启 agent-service；规则助手在无 Key 时仍可离线混合检索并返回命中原文，见 §6.6 |
| 支付报“不支持的支付渠道” | 支付服务没带 `local`/`test` profile，或选了 `ALIPAY` 但未开启 | Mock 渠道只在 `local`/`test` 注册（`docker/start-local.ps1` 与 Compose 默认已带）；支付宝渠道需设置 `PAY_ALIPAY_ENABLED=true` 并配置完整 `ALIPAY_*` 环境变量，见 [支付宝接入](alipay-integration.md) |
| 服务端口上的 Swagger / 接口 403 | 业务服务要求网关注入的 `X-Ticket-Gateway-Token`，`/internal/**` 还要求 `X-Service-Token` | 统一经网关 8080 访问；内部接口通过 Feign/集成测试或带服务身份令牌的脚本验证，见 §4 与 `docs/api-docs.md` |
| `/internal/mcp/tools` 403 | 该路径是内部接口，需要服务身份令牌（服务身份公钥已由本地脚本/Compose 挂载） | 由 agent 的 MCP 客户端使用 `/mcp`，看 `/api/agent/observability/mcp` 或通过集成测试验证；不是浏览器调试接口 |
| 搜索没有结果 / 返回 MySQL 结果 | ES 未启动或客户端不可用 | 查看 program-service 日志 `Elasticsearch 查询失败，降级 MySQL`；确认 ES 9200 健康、`ELASTICSEARCH_URIS` 正确 |
| ES 镜像拉取失败 | Docker Hub 不可达 | 使用 `docker.elastic.co/elasticsearch/elasticsearch:9.4.9`（compose 已配置），或提前 pull 后 tag |

## 8. 当前验证入口

- **单元测试**：`mvn -B -ntp test`。覆盖网关验签/限流、缓存布隆哈希、监控告警状态机、订单状态机/对账、AI 评测与防护、分片算法等；用例数量与通过状态以 CI 为准，不在本文固化。
- **集成测试**：`mvn -B -ntp -Pintegration verify`。`ticket-integration` 用 Testcontainers 启动 MySQL/Redis/RabbitMQ/Jaeger 容器，并拉起 gateway、user、program、trade、notification、pay、admin、agent 等服务，覆盖下单/支付/出票/按票退票、实名额度并发、重复核销与补票、部分退款封顶、退改互斥、Redis Lua、服务身份、会话、限流、监控、链路追踪，以及通知的重复投递幂等、消费失败重试与死信落库、管理端重放、发送前偏好取消、管理审计、保留清理、SSE 未读/MQ 暂停恢复与积压指标；需要 Docker。性能阶梯用例 `CapacityIT` 与通知投递用例 `NotificationCapacityIT` 按测试说明以 `-Dticket.benchmark=true` 运行。
- **端到端脚本**：`docs/smoke-test.ps1`、`docs/es-smoke-test.ps1`、`docs/seat-smoke-test.ps1`（需全部服务与种子数据）。
- **工具与证据**：性能/压测见 [docs/performance.md](performance.md)（工具在 `tools/loadtest/`），故障与一致性见 [docs/chaos.md](chaos.md)（工具在 `tools/chaos/`），AI 评测见 [docs/ai-eval.md](ai-eval.md)（`RagBaselineEvalTest` 等）。
- **版本/密钥基线**：`tools/ci/verify-matrix.ps1`、`tools/ci/check-secrets.ps1`。

上述文档中的历史数据按日期标注，不是当前版本验收；当前验证以 CI 结果与实际运行为准。

## 9. 历史实测记录（已归档，不作为当前验收）

本章原为 2026-12-08 的本机实测记录，对应旧实现（旧端口、旧下单/库存/支付/座位方案、旧 AI 配置与旧类名），已删除。历史验证与当前入口：

- 性能/压测：`docs/performance.md`（按日期标注，含不同版本的基线）；
- 故障注入/一致性：`docs/chaos.md`（含 2026-12-12 版本记录与适用限制；当前 HEAD 的预期行为以该文档第 3 节为准）；
- AI 评测：`docs/ai-eval.md`（与 `RagBaselineEvalTest` 等）；
- 集成测试：`ticket-integration`（`mvn -B -ntp -Pintegration verify`）。

这些文档中的历史数字与配置不是当前版本的验收依据；当前验证以 CI 结果与实际运行为准。

## 10. 已知限制

1. **版本矩阵**：已对齐 Spring Boot 4.2.0 + Spring Cloud 2026.0.0 + Spring AI 2.1.0，`spring.cloud.compatibility-verifier` 保持默认开启。Boot 4.2 会带来 Framework 7.1 / Security 7.2 等传递升级；升级版本后请执行 `tools/ci/verify-matrix.ps1` 以及 §6/§8 的冒烟与验证。
2. **Docker 镜像来源**：验证环境曾无法直连 Docker Hub，构建失败时可提前拉取并 tag `eclipse-temurin:21-jre`；ES 镜像使用 Elastic 官方仓库的 `docker.elastic.co/elasticsearch/elasticsearch:9.4.9`。网络可达时直接 compose build 即可。
3. **自动化测试**：单元测试与 `ticket-integration` 集成测试（Testcontainers）都在仓库中；最新用例数量与通过状态以 CI（`.github/workflows/ci.yml`）为准，本文不固化数字。端到端冒烟脚本仍依赖完整基础设施与种子数据。
4. **支付**：Mock 渠道只在内置 `local`/`test` profile 注册；支付宝电脑网站支付渠道默认关闭（`PAY_ALIPAY_ENABLED=true` 开启），已实现公钥模式 RSA2 下单/查单/退款/退款查询/回调验签与查单补偿，离线测试使用自签密钥与本地桩网关；真实沙箱仍需配置应用凭据与公网回调地址，限制见 [支付渠道 ADR](adr/0006-alipay-channel.md)。
5. **渠道验签/开放 API**：网关已有 `/api/open/**` 的验签过滤器、配置与单测，但仓库中没有对应控制器或网关路由；该能力当前是预留实现，不会让任何开放 API 可调用。
6. **库存与座位**：库存、余票和座位状态的权威在 MySQL（`StockDbService` 事务内条件更新 + `d_stock_log`）；Redis 就库存而言只承担派生视图（如 `d_stock_cache_task` 驱动的 `SeatViewCache`，缓存不可用时座位图回源数据库）。机制以 `StockDbService` / `SeatServiceImpl` 与 `docs/architecture/03-seat-selection.md` 为准。
7. **ES 一致性**：节目写操作在业务事务内同步更新 ES，事务回滚或索引失败可能留下短时不一致；索引失败仅记录日志，需通过管理端保存或 `/api/program/admin/es/reindex` 修复（见 `docs/architecture/04-elasticsearch-search.md`）。
8. **文档与历史数据**：`docs/performance.md`、`docs/chaos.md`、`docs/ai-eval.md` 中的历史结果按日期标注，不是当前版本验收；部署、接口与当前行为以代码、本页与对应文档的当前章节为准。
9. **通知渠道**：短信仍是 Mock 渠道；邮件支持 Mock/SMTP 开关（`NOTIFICATION_EMAIL_PROVIDER=mock|smtp`），SMTP 启用时通过用户服务内部联系方式接口读取真实邮箱，配置 `NOTIFICATION_MAIL_*` 指向 SMTP 服务（凭据只放环境变量），并用 HTML + 纯文本兜底发送。MailHealthIndicator 已关闭；退款通知覆盖按票退票，以及出票失败自动整单退款的成功/最终失败。通知链路保证至少一次投递 + `event_id` 幂等，不是 exactly-once；SMTP 集成测试使用 MailHog + Toxiproxy + 可控 SMTP 桩。
