# tools 使用指南

本目录是可靠性实证工具，不改业务源码，只依赖 JDK 21+ / PowerShell 5.1+ / Docker（可选）/ MySQL 客户端（可选）。

```
tools/
├─ loadtest/
│  ├─ LoadTest.java          零依赖压测器（单文件，java 直接运行）
│  └─ start-chain.ps1        启动压测链路（eureka+gateway/user/program/pay/order）：默认全量（ES+Kafka+分片），-Degraded 走降级
├─ nacos/
│  └─ seed-config.ps1        把 docker/nacos/config 下的 yml 发布到 Nacos（可反复执行）
├─ chaos/
│  ├─ redis-down.ps1         Redis 容器停止/启动/状态
│  ├─ kafka-down.ps1         Kafka 容器停止/启动/状态
│  ├─ duplicate-pay-callback.ps1  重复支付回调幂等验证
│  ├─ check-consistency.sql  8 条一致性断言（A1/A1B/A1C/A2/A2B/A3/A4/A5，分片/单库）
│  ├─ assert-consistency.ps1 只跑断言、不需要 Docker（自动判定分片/单库）
│  └─ run-chaos.ps1          故障演练编排 + PASS/FAIL 摘要
└─ ci/
   ├─ check-secrets.ps1      密钥泄露检查（已知泄露值 / sk- Key / 私钥块 / 字面密钥）
   └─ verify-matrix.ps1      版本矩阵防漂移检查
```

另外 `tools/local-env.ps1`（把手动启动所需的 `docker/.env` 注入当前 PowerShell 窗口）和 `tools/use-java21.ps1`（选择 JDK 21）是本地运行辅助脚本，用法见 [`docs/local-start.md`](../docs/local-start.md)。

详细方法：
- 压测方法论、指标定义与历史实测（按日期标注） → [`docs/performance.md`](../docs/performance.md)
- 故障矩阵、断言说明、恢复步骤与实测记录 → [`docs/chaos.md`](../docs/chaos.md)
- 配置中心（Nacos）用法、热更新验证 → [`docs/deployment.md`](../docs/deployment.md) 的「配置中心」一节

> 验证结论与限制以 [docs/performance.md](../docs/performance.md)、[docs/chaos.md](../docs/chaos.md)、[docs/ai-eval.md](../docs/ai-eval.md) 和 `ticket-integration` 的 `mvn -B -ntp -Pintegration verify` 为准；这些文档按日期标注历史基线，本文不固化具体数字，也不把旧记录当作当前版本验收。脚本本身只是复现/演练入口；容器级故障注入需要 Docker 可用的终端，会真实停止容器（`run-chaos.ps1`），执行前先看 `docs/chaos.md` 的边界与恢复步骤。

## 1. 压测器 `LoadTest.java`

### 1.1 前置条件

- JDK 21。Windows 下执行 `.\tools\use-java21.ps1` 后，`java -version` 和 `mvn -v` 都应显示 Java 21。
- 网关 8080 可访问；`GET /api/program/programs?page=1&size=1` 返回 `code=0`
- 下单场景：登录 JWT、属于该用户的购票人 ID、足够库存；注意网关默认对 `/api/order/**`
  限流 60 次/分钟/用户（高并发会产生 429，需调大或关闭后才是容量基线）。订单状态查询另有 120 次/分钟规则；
  当前生效规则以 Redis 动态规则/管理端配置为准，动态规则优先于 yml 静态规则（见 `docs/deployment.md`）

### 1.2 获取 JWT 与购票人

```powershell
$BaseUrl = 'http://localhost:8080'
$login = Invoke-RestMethod -Method Post -Uri "$BaseUrl/api/user/auth/login" `
    -ContentType 'application/json' -Body '{"account":"13900000000","password":"123456"}'
$env:LT_JWT = $login.data.token

$headers = @{ Authorization = "Bearer $env:LT_JWT" }
$ticketUsers = Invoke-RestMethod -Uri "$BaseUrl/api/user/ticket-users" -Headers $headers
$env:LT_TICKET_USER_IDS = ($ticketUsers.data | Select-Object -First 1).id
```

> `account` 支持手机号或邮箱（旧字段 `mobile` 兼容）；浏览器端使用 `browser-login` 的 HttpOnly Cookie，不适用于压测脚本。token 只放环境变量，不要写进脚本或提交到仓库。

### 1.3 三个场景

```powershell
# 读：无需 token
java tools\loadtest\LoadTest.java --scenario read-programs --concurrency 50 --duration-seconds 60

# 下单：需要 token/购票人；会真实扣库存
java tools\loadtest\LoadTest.java --scenario order-create --token $env:LT_JWT `
    --program-id 1001 --ticket-user-ids $env:LT_TICKET_USER_IDS `
    --concurrency 10 --duration-seconds 60 --output-json tools\loadtest\result-order.json

# 混合：默认 80% 读 / 20% 下单
java tools\loadtest\LoadTest.java --scenario mixed --token $env:LT_JWT `
    --ticket-user-ids $env:LT_TICKET_USER_IDS `
    --concurrency 40 --ramp-seconds 10 --duration-seconds 120
