# Ticket-System 性能压测方法与记录

> 状态（2026-12-09 12:20 实测，历史记录）：已在**全量链路**上跑出真实数据——ES 检索开启、Kafka 异步落单开启、
> 订单分库分表开启，6 个服务（eureka/gateway/user/program/pay/order）本机进程运行。
> 第 6 节是 2026-12-09 版本的实测结果，文末多账号/前后对照分别是 2026-12-12、2026-12-13 的测量；
> **这些数字不是当前 HEAD 的容量保证**，引用前请看各节的日期与版本说明；当前交易实现见 `architecture/01-architecture-design.md`。
> 第 6.3 节是配套一致性核对；第 9 节写清口径与不能外推的部分。
> 复现脚本：`tools/loadtest/start-chain.ps1`（启动链路）+ `tools/loadtest/LoadTest.java`（压测；当前参数见 `--help` 与 `tools/README.md`）。
> 性能目标与分阶段改造路线见 [performance-roadmap.md](performance-roadmap.md)。

## 1. 目标与判定口径

目标：把"接口能跑"变成"有吞吐/延迟数字、有调优前后对比"，为容量评估、超时配置和故障演练提供基线。

| 口径 | 定义 | 用途 |
|---|---|---|
| 成功 | HTTP 200 且响应体 `code == 0` | 与 API 契约一致；限流/库存不足不算成功 |
| 成功率 | 成功请求数 / 总请求数 | 本次默认判定阈值：**≥ 99% 通过** |
| 吞吐 QPS | 总请求数 / 实际耗时（秒） | 容量基线 |
| 成功 QPS | 成功请求数 / 实际耗时（秒） | 排除受控失败后的有效容量 |
| 延迟分位数 | p50 / p95 / p99 / max（毫秒） | p99 用于超时与扩容判断，p95 观察整体劣化 |

判定是工具自动输出的：一行 `判定: 通过/不通过`，退出码 `0/1`，便于脚本化回归。
参数错误退出码 2，预检失败 3，JSON 写入失败 4。

## 2. 环境要求

| 项 | 要求 | 说明 |
|---|---|---|
| JDK | 21+ | 只依赖 JDK 标准库；`java tools/loadtest/LoadTest.java ...` 直接跑，无需编译产物 |
| 服务端 | eureka + gateway + program/order/pay（下单链路还要 user、Kafka） | 网关 8080 必须可访问 |
| 数据库 | MySQL/Redis 已启动；`sql/` 已初始化 | 下单场景需要真实库存 |
| 账号数据 | 一个可登录用户 + 至少一个购票人 | 购票人必须属于该用户 |
| 机器 | 客户端与服务端同机时结论要注明 | 同机会争抢 CPU/磁盘，QPS 会偏低 |

### 2.1 压测前的三个坑

1. **网关限流**：创建订单和一般订单接口共享每用户 60 次/分钟，订单状态查询另计每用户 120 次/分钟。
   节目浏览默认每分钟 1,200 次，已验证会话按账户计数，匿名请求按 IP 计数。
   Redis 动态规则优先，启用时在管理端修改额度。使用静态规则时，可通过
   `GATEWAY_RATE_LIMIT_PROGRAM`、`GATEWAY_RATE_LIMIT_ORDER`、`GATEWAY_RATE_LIMIT_ORDER_STATUS` 调节额度。
   已初始化的定制化库可按需执行 [默认限流规则迁移](../sql/migrations/20261213-gateway-rate-limit-defaults.sql)，
   然后重启定制化服务发布规则。
   高并发下单会大量返回 `HTTP 429`（body `code=42900`），这是受控失败，不是系统故障。
   做容量基线时可调大当前生效的订单限流额度，或在隔离环境临时设置 `GATEWAY_RATE_LIMIT_ENABLED=false`，
   并在结果表里记录该配置。
2. **库存消耗**：`order-create` 每个请求都会真实扣 1 张票并生成订单。库存不足后失败码为 `40903`。
   压测前确认票档 `remain_stock` 足够，或接受"库存耗尽后的失败"并单独统计。
3. **JWT 过期**：默认 120 分钟。长压测前重新登录拿 token；不要把 token 写进脚本/文档。

## 3. 场景定义

| 场景 | 请求 | 成功判定 | 说明 |
|---|---|---|---|
| `read-programs` | `GET /api/program/programs?page=1..5&size=10[&keyword=...]` | HTTP 200 且 `code==0` | 随机翻页 + 随机关键词，覆盖空关键词与中文 URL 编码 |
| `order-create` | `POST /api/order/orders`，见下方 body | HTTP 200 且 `code==0` | 每次新 `clientToken`，真实下单；不是幂等测试 |
| `mixed` | 按 `--read-ratio` 混合（默认 80% 读 / 20% 下单） | 同各自场景 | 更接近真实流量；下单部分同样消耗库存 |

