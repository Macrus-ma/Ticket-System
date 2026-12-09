# Ticket-System 性能压测方法与记录

> 状态（2026-12-09）：`tools/loadtest/LoadTest.java` 已交付，并用 `E:\JDK\bin\javac.exe --release 21`
> 编译通过；读数逻辑用本地 stub HTTP 服务做过自测。**尚未对真实网关/服务做实测**，本页出现的
> 所有数字表格都是"待填模板"，不是实测结果。正式数据必须在启动完整服务后按第 5 节命令执行并回填。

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

1. **网关限流**：`/api/order/**` 默认 60 次/分钟/用户（`ticket.gateway.rate-limit.rules`）。
   高并发下单会大量返回 `HTTP 429`（body `code=42900`），这是受控失败，不是系统故障。
   做容量基线时要么调大 `GATEWAY_RATE_LIMIT_ORDER`，要么临时 `GATEWAY_RATE_LIMIT_ENABLED=false`，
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

运行 `java tools\loadtest\LoadTest.java --help` 可看完整中文帮助。

## 6. 结果记录模板

每次压测按下表记录；环境列必须写清"本机/Docker/远程、服务端与客户端是否同机、限流配置"。

| 日期 | 环境 | 场景 | 并发 | 时长 | QPS | 成功率 | p50 | p95 | p99 | max | 备注 |
|---|---|---|---|---|---|---:|---:|---:|---:|---:|---:|---:|---|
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
| 下单 5xx / 503 | 看 order/program 日志 `traceId`；看 Redis/MySQL 是否健康 | 库存 Lua、分布式锁、Feign 超时、Kafka 抖动 | 结合 `docs/chaos.md` 的故障矩阵定位 |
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

1. **当前未实测**：交付时本机只确认 MySQL/Redis 在监听，网关 8080 未启动，因此没有任何真实压测数字。
   第 6/8 节是模板，必须启动完整服务后执行第 5 节命令回填。
2. **单机施压 ≠ 生产容量**：客户端与服务端同机，结果偏保守；不能直接外推生产 QPS。
3. **工具定位**：单文件、零依赖，适合本地回归与故障演练，不替代 JMeter/wrk 等多机专业压测。
4. **下单场景会真实写库**：请在测试库/测试票档上执行；不要对生产环境跑 `order-create`。
5. **未覆盖**：HTTP/2、TLS、AI 接口（依赖外部模型，延迟受网络影响）、WebSocket/SSE。
6. **JWT 有效期**：默认 120 分钟；长稳压测需中途重新登录。