```

完整参数：`java tools\loadtest\LoadTest.java --help`。

### 多账号同场次

在仓库外准备 UTF-8 文件，每行一个测试账号的 `JWT,购票人ID`，不带表头。
测试身份必须来自对应账号。指定场次和票档后可同时记录请求受理延迟和建单确认延迟。
账号和购票人都应唯一。并发数须小于或等于池中账号数，每个 worker 固定使用一个账号。

```powershell
java tools/loadtest/LoadTest.java --scenario order-create --users-file "$env:LT_USERS_FILE" --program-id 1001 --show-time-id 3001 --category-id 2001 --concurrency 8 --duration-seconds 8 --settlement-timeout-ms 12000
```

建单采样按订单状态接口轮询首 250 个已受理订单，确认时间含轮询间隔。
缺票 `40903` 与限流 `429` 在报告中独立计数。用限量库存验证争抢时，综合成功率阈值会计入缺票。

用 Docker 自动生成真实账号并执行同场次容量阶梯。

```powershell
mvn -B -ntp -Pintegration "-Dit.test=CapacityIT" "-Dticket.benchmark=true" verify
```

脚本对比同一账号的并行请求和多账号的独立请求，逐档核对八张订单明细表、库存流水和余量。JSON 报告位于 `ticket-integration/target/capacity/`。

### 1.4 读结果

控制台输出：总请求、成功/失败、成功率、QPS、p50/p95/p99/max、HTTP 状态分布、
业务 code 分布、失败分类、最多 10 条错误样例，最后一行是 `判定: 通过/不通过`。

`--output-json` 会输出机器可读 JSON（目录不存在时自动创建）。退出码：

| 退出码 | 含义 |
|---|---|
| 0 | 成功率 ≥ 99%（HTTP 200 且 code==0） |
| 1 | 成功率 < 99% |
| 2 | 参数错误（中文提示） |
| 3 | 预检失败（网关不可达/票档解析失败） |
| 4 | JSON 写入失败 |

## 2. 故障注入脚本

### 2.1 推荐：一键编排

```powershell
# 交互式：每步确认，手工跑压测
.\tools\chaos\run-chaos.ps1

# 自动：停 Redis 30s → 恢复 → 一致性断言（不自动压测）
.\tools\chaos\run-chaos.ps1 -Auto -Scenario redis

# 自动 + 自动压测（需 token/购票人）
.\tools\chaos\run-chaos.ps1 -Auto -Scenario redis -RunLoadTest -Token $env:LT_JWT -TicketUserIds 12

# 重复支付回调
.\tools\chaos\run-chaos.ps1 -Auto -Scenario callback -OrderNumber <订单号> -Token $env:LT_JWT
```

脚本会：预检网关/Docker/MySQL → 记录一致性基线 → 停止组件 → 打印压测命令（或自动执行）
→ 恢复组件并等待 healthy → 重跑 `check-consistency.sql` → 输出每条断言的"基线/恢复后/新增"
与整场 PASS/FAIL。没有 `mysql.exe` 时断言标记 SKIPPED（不算通过）。

### 2.2 单独使用

```powershell
.\tools\chaos\redis-down.ps1 -Action stop
.\tools\chaos\redis-down.ps1 -Action start
.\tools\chaos\redis-down.ps1 -Action status

.\tools\chaos\kafka-down.ps1 -Action stop
.\tools\chaos\kafka-down.ps1 -Action start

# 重复回调（已知订单号 + JWT）
.\tools\chaos\duplicate-pay-callback.ps1 -OrderNumber <订单号> -Token $env:LT_JWT -Times 5

# 已知支付单号/金额，不需要 JWT
.\tools\chaos\duplicate-pay-callback.ps1 -OutOrderNo P<订单号> -Amount 180 -Times 5
```

容器名默认来自 `docker/docker-compose.yml`（`ticket-redis`、`ticket-kafka`），
本机不是 Docker 方式时脚本会给出提示，可用 `-ContainerName` 覆盖。

### 2.3 一致性 SQL

`check-consistency.sql` 内含分片与单库两套互斥布局，`run-chaos.ps1` 会自动选择并抽取；
手工执行时只复制其中一段（文件头有说明）。每条断言先输出 `@@ASSERT:<ID>`，
**违规明细 0 行 = 通过**；A1~A5 的语义与误报窗口见 [`docs/chaos.md`](../docs/chaos.md) 第 5 节。

## 3. 安全与边界

- 只用于本地/测试环境；故障注入会真实停容器、下单会真实扣库存，不要对生产执行。
- 脚本不修改 Java 源码、pom、yml、sql；只读取 `docker/.env` 中的数据库账号（不打印密码）。
- 演练后务必确认组件已恢复：`.\tools\chaos\redis-down.ps1 -Action status` /
  `kafka-down.ps1 -Action status`。
- 已跑过的验证、环境差异和未覆盖范围见 `docs/chaos.md` 与 `docs/performance.md` 的日期记录；不要用本 README 代替这些记录，也不要把历史结果外推为当前版本保证。