下单请求 body（与 `CreateOrderRequest` 对齐）：

```json
{
  "programId": 1001,
  "categoryId": 2001,
  "quantity": 1,
  "ticketUserIds": [12],
  "clientToken": "lt-<uuid>",
  "seatMode": "NONE"
}
```

> 说明：订单服务要求 `ticketUserIds.size() == quantity`，工具固定 `quantity=1`，因此只使用
> `--ticket-user-ids` 的第一个 ID（传多个会提示）。要压多张票请扩展源码。

## 4. 指标定义与"为什么这样统计"

| 指标 | 定义 | 为什么需要 |
|---|---|---|
| QPS | 总请求 / 实际耗时 | 最直观的吞吐；注意实际耗时包含 ramp 爬坡 |
| 成功率 | 成功 / 总请求 | 判定主指标，口径固定为 `HTTP 200 且 code==0` |
| p50 | 50% 请求不慢于该值 | 代表"典型用户体验" |
| p95 | 95% 请求不慢于该值 | 观察整体是否劣化 |
| p99 | 99% 请求不慢于该值 | **长尾**；平均延迟会被大量快请求稀释，P99 才是超时/扩容依据 |
| max | 最慢一次 | 定位极端个案（GC、锁等待、冷启动） |
| 失败分类 | HTTP 状态码 + 业务 code 双维度 | 见下 |

**为什么按 HTTP 状态码 + 业务 code 双维度分类**：本项目业务失败多数是 `HTTP 200 + code!=0`
（`GlobalExceptionHandler`），只看 HTTP 会把"余票不足/重复提交"误判成成功；而网关限流是
`HTTP 429`（body `code=42900`），只看业务 code 又会漏掉。两个维度都记录才能区分
"系统坏了"（5xx/连接失败）和"业务按预期拒绝"（40903/40901/429）。

工具保留最多 10 条错误样例（场景、HTTP、业务码、分类、消息、延迟），用于定位第一现场；
完整分布看分类计数。

## 5. 复现命令

### 5.1 准备 JWT 与购票人

```powershell
$BaseUrl = 'http://localhost:8080'
$login = Invoke-RestMethod -Method Post -Uri "$BaseUrl/api/user/auth/login" `
    -ContentType 'application/json' -Body '{"mobile":"13900000000","password":"123456"}'
$env:LT_JWT = $login.data.token

$headers = @{ Authorization = "Bearer $env:LT_JWT" }
$ticketUsers = Invoke-RestMethod -Uri "$BaseUrl/api/user/ticket-users" -Headers $headers
$env:LT_TICKET_USER_IDS = ($ticketUsers.data | Select-Object -First 1).id
```

### 5.2 读场景（无需 token）

```powershell
java tools\loadtest\LoadTest.java `
    --scenario read-programs --concurrency 50 --duration-seconds 60 `
    --output-json tools\loadtest\result-read.json
```

### 5.3 下单场景（需要 token + 购票人 + 足够库存）

```powershell
java tools\loadtest\LoadTest.java `
    --scenario order-create --token $env:LT_JWT `
    --program-id 1001 --ticket-user-ids $env:LT_TICKET_USER_IDS `
    --concurrency 10 --duration-seconds 60 --timeout-ms 5000 `
    --output-json tools\loadtest\result-order.json
```

`--category-id` 不传（或传 0）时，工具会先请求 `/api/program/programs/{programId}/categories` 自动解析票档。

### 5.4 混合场景（推荐用于容量基线）

```powershell
java tools\loadtest\LoadTest.java `
    --scenario mixed --read-ratio 80 --token $env:LT_JWT `
    --program-id 1001 --ticket-user-ids $env:LT_TICKET_USER_IDS `
    --concurrency 40 --ramp-seconds 10 --duration-seconds 120 `
    --output-json tools\loadtest\result-mixed.json
