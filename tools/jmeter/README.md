# JMeter 高并发压测

本目录提供 Apache JMeter 5.6.3 的读、写下单测试计划，用于验证网关到节目/订单链路的真实高并发表现。
JMeter 本体不提交到仓库，请使用已安装的 Apache JMeter。

## 前置

- JDK 21，JMeter 5.6.3；
- 网关可达，默认 `http://localhost:8080`；
- 下单计划需要一个 UTF-8、无表头的 CSV 文件，每行 `jwt,ticketUserId`。令牌与账号数据放在仓库外，禁止提交。

## 测试计划

- `program-read.jmx`：`GET /api/program/programs?page=1&size=20`；
- `order-create.jmx`：`POST /api/order/orders`，每个请求生成新的 `clientToken`。

通用参数（通过 `-J` 传入）：
`host`、`port`、`threads`、`rampup`、`duration`。下单计划额外支持
`usersFile`、`programId`、`categoryId`、`showTimeId`。

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-21'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$env:HEAP = '-Xms1g -Xmx2g'

jmeter -n -t tools\jmeter\program-read.jmx -l read-300.jtl `
  -Jthreads=300 -Jrampup=10 -Jduration=30

jmeter -n -t tools\jmeter\order-create.jmx -l order-300.jtl `
  -Jthreads=300 -Jrampup=10 -Jduration=30 `
  "-JusersFile=E:/path/to/users.csv" -JprogramId=1001 -JcategoryId=2001 -JshowTimeId=3001
```

## 容量口径

做容量压测时，需要临时放宽网关动态限流、临时关闭风控规则、临时提高票务配额和票档库存；
测试完成必须恢复。默认限流下的 429 是业务策略结果，不是系统容量结果。

JTL 的 `success` 和 `failureMessage` 已包含 HTTP 200 与业务 `code=0` 的断言结果；
`tools/jmeter` 只保存计划，不保存令牌、JTL 或压测账号数据。

## 自动化高并发基准

`HighConcurrencyContentionIT` 会自动启动隔离的 `TicketStack`（关闭网关限流、关闭风控规则、
临时调高实名额度），先做 64~256 买家抢 8~32 张票的突发争抢，再用本目录的
`order-create.jmx` 以 128/256 线程持续下单 30 秒，并核对库存流水与订单落库一致性：

```powershell
mvn -B -ntp -Pintegration verify "-Dtest=NoUnitTests" `
    "-Dsurefire.failIfNoSpecifiedTests=false" `
    "-Dit.test=HighConcurrencyContentionIT" "-Dfailsafe.failIfNoSpecifiedTests=false" `
    "-Dticket.benchmark.highConcurrency=true" "-Dticket.benchmark.label=hc-20261220"
```

JMeter 默认路径 `E:/jmeter/apache-jmeter-5.6.3/bin/jmeter.bat`，可用
`-Dticket.benchmark.jmeter=<path>` 覆盖。本轮结果见
[`docs/performance.md`](../../docs/performance.md) 的“热点库存高并发争抢（2026-12-20 补测）”一节。
