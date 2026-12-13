# 部署与冒烟测试

## 1. 环境要求

| 软件 | 版本 | 说明 |
|---|---|---|
| JDK | 21+ | 编译目标 21；本机用 25 编译也可以（`--release 21`） |
| Maven | 3.9+ | 多模块构建 |
| Docker Desktop | 24+ | 含 Docker Compose v2 |
| 内存 | ≥ 8GB | 默认 16 个容器，包含 11 个 Java 应用和 5 个中间件 |

## 2. 目录与端口

| 服务 | 端口 | 数据库 |
|---|---|---|
| ticket-gateway | 8080 | — |
| ticket-user-service | 8091 | ticket_user |
| ticket-base-data-service | 8082 | ticket_base_data |
| ticket-program-service | 8083 | ticket_program |
| ticket-order-service | 8084 | ticket_order_0 / ticket_order_1（分片） |
| ticket-pay-service | 8085 | ticket_pay_0 / ticket_pay_1（分片） |
| ticket-agent-service | 8086 | ticket_agent |
| ticket-mcp-server | 8087 | ticket_agent |
| ticket-eureka-server | 8761 | — |
| Nacos | 8848（HTTP）/ 9848（gRPC） | 配置中心，standalone + 内嵌存储 |
| MySQL | 3306（容器内）/ 13306（宿主机） | 8 个库（6 个单库 + 订单/支付各 2 个分片库） |
| Kafka | 9092（容器内）/ 19092（宿主机） | `order-create` / `order-create.DLT`（KRaft 单节点，无 ZooKeeper） |
| Redis | 6379（容器内）/ 26379（宿主机） | — |

> 宿主机端口默认避开 3306/6379/9092，是因为本机经常已有其它项目的 MySQL/Redis/Kafka 占用。
> 需要改回时设置环境变量 `TICKET_MYSQL_HOST_PORT` / `TICKET_REDIS_HOST_PORT` / `TICKET_KAFKA_HOST_PORT`
> 再执行 `docker compose -f docker/docker-compose.yml up -d`。容器之间始终用服务名 + 容器端口互通，不受影响。

## 3. Docker 一键部署（推荐）

```powershell
cd E:\code\Ticket-System

# 首次：准备环境变量
copy docker\.env.example docker\.env
notepad docker\.env      # 填 MYSQL_ROOT_PASSWORD / MYSQL_PASSWORD / REDIS_PASSWORD / JWT_SECRET / DATA_KEY / AI_API_KEY

# 打包 + 构建镜像 + 启动
.\docker\build-and-run.ps1
```

说明：

- MySQL 首次初始化时执行 `sql/` 根目录下的初始化文件。已有数据卷通过下方的增量迁移更新，保留订单、库存和配置。
- 业务账号 `ticket` 由 MySQL 官方镜像根据 `.env` 创建，`sql/07_grants.sql` 负责授权。
- 业务服务通过容器网络访问。默认只有网关对外监听，基础设施调试端口绑定 `127.0.0.1`。需要从宿主机调试服务时，叠加 `docker-compose.verify.yml` 使用回环端口。
- `build-and-run.ps1` 在 Nacos 就绪后会自动执行 `tools/nacos/seed-config.ps1`，
  把 `docker/nacos/config/` 下的默认配置发布到 Nacos（group=`ticket-system`）；
  Nacos 控制台：http://localhost:8848/nacos （演示环境未开鉴权，直接进入）。
  服务启动日志会打印 `[Nacos Config] 加载配置成功 ...` 表示已从配置中心拉到配置。

常用命令：

```powershell
docker compose -f docker/docker-compose.yml ps
docker compose -f docker/docker-compose.yml logs -f gateway
docker compose -f docker/docker-compose.yml logs -f order-service
docker compose -f docker/docker-compose.yml restart order-service
docker compose -f docker/docker-compose.yml down          # 停止，保留数据
```

## 已有部署更新

本次整改涉及公共模块和多个应用。已经通过 Docker Compose 运行的项目，在仓库根目录执行下面的步骤。MySQL、Redis、Kafka、Elasticsearch、Nacos 和 Eureka 可继续运行。更新期间相关应用会短暂不可用。

### 1. 更新已有数据库中的默认限流规则

动态限流启用时，Redis 里的规则优先于网关静态配置。已有库如果仍使用旧种子规则，先备份 `ticket_customize`，核对管理端是否已有自定义规则，再执行增量迁移。迁移会更新匹配旧种子的启用规则，并补齐缺失的订单状态和支付规则。已有自定义规则由管理端维护。首次安装由最新版初始化 SQL 提供这六条规则。

```powershell
Set-Location E:\code\Ticket-System
docker compose --env-file docker/.env -f docker/docker-compose.yml exec -T mysql sh -c 'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql -uroot < /docker-entrypoint-initdb.d/migrations/20261213-gateway-rate-limit-defaults.sql'
```