```

### 5.5 阶梯压测

依次执行 20 / 50 / 100 / 200 并发，每档 60~120 秒，记录每档 QPS、p99 与失败分类；
QPS 不再上升而 p99 明显上升的拐点就是当前配置的容量上界。

### 5.6 常用参数速查

| 参数 | 默认 | 说明 |
|---|---|---|
| `--base-url` | `http://localhost:8080` | 网关地址 |
| `--scenario` | `read-programs` | `read-programs` / `order-create` / `mixed` |
| `--concurrency` | 20 | 1~2000，虚拟线程 |
| `--duration-seconds` | 30 | 总时长（含 ramp） |
| `--ramp-seconds` | 0 | 必须小于总时长 |
| `--timeout-ms` | 3000 | 单请求超时 |
| `--read-ratio` | 80 | mixed 读占比 |
| `--output-json` | 无 | 机器可读结果，目录不存在会自动创建 |
| `--token` | 无 | 下单/混合必填 |
| `--program-id` / `--category-id` | 1001 / 0 | 0 = 自动解析 |
| `--ticket-user-ids` | 无 | 下单/混合必填，quantity 固定 1 |
| `--users-file` | 无 | 多账号文件，每行 `JWT,购票人ID`；与 `--token`/`--ticket-user-ids` 互斥，并发数不能超过账号数 |
| `--show-time-id` | 无 | 购票场次 ID；多场次活动应指定 |
| `--settlement-timeout-ms` | 0 | 按状态接口采样前 250 个受理订单，0 关闭 |

运行 `java tools\loadtest\LoadTest.java --help` 可看完整中文帮助。多账号压测示例见 `tools/README.md`“多账号同场次”一节。

## 6. 实测结果（2026-12-09）

### 6.1 环境与口径

| 项 | 值 |
|---|---|
| 机器 | 本机 Windows，客户端与服务端**同机** |
| 服务端 | 6 个 Spring Boot 进程（eureka/gateway/user/program/pay/order），JDK 25 运行、`--release 21` 编译 |
| 存储 | MySQL 8.0.46（本机服务）、Memurai/Redis（本机服务） |
| 中间件 | Kafka 容器（9092）、Elasticsearch 容器（9200），集群 status green、`ticket_program` 索引 7 条文档 |
| 链路形态 | **全量**：`PROGRAM_ES_ENABLED=true`、`ORDER_ASYNC_ENABLED=true`、`ticket.sharding.enabled=true` |
| 限流 | 网关 `/api/order/**` 与 `/api/program/**` 放大到 **100000/分钟**（压测口径，**非生产配置**） |
| 库存 | 节目 1001 / 票档 2001，`total_stock=1000`，压测前 `remain_stock=999` |
| 数据 | 单一用户（13900000000）+ 单一购票人；`clientToken` 每请求唯一 |

### 6.2 结果

| 日期 | 场景 | 并发 | 时长 | 总请求 | 成功率 | QPS | p50 | p95 | p99 | max | 判定 |
|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---|
| 12-09 | read-programs | 20 | 30s | 19,550 | 100.00% | **651.43** | 20.1ms | 89.6ms | 148.6ms | 335.1ms | 通过 |
| 12-09 | order-create | 10 | 15s | 163 | 100.00% | **10.20** | 996.2ms | 1099.5ms | 1168.8ms | 1170.8ms | 通过 |
| 12-09 | order-create | 20 | 15s | 246 | 100.00% | **15.08** | 1334.7ms | 1386.8ms | 1411.2ms | 1412.5ms | 通过 |

原始 JSON：`tools/loadtest/result-read-c20.json`、`result-order-c10.json`、`result-order-c20.json`。

### 6.3 配套一致性核对（比 QPS 更重要）

> 以下为 2026-12-09 版本（当时 Redis 余票缓存参与写路径、尚无 `d_order_request`）。当前 HEAD 库存权威在 MySQL，
> 写路径不再维护 Redis 余票 Hash；Redis/DB 对照数字仅作历史记录。

压测窗口 12:20–12:24，共 **409 笔**真实下单（163 + 246）。压测前后各跑一次
`tools/chaos/check-consistency.sql`（分片布局 CORE + OUTBOX 段），核对结果：

| 核对项 | 结果 |
|---|---|
| 新增超卖（A1 / A1B / A1C） | **0**：票档余量始终在 [0, total] 内，累计扣减 - 释放 = 410 ≤ 1000 |
| 订单-库存对应 | 409 条压测扣减流水，`remain_after` 从 998 连续降到 **590**，无跳号、无重复扣减 |
| 当时 Redis 与 DB 一致 | Redis `ticket:stock:1001[2001]=590`，DB `d_ticket_category.remain_stock=590` |
| 发件箱积压/死信 | 410 条事件**全部 status=2（已确认）**，status 0/1/3 均为 0 条 |
| A3（扣减无订单）/ A4（取消无释放） | 与压测前**完全一致**的 3 条历史违规（12-08 19:48、12-08 22:44、12-09 11:50，均在压测窗口之前），**新增 0 条** |
| A2 / A2B / A5 | 0 条违规 |

> 这 3 条历史违规是 12-08 手工调试遗留数据，不是本次压测产生的。`check-consistency.sql`
> 自带 60s~10min 时间缓冲，用于避免把在途异步落单误判成丢单；压测后再次核对仍只有这 3 条。

### 6.4 历史发现（2026-12-09）：下单 QPS 被「用户+节目」维度的锁串行化

下列分析对应 2026-12-09 的版本。当前 HEAD 已删除该下单 `@DistributedLock`，改用 `d_order_request` 持久化请求、
分片唯一键、条件更新和库存事务。多账号复测记录在本文末尾。

并发从 10 翻到 20，QPS 只从 10.20 涨到 15.08，p50 从 996ms 涨到 1335ms。原因是当时下单入口的
`@DistributedLock(key = "'order:create:' + #command.userId() + ':' + #programId")` 把**同一用户同一节目**
的请求串行化——本压测只有一个用户，并发上限≈1/单笔耗时。

这在当时是**设计预期**（防同用户重复下单与超卖补偿），不是缺陷；但它意味着：

- 单用户下单吞吐不能代表「系统下单容量」；
- 多用户容量需为每个并发 worker 准备独立账号。工具用法和本地实测见 [多账号容量复测](#多账号容量复测)；
- 读路径不受该锁影响，读 QPS 650 更能代表这套配置的 HTTP / 缓存 / ES 能力。

### 6.5 结果文件命名与提交

JSON 按 `tools/loadtest/result-{场景}-c{并发}.json` 命名保存即可。
`tools/loadtest/result-*.json` 属于压测产物，**不要提交到仓库**（提交前请自行确认）。

## 6.6 结果记录模板（保留给后续批次）

每次压测按下表记录；环境列必须写清"本机/Docker/远程、服务端与客户端是否同机、限流配置"。

| 日期 | 环境 | 场景 | 并发 | 时长 | QPS | 成功率 | p50 | p95 | p99 | max | 备注 |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 待实测 | 本机 · 服务端+客户端同机 · 限流默认 | read-programs | 50 | 60s | — | — | — | — | — | — | — |
| 待实测 | 本机 · 服务端+客户端同机 · 限流默认 | order-create | 10 | 60s | — | — | — | — | — | — | 库存 N |
| 待实测 | 本机 · 服务端+客户端同机 · 限流默认 | mixed(80/20) | 40 | 120s | — | — | — | — | — | — | ramp 10s |

JSON 结果建议按 `tools/loadtest/result-{场景}-{并发}-{日期}.json` 命名保存，便于回归对比。
注意 `tools/loadtest/` 下生成的 `result-*.json` 属于压测产物，不建议提交到仓库（可在 `.gitignore` 忽略，
但按本任务边界未改 `.gitignore`，提交前请自行确认）。

## 7. 瓶颈分析模板

按"现象 → 验证 → 可能原因 → 处理"记录，避免凭感觉调参。

| 现象 | 验证手段 | 常见原因 | 处理方向 |
|---|---|---|---|
| QPS 上不去、CPU 不高 | 看客户端是否单机瓶颈；`docker stats` 看容器 | 客户端与网关同机、虚拟线程数/文件句柄、HttpClient 连接 | 增加并发、分开施压机、观察客户端 CPU |
| p99 高但 p50 正常 | 看错误样例、GC 日志、慢 SQL | GC 停顿、锁等待、连接池不足、个别慢请求 | 开 GC 日志、看 HikariCP 活跃连接、看 `SHARDING_SQL_SHOW` |
| HTTP 429 比例高 | 看响应 `X-RateLimit-*`、网关日志 `网关限流命中` | 触到 `order/pay/program-read` 限流规则 | 调大规则或关闭限流后复测，并在结果中注明 |
| 下单成功率低且以 40903 为主 | 看 `d_ticket_category.remain_stock`、失败分类 | 库存耗尽 | 补库存/换票档；或接受并单独统计 |
| 下单 5xx / 503 | 看 order/program 日志 `traceId`；看 Redis/MySQL 是否健康 | 库存/预占行锁等待、Feign 超时、Kafka 抖动、会话或锁 Redis 故障 | 结合 `docs/chaos.md` 的故障矩阵定位 |
| 读接口慢但 DB 不忙 | Redis 命中率、缓存回源日志 | 缓存失效/回源、布隆过滤器、本地锁单飞 | 预热、查缓存 key TTL、看 Redis 延迟 |
| 吞吐随并发线性掉、p99 暴涨 | 看 Tomcat/Netty 线程、连接数、`ss -s` | 连接池/线程池打满 | 调整池大小，做阶梯压测找拐点 |
| 成功率抖动、失败分类散 | 看错误样例与时间分布 | Kafka 异步 pending、超时关单、重试 | 关注订单 `pending` 与 Outbox 重投日志 |

调优必须一次只改一个变量，并记录变更与配置 diff。

## 8. 调优前后对比模板

| 项 | 调优前 | 调优后 | 变化 | 判定 |
|---|---|---|---|---|
| 配置/变更 | 记录 commit、JVM、连接池、限流、并发 | 同上 | — | — |
| QPS | — | — | — | 提升 ≥ 10% |
| 成功率 | — | — | — | 不低于调优前 |
| p95 / p99 | — | — | — | p99 改善或持平 |
| 资源 | CPU/内存/连接数 | 同上 | — | 无异常增长 |

结论栏写"是否可接受"与依据（例如 p99 从 800ms 降到 300ms，成功率保持 99.9%）。

## 9. 已知限制与诚实声明

1. **已实测（历史版本）**：第 6 节数字对应 2026-12-09 版本（当时 Redis 余票缓存参与写路径、尚无 `d_order_request`/发件箱改造），
   覆盖范围有限（单机、单用户、单票档、15~30s）；文末 12-12/12-13 数字对应各自提交与配置。它们都不是当前 HEAD 的容量承诺。
   第 6.6 节保留结果记录模板供后续批次继续填写。
2. **单机施压 ≠ 生产容量**：客户端与服务端同机，结果偏保守；不能直接外推生产 QPS。
3. **工具定位**：单文件、零依赖，适合本地回归与故障演练，不替代 JMeter/wrk 等多机专业压测。
4. **下单场景会真实写库**：请在测试库/测试票档上执行；不要对生产环境跑 `order-create`。
5. **未覆盖**：HTTP/2、TLS、AI 接口（依赖外部模型，延迟受网络影响）、WebSocket/SSE。
6. **JWT 有效期**：默认 120 分钟；长稳压测需中途重新登录。

## 多账号同场次争抢（2026-12-12）

8 个真实登录测试账号经网关抢同一场次的 25 张票，持续 8 秒。337 次请求中，25 次受理，
312 次返回余票不足，限流 0 次。25 个样本全数建单，建单失败和轮询超时均为 0。
受理 p95 为 699.8ms，查到建单 p95 为 1934.1ms（包括状态轮询间隔）。
MySQL 中有 25 条扣减流水，票档余量为 0。该场景验证了限量争抢时的数据一致性，容量基线需用充足库存单独测量。

## 多账号容量复测

2026-12-12 在 Windows Docker Desktop 本机运行网关、用户、节目、订单和支付服务，容器提供 MySQL 8.4、Redis 7.4 和 Kafka 3.9.1。主机为 i5-12450HX（8 核 12 线程），压测客户端与服务同机。使用场次 `3001`，每档独立创建一个库存 100,000 的票档，固定每单一张票，关闭网关限流和追踪采样，保留默认 Kafka 异步建单。

先用 8 并发预热 15 秒，再依次测单账号 16 并发和多账号 4、8、16、32 并发。各档发压 12 秒，吞吐分母为压测器实际耗时，包含在途请求收尾。受理 p95 来自该档全部 HTTP 请求，建单 p95 来自前 250 个受理样本的状态轮询，从发出下单请求计时。

| 账号 / 并发 | 受理数 | MySQL 建单数 | 落库单/秒 | 受理 p95 | 建单 p95 |
|---|---:|---:|---:|---:|---:|
| 1 / 16 | 295 | 295 | 23.80 | 886.2 ms | 3403.5 ms |
| 4 / 4 | 332 | 332 | 27.28 | 199.7 ms | 736.4 ms |
| 8 / 8 | 405 | 405 | 33.37 | 377.9 ms | 2489.7 ms |
| 16 / 16 | 445 | 445 | 35.80 | 772.3 ms | 1938.7 ms |
| 32 / 32 | 271 | 271 | 21.19 | 3402.3 ms | 7163.2 ms |

最终验收五档共受理并建单 1,748 笔。核对八张订单明细分片和库存流水，每张订单对应一笔有效扣减，各档库存余量与实际售出量一致。各档均无 HTTP 或业务失败，无建单采样失败或超时。

同为 16 并发，独立账号的落库吞吐是单账号的约 1.50 倍。开发期间同口径的首轮对照为 20.80 与 38.27 单/秒。两轮在 32 并发均出现吞吐回落，此容量口径限于单机、同场同票档及短时窗口。

```powershell
mvn -B -ntp -Pintegration "-Dit.test=CapacityIT" "-Dticket.benchmark=true" verify
```

现在该命令执行下方前后对照使用的新版测试矩阵，报告输出到 `ticket-integration/target/capacity/local/`。
用 `-Dticket.benchmark.label=<标签>` 为每轮保留独立报告。

## 32 并发回落归因（代码级定位）

> 状态：**旧版代码推断**。以下分析对应 2026-12-12 短时压测。32 并发时的吞吐回落可能涉及多个资源，
> 需要用运行时指标和单变量实验验证归因。

**现象**：`多账号容量复测`里，16/16 档落库 35.80 单/秒、受理 p95 772ms；32/32 档回落到 21.19 单/秒、受理 p95 3402ms。
吞吐「回落」而非「饱和」，说明进入的是争抢/排队区间，而不是某个固定上限。

**证据链（按请求路径）**：

1. `CapacityIT.run()` 每档只 `INSERT` 一个票档 `category`，该档内**所有并发账号都买同一个 `category_id`**。
2. 扣减库存发生在节目服务 `StockDbService.deduct()`：先 `categoryMapper.lockById(categoryId)` 执行
   `SELECT id FROM d_ticket_category WHERE id=? FOR UPDATE`，行锁**持有到事务提交**。
3. 同一事务在持有该行锁期间还依次做 `findById(program)`、`showTimes.resolve`、`deductStock` 条件更新、
   `insert(d_stock_log)`、`cacheTasks.enqueue`——锁窗口被这些串行步骤拉长。
4. 于是 32 个并发扣减在**节目服务同一个 `d_ticket_category` 行上排队**；队列越长，受理 p95 越超线性涨，
   固定 12s 窗口内能完整走完的落库数反而变少，表现为「吞吐回落」。

**待验证的候选瓶颈**：同一票档的库存行锁、节目或订单服务的连接池等待、Kafka 消费积压。
旧压测只记录了 HTTP 与落库结果。没有连接超时的记录也可能存在池等待。

**处理与确认实验**（已把相关旋钮暴露为环境变量，默认值不变）：

| 实验 | 变量 | 期望结果 |
|---|---|---|
| A 分散票档 | 让每账号买独立 `category`（改 CapacityIT 或手工多票档） | 32 档不再回落 → 确认单热行锁为主因 |
| B 连接池 | `ORDER_DB_MAX_POOL_SIZE=20` | 单独复测，判断是否改善 |
| C 消费并发 | `ORDER_CREATE_CONSUMER_CONCURRENCY=4` | 单独复测，判断异步落库是否成为上限 |

同一票档的库存写入存在串行点。全站容量还需要通过多场次、多票档和代表性读写比例测量。

## 浏览与热门票档并发前后对照（2026-12-13）

基线使用 `4e9ed3a` 的服务包。优化版缩短了有明确场次、无需选座的库存扣减事务，
并调整节目浏览和订单状态查询的限流规则。测试在同一台 i5-12450HX（8 核 12 线程）的 Windows 主机上依次运行，
服务和施压客户端同机，Docker Desktop 提供 MySQL 8.4、Redis 7.4、Kafka 3.9.1。
沿用异步建单和订单默认分片。节目搜索走 MySQL，追踪采样关闭。

- **默认限流浏览**从同一个回环地址匿名访问节目列表，固定每秒 15 个请求，持续 90 秒。
  成功 QPS 使用业务成功数，p95 只统计成功响应。滑动窗口允许短时突发，90 秒均值随采样起点变化。
- **热门票档下单**关闭网关限流。预热后，8、16、32 个独立账号分别争抢同一票档，每档 60 秒、三轮。
  落库吞吐按发压期间两个 MySQL 已提交订单计数样本的差值计算，丢弃头 2 秒并排除卸压后落库的订单。
  确认建单 p95 来自首 250 笔受理样本，包含状态轮询时间。混合场景使用 32 并发、80% 浏览和 20% 下单。
- **资源指标**记录测试期 MySQL 全局行锁等待次数和累计等待时长，以及节目服务连接池等待和 Kafka lag 的采样峰值。
  MySQL 等待时长跨线程累加。订单分片连接池未暴露 Hikari 等待指标，报告以 `-1` 标记。

### 同出口浏览

| 默认配置 | 成功 / 请求数 | HTTP 429 | 成功 QPS | 成功响应 p95 |
|---|---:|---:|---:|---:|
| 优化前 | 599 / 1,350 | 751 | 6.66 | 38.54 ms |
| 优化后 | 1,350 / 1,350 | 0 | 15.00 | 35.92 ms |

相同施压速率下有效吞吐达到原来的 2.25 倍。这组结果验证了 15 QPS 的同出口持续浏览，节目服务读请求的容量上限仍需单独测量。

### 同票档下单

以下数据是三轮各自指标的中位数，两个版本都使用一个 Kafka 分区。混合场景各测一轮。

| 场景 | 落库单/秒 · 基线 | 落库单/秒 · 调整后 | 确认建单 p95 · 基线 | 确认建单 p95 · 调整后 |
|---|---:|---:|---:|---:|
| 8 并发 | 30.29 | 30.32 | 2.42 s | 2.98 s |
| 16 并发 | 40.32 | 37.38 | 4.03 s | 5.21 s |
| 32 并发 | 38.20 | 30.01 | 4.54 s | 5.90 s |
| 32 并发混合 | 33.74 | 26.17 | 4.22 s | 8.72 s |

32 并发时，调整后的 MySQL 全局行锁累计等待时长中位数从 496.94 s 降为 479.17 s，
Kafka 积压采样峰值的中位数从 371 增至 719。日志显示 `order-create` 只有一个分区，
两个消费线程里只有一个实际收到分区。两版共三轮 32 并发分别受理并建成 8,092、8,361 单，
但调整后的稳定窗口落库速度更慢。单分区对照未达到吞吐或延迟至少改善 10% 的验收目标。

九档纯下单加一档混合的库存与订单核对均通过。纯下单阶段与混合阶段分别统计业务失败、HTTP 失败和建单采样结果，
两版的这些阶段均无失败或采样超时。商务链路、并发抢票和兼容保留的 Redis Lua 脚本回归（`RedisLuaIT`）也已通过。

### 两分区验证

补充测试只测 32 并发，每档仍有三轮、每轮 60 秒。将新建 `order-create` 从一分区改为两分区，
消费线程配置保持 2。启用条件扣减 SQL 时，Kafka 积压采样峰值的中位数从 719 条降为 10 条，
落库吞吐为 36.91 单/秒，确认建单 p95 为 5.05 s。相比原基线仍未达到端到端提速阈值。

条件扣减 SQL 通过 `PROGRAM_STOCK_CONDITIONAL_DEDUCT_ENABLED=true` 启用，默认保留原库存扣减路径。
最终保留原库存扣减路径并用两分区复测。三轮共受理并建成 6,436 单，库存核对通过。
落库吞吐中位数为 **35.41 单/秒**，确认建单 p95 为 **4.98 s**，Kafka 积压采样峰值中位数为 **12 条**。
原基线分别为 38.20 单/秒、4.54 s 和 371 条。两分区显著减轻了积压，整体落库吞吐和延迟未达到提速目标。
节目服务连接池等待数的采样峰值中位数仍为 20，MySQL 全局行锁累计等待时长中位数为 502.62 s。

因此 Compose 默认仍使用单分区。可以设置 `TICKET_KAFKA_NUM_PARTITIONS=2` 重新验证，
该设置供 Kafka 创建新主题使用。已有主题的扩分区需要另外操作。

```powershell
mvn -B -ntp -Pintegration "-Dit.test=CapacityIT" "-Dticket.benchmark=true" "-Dticket.benchmark.conditionalDeduct=true" "-Dticket.benchmark.label=optimized" verify
mvn -B -ntp -Pintegration "-Dit.test=CapacityIT#measuresIndependentBuyers" "-Dticket.benchmark=true" "-Dticket.benchmark.concurrency=32" "-Dticket.benchmark.kafkaPartitions=2" "-Dticket.benchmark.label=default-2p" verify
mvn -B -ntp -Pintegration "-Dit.test=ConcurrencyIT,CommerceIT,RedisLuaIT" verify
```

前后可使用同一份测试代码。先在基线提交构建服务包，保留网关、用户、节目、订单、支付五个
`ticket-*-1.0.0.jar`，通过 `-Dticket.test.jarDirectory=<基线包目录>` 指定该目录。
容量报告位于 `ticket-integration/target/capacity/<标签>/`。

## Phase 0 真实压测基线（2026-12-18）

### 环境、配置与口径

- 主机：i5-12450HX（8 核 12 线程）、31.7GB 内存，Windows Docker Desktop 29.8.2；施压客户端与服务进程同机。
- 容器：MySQL 8.4、Redis 7.4、Kafka 3.9.1；服务为 user/program/order/pay/ticket/gateway 六进程；
  机器上另有本项目旧 Compose 容器常驻（19 个 Docker 容器），因此结果偏保守。
- 代码：当前 HEAD（含 `f97e6b2` 下单等待/库存锁、`bbe7214` 列表缓存/幂等查询合并、`456e253` 风控缓存/黑名单批量、
  `890f906` Kafka 监听容器修复、`d174b59` 配额行锁死锁修复）。**这是后续优化的基线，不是优化前版本。**
- 配置：关闭网关限流；容量压测临时关闭风控规则、将票档测试库存设为 100,000、账号/证件额度调到 100,000
  （避免限购/验证码保护拒绝压测流量）；关闭追踪采样；Kafka `order-create` 默认 1 分区；
  `ticket.program.stock.conditional-deduct-enabled=false`。
- 账号：32 个独立账号各配一个购票人；每个阶段新建一个票档，所有账号争抢同一票档。
- 延迟口径：`successQps`、`p50/p95/p99` 是客户端 HTTP 受理耗时；`createdP95` 是前 250 个受理订单
  轮询到落库的端到端确认耗时（包含轮询间隔，不等同于服务端处理耗时）。

### 结果（重复 3 轮）

| 阶段 | 成功请求 / 成功 QPS | p50 | p95 | p99 | 确认建单 p95 |
|---|---:|---:|---:|---:|---:|
| 预热 `warmup` | 190 / 12.30 | 547ms | 1037ms | 2446ms | 2938ms |
| 单账号 16 并发 `single-16` | 260 / 20.26 | 751ms | 971ms | 1257ms | 5046ms |
| 多账号 8 并发 r1/r2/r3 | 24.06 / 28.58 / 28.30 QPS | 341/307/306ms | 454/359/376ms | 565/387/408ms | 2453/2418/2400ms |
| 多账号 16 并发 r1/r2/r3 | 36.77 / 41.90 / 39.68 QPS | 414/370/395ms | 593/459/506ms | 689/522/605ms | 5129/4005/4157ms |
| 多账号 32 并发 r1/r2/r3 | 50.36 / 58.98 / 47.53 QPS | 597/520/638ms | 867/689/979ms | 1427/868/1351ms | 9924/8039/11246ms |

- 多账号 8 并发成功 QPS 约 **28**，16 并发约 **40**，32 并发约 **50**；所有阶段成功率均为 **100%**。
- 32 并发下 p95 约 **0.7~1.0s**，但首次落库确认 p95 约 **8~11s**；建单确认延迟远高于受理延迟。
- 混合 32 并发（80% 浏览 / 20% 下单）共 14,256 请求，整体 235.65 请求/秒，成功率 100%；
  其中浏览 11,418 次、下单 2,838 次，p50 4.84ms（读占主导）、p95 666ms、p99 973ms。
- 默认限流单出口浏览：90 秒 1,350 请求全部成功，无 429，成功 QPS 15.0、p95 14.95ms；
  这是限流值验证，不代表读路径容量上限。

数据库一致性采样（每个阶段）：

- 所有阶段 `accepted == orders == deducted`，`released=0`，无失败提交采样；例如 32 并发 r1 为
  `accepted=3053, orders=3053, deducted=3053`，库余量与 100,000 初始库存一致。
- 32 并发下 MySQL 全局行锁等待约 2,900~3,600 次/阶段、累计 413~458 秒；Kafka 积压峰值约 833~1,056 条
  （1 分区），节目服务连接池等待峰值约 8~13；16 并发下这些指标明显更小（Kafka 峰值约 101~233）。
- 单账号 16 并发受实名额度账户/证件行串行更新影响：QPS 约 20，p95 971ms。

### 结论与下一轮方向

当前基线已经证明系统在真实容器链路下可以稳定达到 **约 50 单/秒受理、100% 成功率**，但 16/32 并发下
MySQL 热行锁、Kafka 单分区积压、节目服务连接池等待和落库确认延迟是主要瓶颈；距离 3~5x/10x 目标需要继续做：

1. 对比验证库存条件扣减路径、缩短扣减事务锁窗口（不改强一致语义）；
2. 评估 Kafka 分区/消费并发与订单服务连接池，减少建单确认长尾；
3. 优化名单/额度/读路径缓存，并继续压测节目/票夹/退票/改签/核销接口；
4. 对热点票档拆分库存写入模型（需单独 ADR 与一致性证明），不属于低风险调参。

报告目录：`ticket-integration/target/capacity/phase0-baseline-20261218/`（本地压测产物，不提交）。