如果从更早的交易版本升级，先确认本页[已有数据库升级](#已有数据库升级2026-12-12)中的节目、订单和支付迁移也已完成。

### 2. 打包并替换应用容器

Docker 镜像从每个应用的 `target/` 复制 JAR。仅执行 `docker compose restart` 会重新启动现有容器中的旧 JAR。沿用现有 `docker/.env` 和服务身份密钥，逐行执行并在命令成功后再继续。

```powershell
Set-Location E:\code\Ticket-System
.\tools\use-java21.ps1
mvn -B -ntp -DskipTests package
$ticketApps = 'gateway','user-service','base-data-service','program-service','order-service','pay-service','agent-service','mcp-server','customize-service','admin-service'
docker compose --env-file docker/.env -f docker/docker-compose.yml up -d --build --no-deps --force-recreate $ticketApps
docker compose --env-file docker/.env -f docker/docker-compose.yml ps
```

定制化服务启动后会从 MySQL 重新发布规则，网关随后热加载。使用默认规则时，节目列表响应应包含 `X-RateLimit-Limit: 1200`。部署自定义额度时，以管理端配置为准。

```powershell
curl.exe -si "http://localhost:8080/api/program/programs?page=1&size=10" | Select-String 'HTTP/|X-RateLimit-Limit'
```

### 3. 刷新前端

已运行 Vite 时，按 `Ctrl+C` 停止后重新运行，因为本次也改了 `vite.config.js`。在新终端执行以下命令，然后打开 <http://localhost:5173>。静态部署使用 `npm run build`，发布新生成的 `frontend/dist/`。

```powershell
Set-Location E:\code\Ticket-System\frontend
npm install
npm run dev
```

## 已有数据库升级（2026-12-12）

升级前备份节目库、订单库和支付库，并暂停这三个服务的写请求及工作进程。按当前部署选择以下增量脚本。首次安装使用 `sql/` 下的最新版初始化脚本。

| 部署布局 | 执行顺序 |
|---|---|
| 分片 | `20261212-program-reservations.sql` → `20261212-order-sharded.sql` → `20261212-pay-sharded.sql` → `20261212-trace-sharded.sql` |
| 单库 | `20261212-program-reservations.sql` → `20261212-order-single-db.sql` → `20261212-pay-single-db.sql` → `20261212-trace-single-db.sql` |

文件位于 [sql/migrations](../sql/migrations/)。每个脚本对已有表执行一次。发件箱迁移在发布订单服务之前执行，按部署模式选择 `20261213-order-outbox-sharded.sql` 或 `20261213-order-outbox-single-db.sql`。节目迁移把旧票档和座位归入主场次，历史订单仍按原开演时间快照显示。已有待支付订单按创建后 10 分钟回填到期时间。旧支付、退款和库存确认会通过持久任务重放。按节目、订单、支付的顺序启动新实例后，从订单状态和任务表检查积压。需要回滚时，应根据升级前备份和升级后产生的新订单决定数据恢复方案。

本地容器通过 `PAY_PROFILES=local` 启用 Mock 回调。部署到对外环境时为支付服务设置环境对应的 profile，Mock 路由仅在 `local` 或 `test` 注册。支付宝渠道仍需真实沙箱接入。

## 浏览器会话和监控

浏览器使用 `POST /api/user/auth/browser-login`，刷新时读取 `GET /api/user/me`。通过 `POST /api/user/auth/logout` 撤销当前会话。本人可用 `PUT /api/user/me/password`（`oldPassword`、`newPassword`）改密。管理员可用 `PUT /api/user/admin/users/{userId}/status`（`enabled`）禁用或恢复普通用户。改密和禁用会撤销该用户的全部会话。

前端和网关推荐同源部署。管理员可从前端监控入口进入，页面与监控 API 均在 `/api/admin/monitor/`。Webhook 失败批次会重试。如果发送结果未知，接收方可能收到重复通知。

## 4. 本地开发部署（不使用 Docker）

1. 启动 MySQL 8.4 与 Redis 7.4（或复用已有实例）。首次安装执行 `sql/` 根目录的初始化脚本，已有库按需执行本页的增量迁移；
   `04_ticket_order.sql` / `05_ticket_pay.sql` 会创建**分片库**（`ticket_order_0/1`、`ticket_pay_0/1`，
   共 8 + 4 张物理表），单库版建表脚本放在 `sql/single-db/` 下、不会被 Docker 初始化执行；
2. 启动 Nacos 配置中心（可选，但不启动时服务只能用本地配置运行）：
   - Docker：`docker compose -f docker/docker-compose.yml up -d nacos`
   - 或复用本机已有 Nacos（standalone），默认地址 `http://localhost:8848`；
   - 首次启动后发布默认配置：`powershell -File tools\nacos\seed-config.ps1`；
   - 服务端地址通过 `NACOS_SERVER_ADDR` 注入，默认值就是 `127.0.0.1:8848`。

3. 准备服务身份密钥，见 [4.3 服务身份与链路追踪](#43-服务身份与链路追踪)；先在根目录执行一次
   `mvn -B -DskipTests install`（服务是按模块单独 `spring-boot:run` 的，框架和 API 模块必须先装进本地仓库，
   否则会在依赖解析阶段失败、端口全不监听；直接用 `.\docker\start-local.ps1` 时脚本会自动做这一步），
   然后按顺序启动（每个服务一个终端）：

```powershell
$env:MYSQL_HOST='localhost'; $env:MYSQL_PORT='3306'
$env:MYSQL_USER='ticket'; $env:MYSQL_PASSWORD='<你的密码>'
$env:REDIS_HOST='localhost'; $env:REDIS_PORT='6379'; $env:REDIS_PASSWORD='<你的密码>'
$env:JWT_SECRET='<32位以上随机串>'; $env:DATA_KEY='<Base64 32字节>'
$env:EUREKA_URL='http://localhost:8761/eureka/'
$env:NACOS_SERVER_ADDR='127.0.0.1:8848'

# 1) 注册中心
mvn -q -pl ticket-services/ticket-eureka-server spring-boot:run
# 2) 网关与业务服务（分别开终端）
mvn -q -pl ticket-services/ticket-gateway spring-boot:run
mvn -q -pl ticket-services/ticket-user-service spring-boot:run
mvn -q -pl ticket-services/ticket-base-data-service spring-boot:run
mvn -q -pl ticket-services/ticket-program-service spring-boot:run
mvn -q -pl ticket-services/ticket-order-service spring-boot:run
mvn -q -pl ticket-services/ticket-pay-service spring-boot:run
mvn -q -pl ticket-services/ticket-agent-service spring-boot:run
mvn -q -pl ticket-services/ticket-mcp-server spring-boot:run
```

> 上面这些值都在 `docker\.env` 里。不想逐个手敲就 `. .\tools\local-env.ps1`：它会把 `docker\.env`
> 注入当前窗口，并按代码规则校验 `JWT_SECRET` 长度、`DATA_KEY` 的 32 字节（只对当前终端有效，
> 每个新终端都要执行一次），详见 [local-start.md](local-start.md)。
> 手动赋值时值必须用单引号，否则会报「无法将“xxx”项识别为 cmdlet」，变量根本没设上。

4. 验证注册：打开 http://localhost:8761 ，应看到 `TICKET-*` 服务全部 UP。

访问入口：

| 地址 | 说明 |
|---|---|
| http://localhost:8080 | 网关（根路径 302 到 `/swagger-ui.html`，网关本身不托管页面） |
| http://localhost:8080/swagger-ui.html | 统一接口文档（全服务聚合） |
| http://localhost:5173 | 前端 UI（`cd frontend; npm run dev`，`/api` 代理到 8080） |

### 4.1 分库分表（默认开启）

订单与支付服务默认就是分片模式：启动日志里会出现

```text
ShardingSphere 分库分表已启用：2 个物理库 × 每逻辑表 4 张分表，绑定组 -
逻辑表 d_order → d_order_0..3 ，分片列 user_id,order_number
```

- 打开 SQL 日志：`$env:SHARDING_SQL_SHOW='true'`，可在控制台看到 `Actual SQL: ds_1 ::: INSERT INTO d_order_1 ...` 这样的路由结果；
- 回退单库对比排查：`--spring.profiles.active=single-db`（使用 `ticket_order` / `ticket_pay` 单库，脚本见 `sql/single-db/`）；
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
- **排查配置来源**：以 `--management.endpoint.env.show-values=always` 启动后，
  `/actuator/env` 里能看到 `nacos-ticket-system-<dataId>` 属性源及其键值；
- **什么不该放 Nacos**：密码/密钥/令牌（`JWT_SECRET`、服务身份私钥、`DATA_KEY`、`AI_API_KEY`、
  渠道私钥等）继续走环境变量，配置中心只放可调参数；生产请开启 Nacos 鉴权并收紧权限。

验证热更新（本机示例）：

```powershell
# 1) 在 Nacos 控制台修改某个 dataId 并发布，例如 ticket-admin-service.yml 的 check-interval-ms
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
$env:TICKET_SERVICE_IDENTITY_PRIVATE_KEY = (Resolve-Path .service-identities/private/ticket-order-service.key).Path
```

用户、基础数据、节目、订单、支付、Agent、限流配置和监控服务加载公钥目录。网关、订单、支付和 Agent 只挂载各自的私钥。部署时先生成网关密钥对并分发公钥，随后协调发布网关、业务服务和前端。切换后已有 JWT 需要重新登录。

网关和业务服务通过 HTTP `traceparent` 传播上下文，Kafka 也携带该上下文。下单发件箱、库存确认与释放任务、支付和退款通知会保存上下文，重试时恢复原链路。拿到响应头 `X-Trace-Id` 后，可在 Jaeger 按 trace ID 查看。

在 Compose 的 `docker/.env` 中设置 `TRACING_EXPORT_ENABLED=true`，用 `docker compose --env-file docker/.env -f docker/docker-compose.yml --profile tracing up -d` 启动 Jaeger 及服务。UI 地址是 `http://127.0.0.1:16686`。默认采样率为 10%，联调时可设 `TRACING_SAMPLE_RATE=1`。已有 OTLP 收集器时，设置 `TRACING_OTLP_ENDPOINT` 指向其 HTTP traces 端点。

## 5. 环境变量

| 变量 | 必填 | 说明 |
|---|---|---|
| MYSQL_ROOT_PASSWORD | Docker 部署 | MySQL root 密码 |
| MYSQL_DATABASE | Docker 部署 | 默认 `ticket_user`（用于创建账号与授权） |
| MYSQL_USER / MYSQL_PASSWORD | 是 | 业务账号（默认 `ticket`） |
| MYSQL_HOST / MYSQL_PORT | 否 | 默认 localhost:3306（容器内为 mysql:3306） |
| SHARDING_SQL_SHOW | 否 | 默认 false；设为 true 打印 ShardingSphere 实际路由 SQL |
| KAFKA_BOOTSTRAP_SERVERS | 否 | 默认 localhost:9092（容器内为 kafka:9092）；不可达时下单自动降级为同步落库 |
| ORDER_ASYNC_ENABLED | 否 | 默认 true；设为 false 关闭 Kafka 异步落单，全部走同步落库 |
| ORDER_STALE_THRESHOLD_MS | 否 | 默认 5000；事件滞后超过该值判废并释放库存 |
| ORDER_CONFIRM_TIMEOUT_MS | 否 | 默认 200；请求线程等待落库的时长，超时返回 `pending=true` |
| REDIS_HOST / REDIS_PORT / REDIS_PASSWORD | 是 | Redis 连接 |
| ELASTICSEARCH_URIS | 否 | ES 地址，默认 `http://localhost:9200`；Docker 内为 `http://elasticsearch:9200` |
| PROGRAM_ES_ENABLED | 否 | 默认 true；设为 false 时节目搜索全部走 MySQL |
| PROGRAM_ES_INDEX / PROGRAM_ES_REINDEX_ON_STARTUP | 否 | 索引名（默认 ticket_program）/ 启动是否全量重建（默认 true） |
| JWT_SECRET | 是 | ≥32 位随机串 |
| JWT_EXPIRE_MINUTES | 否 | 默认 120 |
| TICKET_SERVICE_IDENTITY_PUBLIC_KEYS | 内部接口接收服务 | 可信服务的 RSA 公钥目录 |
| TICKET_SERVICE_IDENTITY_PRIVATE_KEY | gateway、order、pay、agent | 本服务 RSA 私钥文件 |
| TRACING_EXPORT_ENABLED / TRACING_OTLP_ENDPOINT / TRACING_SAMPLE_RATE | 否 | Compose 的 OTLP 导出开关、HTTP 地址、采样比例 |
| DATA_KEY | user 服务 | AES-GCM 密钥，Base64 32 字节，缺失时拒绝启动。升级使用原密钥 |
| BROWSER_ORIGINS | 浏览器部署 |逗号分隔的完整来源，用于 CORS 和 Cookie 写请求校验。本地示例为 `http://localhost:5173`，生产填前端的 HTTPS 来源 |
| SESSION_COOKIE_SECURE | 否 | 默认 `true`。本机调试 HTTP 时可设 `false` |
| TRUSTED_IP_PROXIES | 否 | 默认为空，直接使用连接对端 IP。反向代理部署时填直接代理 IP，代理必须覆盖 `X-Forwarded-For` 并只写入单个客户端地址 |
| AI_BASE_URL / AI_API_KEY / AI_MODEL | agent 服务 | 默认模型（DeepSeek）的 OpenAI 兼容接口；不配置时 AI 降级 |
| AI_DEFAULT_MODEL | 否 | 默认模型 id，默认 `deepseek-chat` |
| QWEN_BASE_URL / QWEN_API_KEY / QWEN_MODEL | 否 | 第二个可切换模型（千问），不配 Key 时该模型标记为不可用 |
| RAG_VERSION | 否 | `2`（默认）向量+关键词混合检索；`1` 纯关键词 |
| RAG_TOP_K / RAG_RRF_K / RAG_RERANK | 否 | 送模型的片段数 / RRF 常数 / 是否重排，默认 3 / 60 / true |
| EMBEDDING_PROVIDER | 否 | `local`（默认，本地哈希向量，离线可用）/ `openai`（远程 embedding 接口） |
| EMBEDDING_BASE_URL / EMBEDDING_API_KEY / EMBEDDING_MODEL | 否 | 远程 embedding 配置，默认百炼 `text-embedding-v3` |
| EUREKA_URL | 是 | 默认 http://localhost:8761/eureka/ |
| NACOS_SERVER_ADDR | 否 | 配置中心地址，默认 `127.0.0.1:8848`（容器内 `nacos:8848`）；不可用时服务降级用本地配置启动 |
| NACOS_NAMESPACE / NACOS_USERNAME / NACOS_PASSWORD | 否 | Nacos 命名空间与鉴权账号；演示环境未开鉴权，留空即可 |
| NACOS_CONFIG_PREFERENCE | 否 | `remote`（默认，Nacos 覆盖本地）/ `local`（本地优先，联调用） |
| NACOS_CONFIG_REFRESH_ENABLED | 否 | 默认 true；设 false 则只在启动时拉取一次，不监听变更 |
| NACOS_CONFIG_TIMEOUT_MS | 否 | 单次拉取配置超时（毫秒），默认 3000 |
| TICKET_WORKER_ID | Docker 部署 | 每个实例唯一，compose 已分配 |

生成密钥示例（PowerShell）：

```powershell
$chars='ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'
-join (1..48 | ForEach-Object { $chars[(Get-Random -Maximum $chars.Length)] })
```

## 6. 冒烟测试（PowerShell）

> 以下命令假定网关地址 `http://localhost:8080`。返回体统一为 `{code,message,data,traceId}`，`code=0` 表示成功。

### 6.1 登录

```powershell
$body = @{ mobile='13900000000'; password='123456' } | ConvertTo-Json
$login = Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/user/auth/login' -ContentType 'application/json' -Body $body
$token = $login.data.token
$headers = @{ Authorization = "Bearer $token" }
$login
```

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

# 模拟支付成功回调（本地默认 MOCK 渠道）
$cb = @{ outOrderNo=$pay.data.outOrderNo; tradeNumber='MOCK20261208001'; amount=$pay.data.amount } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/pay/callback/mock' -ContentType 'application/json' -Body $cb

# 查询订单状态，应为 3（已支付）
Invoke-RestMethod -Uri "http://localhost:8080/api/order/orders/$orderNumber" -Headers $headers
```

### 6.5 取消订单 / 超时关单

```powershell
# 新建一单后取消，库存应回补
Invoke-RestMethod -Method Post -Uri "http://localhost:8080/api/order/orders/$orderNumber2/cancel" -Headers $headers
```

超时关单验证：把 order 服务配置 `ticket.order.timeout-minutes` 设为 1，下单后等待约 2 分钟，
订单自动取消且票档余量恢复。

### 6.6 AI 助手

```powershell
# 贴心助手（Function Calling）
$chat = @{ type='assistant'; message='我在北京，推荐几场演唱会' } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/agent/chat/sync' -Headers $headers -ContentType 'application/json' -Body $chat

# 规则助手（RAG）
$rag = @{ type='rule'; message='退票政策是什么' } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/agent/chat/sync' -Headers $headers -ContentType 'application/json' -Body $rag

# 运维助手（指标/日志工具）
$ops = @{ type='ops'; message='现在有哪些微服务，订单服务健康吗' } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/agent/chat/sync' -Headers $headers -ContentType 'application/json' -Body $ops

# 流式（SSE）：事件 data 为增量文本，最后发送 done 事件
curl.exe -N -X POST 'http://localhost:8080/api/agent/chat' -H "Authorization: Bearer $token" -H 'Content-Type: application/json' -d '{"type":"assistant","message":"推荐北京的演唱会"}'
```

未配置 `AI_API_KEY` 时，上述接口返回中文提示「AI 模型未配置，请设置 AI_API_KEY 后重试」，
服务不会崩溃；规则助手仍会返回命中的知识库原文。

### 6.7 MCP 工具服务

```powershell
# 查看已注册工具名（调试接口）
Invoke-RestMethod 'http://localhost:8087/internal/mcp/tools'
```

MCP 协议端点：`http://localhost:8087/mcp`（Streamable HTTP），可被支持 MCP 的客户端加载。

### 6.8 座位图选座

```powershell
# 1) 查询座位图（首次访问自动生成 1000 个座位布局）
Invoke-RestMethod 'http://localhost:8080/api/program/programs/1001/seat-map?categoryId=2001'

# 2) 指定座位下单：seatMode=SPECIFIC + seatNos
$body = @{
  programId = 1001; categoryId = 2001; quantity = 2
  ticketUserIds = @($ticketUserId, $ticketUserId2)
  clientToken = [guid]::NewGuid().ToString()
  seatMode = 'SPECIFIC'; seatNos = @('2001-001-001','2001-001-002')
} | ConvertTo-Json
Invoke-RestMethod -Method Post 'http://localhost:8080/api/order/orders' -Headers $headers -ContentType 'application/json' -Body $body

# 3) 自动配座：seatMode=AUTO（不传 seatNos）
# 4) 支付成功后座位自动 锁定→已售；取消/退款自动 回退未售并回补余票
```

完整自动化脚本：`docs/seat-smoke-test.ps1`（覆盖指定选座、重复锁定拒绝、取消回退、自动配座、支付转已售、退款回退）。

### 6.9 Elasticsearch 搜索

```powershell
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
| 访问接口 401 | 除白名单外都需要登录 | 登录后带 `Authorization: Bearer <token>` |
| 库存对不上 | 手动改过 Redis/DB | 重启 program-service 会按 DB 重建 Redis Hash；或等待每日对账日志 |
| AI 返回未配置 | 未设置 AI_API_KEY | 在 `docker/.env` 填写后重启 agent-service |
| 搜索没有结果 / 返回 MySQL 结果 | ES 未启动或客户端不可用 | 查看 program-service 日志 `Elasticsearch 查询失败，降级 MySQL`；确认 ES 9200 健康、`ELASTICSEARCH_URIS` 正确 |
| ES 镜像拉取失败 | Docker Hub 不可达 | 使用 `docker.elastic.co/elasticsearch/elasticsearch:9.4.9`（compose 已配置），或提前 pull 后 tag |

## 8. 验收清单

- [x] `mvn -B -DskipTests package` 全量成功（23 个模块，9 个可执行 fat jar）
- [x] 本机 MySQL 8.0.46 执行 `sql/01~06` 全部成功，种子数据正确（3 节目 / 7 票档 / 10 城市 / 2 账号）
- [x] Eureka 控制台全部服务 UP（gateway + eureka + 7 业务服务）
- [x] 登录、节目列表、下单、支付回调、订单状态、取消订单全链路通过
- [x] 同一 clientToken 重复下单返回同一订单号
- [x] 取消/超时后票档余量恢复（Redis 与 DB 一致：1000 → 999）
- [x] 座位图选座：懒生成 1000 座布局 → 指定选座锁定 → 重复锁定拒绝 → 取消回退 → 自动配座 → 支付转已售 → 退款回退（见 9.3）
- [x] Elasticsearch 搜索：中文关键词/城市/分类/价格排序/分页/实时索引/上下架过滤/ES 故障降级 MySQL（见 9.4）
- [x] 分库分表：订单 2 库 × 4 表、支付 2 库 × 2 表，基因路由、物理分布、服务级读写全部验证通过（见 9.5）
- [x] Kafka 异步落单（V4）：正常链路 / pending 返回 / 重复投递幂等 / 延迟判废 / 死信补偿 / 降级同步全部验证通过（见 9.6）
- [x] RAG v2：SimpleVectorStore + embedding、向量/关键词混合召回 + RRF + 重排、多模型切换与回退全部验证通过（见 9.7）
- [x] AI 三种助手接口可用（DeepSeek 实际返回；SSE 逐字增量正常）
- [x] `/internal/mcp/tools` 返回 8 个工具，传输 streamable-http
- [x] Docker 镜像构建成功（9 个服务镜像），`docker compose up` 12 个容器（含 Elasticsearch）全部启动并通过接口验证（见 9.2）

## 9. 本机实测记录（2026-12-08）

### 9.1 本地进程方式

- 编译：`mvn -B -DskipTests package` → BUILD SUCCESS（JDK 25 编译，`--release 21`）
- 启动：`java -jar` 启动 eureka/gateway/7 个业务服务，端口全部健康检查 200
- 冒烟：`docs/smoke-test.ps1` → 13 个用例全部通过（登录/节目/购票人/下单幂等/支付回调/取消/AI 三助手）
- AI：DeepSeek `deepseek-flash` 返回正常；SSE 流式逐字输出；`/agent/observability/today` 记录 8 次调用、成功率 100%、tokens 统计正常
- MCP：8 个工具注册成功：`getServiceList`、`getServiceHealthOverview`、`getJvmMetrics`、`getGcMetrics`、`getThreadMetrics`、`getCpuMetrics`、`searchLogs`、`searchLogsByTraceId`
- 数据一致性：`d_stock_log` 扣减/释放流水与 Redis Hash、DB `remain_stock` 三者一致
- 本机实际环境：本地 Redis（Memurai）未设置密码；MySQL 口令与各应用密钥一律从 `docker/.env` 读取（该文件被 `.gitignore` 忽略），本文档不记录真实口令

### 9.2 Docker Compose 方式

- 镜像：`docker compose build` 成功构建 9 个服务镜像（`ticket/*:1.0.0`，基础镜像 `eclipse-temurin:21-jre`）
- 编排：`docker compose up -d` 启动 12 个容器（MySQL/Redis/Elasticsearch/Eureka/网关/7 业务服务），MySQL 健康检查通过、初始化脚本自动建库建表；program-service 依赖 ES 健康后启动，启动时自动建索引并全量重建
- 接口验证（宿主机验证端口映射见 `docker/docker-compose.verify.yml`）：
  - `POST /api/user/auth/login` → `code=0`（容器内网关 → 用户服务 → 容器内 MySQL）
  - `GET /api/program/programs` → `code=0, total=3`
  - `POST /api/agent/chat/sync`（rule）→ `code=0`，DeepSeek 返回 1052 字符回答，`d_ai_trace` 记录成功
  - `GET /internal/mcp/tools`（8087）→ `code=0, count=8`
- 说明：若 Docker Hub 无法访问，可先 `docker pull docker.m.daocloud.io/library/eclipse-temurin:21-jre` 并
  `docker tag docker.m.daocloud.io/library/eclipse-temurin:21-jre eclipse-temurin:21-jre`，再执行 compose build。
  ES 镜像走 Elastic 官方仓库（`docker.elastic.co`，当前网络可访问）；若该仓库也不可达，请自备 9.4.9 镜像并改成对应 tag。

### 9.4 Elasticsearch 搜索实测

- 环境：本机 Docker 启动 `elasticsearch:9.4.9`（单节点、512m 堆），program-service 配置 `ELASTICSEARCH_URIS=http://localhost:9200`
- 启动：program-service 启动后自动创建索引 `ticket_program` 并全量索引 3 条种子节目（`_count=3`）
- 关键词：`keyword=周杰伦` → total=1；`keyword=测试ES`（新增节目）→ total=1
- 过滤：`cityId=2`（上海）→ 小王子；`categoryId=3`（儿童亲子）→ 小王子
- 排序/分页：`sort=priceAsc` → 180 / 280 / 680；`page=1&size=2` → total=3、返回 2 条
- 实时同步：管理端新增节目后立即搜索到；停售（status=2）后搜索 total=0，重新上架后恢复 1
- 运维接口：`POST /admin/es/reindex` 返回 3/4；`GET /admin/es/status` 返回 enabled/available/indexName/documentCount
- 降级：`docker stop` ES 后同一关键词查询仍返回正确结果（MySQL LIKE），ES 重启后索引文档 4 条不变

### 9.3 座位图选座实测

- 脚本：`docs/seat-smoke-test.ps1` → 全部用例通过
- 座位图：节目 1001 / 票档 2001 懒生成 1000 个座位（50 排 × 20 座），初始全部未售
- 指定选座：`2001-001-001`、`2001-001-002` 下单 → Redis 锁定 Hash +2、`d_seat.sell_status=1`、余票 1000→998
- 重复锁定：同一座位再次下单返回 `40900`（座位已被占用）
- 取消：座位回到未售 Hash、`d_seat.sell_status=0`、余票回补到 1000
- 自动配座：AUTO 下单自动选出同排连续 2 座；Mock 支付成功后锁定 Hash→已售 Hash、`sell_status=2`
- 退款：已售座位回退未售、余票恢复 1000
- 一致性：`d_stock_log` 明细含 `seat_mode=SPECIFIC/AUTO` 与 `seat_info`；Redis `unsold=1000 / locked=0 / sold=0`
- 本机已有 MySQL/Redis 或本地服务占用默认端口时，可叠加 `docker/docker-compose.verify.yml` 使用错开的宿主机端口
  （13306/26379/18761/28080/1808x）；正常一键部署不需要该文件。

### 9.5 分库分表实测（ShardingSphere-JDBC 5.5.3）

- 实现：公共模块 `ticket-common-sharding`（`ticket.sharding.*` 属性 → YAML 规则 → `DataSource` 自动装配），
  算法 `CompositeModShardingAlgorithm`（复合取模，基因取分片值末 4 位）
- 建表：`sql/04_ticket_order.sql` 建 `ticket_order_0/1` × 3 张逻辑表 × 4 分片 = 24 张物理表；
  `sql/05_ticket_pay.sql` 建 `ticket_pay_0/1` × 2 张逻辑表 × 2 分片 = 8 张物理表
- 分布：`user_id ∈ {1,2,3,4,5,8,9,12}` 下单 8 笔，8 个分片的行数与 `表号 = user_id % 4`、`库号 = (user_id / 4) % 2` 完全一致
- 路由：按 `user_id` 点查、按 `order_number` 点查（末位基因反推）、`client_token + user_id` 幂等查询、
  明细表按 `order_number` 点查、CAS 更新、无分片键统计（广播合并）全部通过
- 服务级：order-service 启动日志出现 `ShardingSphere 分库分表已启用：2 个物理库 × 每逻辑表 4 张分表`；
  `GET /internal/orders/{orderNumber}` → 200，返回真实订单与明细
- 支付：`POST /internal/payments` → 200（`outOrderNo=P+订单号`）；`GET /internal/payments/orders/{orderNumber}` → 200；
  实际落点 `ticket_pay_0.d_pay_bill_1`，与基因 `0001 → 表 1 / 库 0` 吻合
- 回退：`--spring.profiles.active=single-db` 启动成功，日志中不再出现 ShardingSphere，走单库 Hikari

### 9.6 Kafka 异步落单（V4）实测

- 环境：本机嵌入式 Kafka（KRaft，单分区 topic `order-create`），order-service 与 user/program 服务联调
- 正常链路：`POST /order/orders`（programId=1001 / categoryId=2001）→ 扣库存（Feign）→ 发 `order-create`
  → 消费者日志 `异步落单完成 orderNumber=... lag=283ms` → 请求线程日志 `异步落单已被消费方确认` → HTTP 200，
  响应 `pending=false`，`GET /internal/orders/{orderNumber}` 返回订单与明细，`d_ticket_category` 余量 999 → 998
- pending 分支：`--ticket.order.async.confirm-timeout-ms=0` 重启后再下单 → 响应 `pending=true`（只等 broker ack），
  2 秒后 `GET /internal/orders/{orderNumber}` 已能查到订单
- 幂等：同一订单事件重复投递 → 消费者日志 `订单事件重复投递，已落库忽略`，`d_order` 仍只有一条
- 延迟判废：投递一条 `createdAt` 滞后 167s 的事件 → `订单事件延迟 167337ms 超过阈值 5000ms，已判废并释放库存`，
  订单落「已取消」并触发库存释放补偿
- 死信：投递 `program_title` 超长（480 字符 > varchar(200)）的事件 → 容器重试 2 次 → 投递 `order-create.DLT`
  → 死信监听器日志 `异步落单进入死信，已释放库存与幂等键`
- 降级：Kafka 不可达时下单自动走同步落库（日志 `下单事件发送失败，降级同步落库`），接口仍返回 200

### 9.7 RAG v2（向量 + 混合检索 + 多模型）实测

- 启动：agent-service 日志 `规则知识库加载完成，共 11 个片段` → `本地哈希 embedding，维度 512` → `向量索引构建完成，片段数 11`
- 混合检索：`GET /agent/rag/search?q=退票手续费` 返回 `mode=HYBRID`，Top1 为「退票时间与手续费」，
  `score=0.6762 / coverage=0.6 / vectorSimilarity=0.4811 / rrfScore=0.0328`
- 多模型清单：`GET /agent/models` 返回 `deepseek-chat(默认, 可用)`、`qwen-max(不可用)`（未配 QWEN_API_KEY）
- 模型回退：请求体 `{"type":"rule","model":"qwen-max","message":"退票手续费怎么收"}` → 日志
  `请求的模型不可用，回退默认模型 requested=qwen-max default=deepseek-chat` → 用 deepseek-chat 正常返回
  （答案引用的是混合检索召回的【片段1：退票时间与手续费】）
- 无 Key 离线：清空 `AI_API_KEY` 后同一请求返回「当前未配置 AI 模型」+ 混合检索命中的规则原文，
  调用链路 `d_ai_trace.model` 记为 `rag-hybrid`

## 10. 已知限制

1. **版本矩阵**：已对齐 Spring Boot 4.2.0 + Spring Cloud 2026.0.0 + Spring AI 2.1.0，`spring.cloud.compatibility-verifier`
   保持默认开启。Boot 4.2 会带来 Framework 7.1 / Security 7.2 / Kafka 4.2 等传递升级；升级版本后请执行
   `tools/ci/verify-matrix.ps1` 与本文档的启动冒烟矩阵。
2. **Docker 镜像来源**：Docker Hub 在当前网络下无法直接访问，验证时使用了国内镜像站拉取 `eclipse-temurin:21-jre`；
   正常网络环境直接 compose build 即可。
3. **自动化测试**：已加入 JUnit 5 单元测试（94 个，覆盖订单状态机/对账分类/AI 评测与防护/告警状态机/签名验签等），
   `mvn test` 全绿；端到端链路仍以 `docs/smoke-test.ps1` 与 `tools/chaos/` 脚本验证。
4. **功能取舍**：参考实现的支付宝真实支付未 1:1 复刻；ES 搜索、ShardingSphere 分库分表、Kafka 异步落单（V4）已实现
   （见 9.4 / 9.5 / 9.6）。场馆座位图选座已实现（三 Hash + Lua，见 `03-seat-selection.md`），其余保留票档库存 + Lua 原子扣减 +
   Mock/支付宝扩展点，并在架构文档第 9 节给出差异与升级路径。

