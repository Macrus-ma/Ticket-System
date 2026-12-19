# 本地启动指南（不使用 Docker）

> 适用：Windows 本机已有 MySQL / Redis / RabbitMQ，不用 Docker Desktop。

已经用 Compose 启动项目时，请使用[已有部署更新](deployment.md#已有部署更新)。
> 所有命令都在项目根目录 `E:\code\Ticket-System` 执行（PowerShell）。
> 只想快速跑起来：看 [0. 一分钟版本](#0-一分钟版本)；首次装环境看 [2. 首次准备](#2-首次准备)。

## 0. 一分钟版本

```powershell
# 首次：复制密钥模板并填写真实值（该文件已被 .gitignore 忽略）
copy docker\.env.example docker\.env
notepad docker\.env

# 每次启动（脚本会自动增量 mvn install，然后启动 9 个后端进程并轮询健康状态）
.\docker\start-local.ps1
```

看到 9 行 `=> UP`（eureka、gateway、user、program、trade、notification、pay、agent、admin）即启动完成。不用脚本、想自己逐个 `mvn spring-boot:run` 的，先执行
`. .\tools\local-env.ps1` 把 `docker\.env` 注入当前窗口（详见 [2.1](#21-准备-dockerenv)），并配好服务身份密钥（见 [3.3](#33-手动逐个启动不用脚本时)）。

访问：

| 地址 | 用途 |
|---|---|
| http://localhost:8080/swagger-ui.html | 统一接口文档（**后端调试入口**） |
| http://localhost:8080 | 网关（`/` 会 302 到上面的文档页） |
| http://localhost:5173 | 前端 UI（需另开终端 `cd frontend; npm run dev`） |
| http://localhost:8761 | Eureka 控制台（看服务是否注册成功） |

## 1. 环境要求

| 软件 | 版本 | 必需 | 说明 |
|---|---|---|---|
| JDK | **21** | 是 | 编译目标 21；PATH 里默认不是 21 时用 `TICKET_JAVA_HOME` 指定 |
| Maven | 3.9+ | 是 | 脚本默认用 `E:\Maven\apache-maven-3.9.15\bin\mvn.cmd`，路径不同要改脚本开头的 `$mavenCmd` |
| MySQL | 8.4 | 是 | 端口 3306，需要先执行 `sql\` 初始化脚本 |
| Redis | 7.4 | 是 | 端口 6379（缓存 / 限流 / 分布式锁） |
| RabbitMQ | 4（management） | 是 | 默认 5672 / 管理端口 15672；账号与 `docker\.env` 的 `RABBITMQ_USER/RABBITMQ_PASSWORD` 一致 |
| Node.js | 20+ | 前端才需要 | 只在跑 `frontend/` 时需要 |
| Nacos | 2.5.2 | 否 | 配置中心；没起来服务会用本地 `application.yml`（脚本会打 WARN，属正常降级） |
| Elasticsearch | 9.4.9 | 否 | 节目搜索；不可用时降级 MySQL |

内存建议 ≥ 8GB：本地是 9 个独立 Java 进程（eureka + gateway/user/program/trade/notification/pay/agent/admin），每个约 300~500MB。

> JDK 检查：`java -version`。如果显示 17，设置一次即可：
>
> ```powershell
> $env:TICKET_JAVA_HOME='C:\Users\15989\.jdks\temurin-21.0.13.1'   # 换成你自己的 JDK 21 目录
> ```
>
> 也可以永久设置（用户级环境变量）：`setx TICKET_JAVA_HOME "C:\Users\15989\.jdks\temurin-21.0.13.1"`，
> 之后重开终端生效。`tools\use-java21.ps1` 会校验该目录确实是 JDK 21，不是就直接报错。

## 2. 首次准备

### 2.1 准备 `docker\.env`

```powershell
copy docker\.env.example docker\.env
notepad docker\.env
```

脚本校验这六个必填项（缺任何一个会直接退出并提示）：
`MYSQL_PASSWORD`、`JWT_SECRET`、`DATA_KEY`、`TICKET_ID_HMAC_KEY`、`TICKET_QR_SIGNING_KEY`、`RABBITMQ_PASSWORD`。其余项都有默认值。

`MYSQL_PASSWORD` / `REDIS_PASSWORD` 要填**本机真实密码**，不是模板里的 `change-me-app`：
MySQL 的 `ticket` 账号密码改了这里也要跟着改，否则就是 `Access denied for user 'ticket'`；
本机 Redis 没设密码就把 `REDIS_PASSWORD` 留空（写成 `REDIS_PASSWORD=`），别填占位符。
`RABBITMQ_USER` / `RABBITMQ_PASSWORD` 必须和本机 RabbitMQ 4（或 `docker compose` 的 rabbitmq 服务）的账号一致；
本地 broker 需要提前启动，`start-local.ps1` 只做 TCP 端口预检，不负责创建 RabbitMQ 用户。

两个密钥都是用**本机随机数**生成的，不需要去任何地方申请或下载，符合格式就行：

```powershell
# JWT_SECRET：48 位随机串（代码只要求 ≥32 字符）
-join ((48..57)+(65..90)+(97..122) | Get-Random -Count 48 | ForEach-Object {[char]$_})

# DATA_KEY：32 字节随机数的 Base64（44 字符，末尾通常带一个 =）
[Convert]::ToBase64String((1..32 | ForEach-Object { Get-Random -Maximum 256 }))
```

把结果填进 `docker\.env` 对应行。该文件已被 `.gitignore` 忽略，**不要把真实密钥写进任何受 git 跟踪的文件**。

格式是硬校验，填错服务直接起不来：

| 变量 | 要求 | 不满足时的表现 |
|---|---|---|
| `JWT_SECRET` | 任意字符串，长度 **≥32** | 启动即抛「`ticket.jwt.secret` 未配置或长度不足 32 位」 |
| `DATA_KEY` | **合法 Base64**，解码后正好 **32 字节** | user-service 启动即抛「必须为 32 字节」或「不是合法的 Base64」 |

> ⚠️ **手动设环境变量时，值一定要用单引号包起来。** 不加引号时 PowerShell 会把右边当命令解析：
>
> - 值里含字母：直接报「无法将“ticket2024”项识别为 cmdlet」，**变量根本没设上**，服务启动才报缺配置；
> - 值全是数字：不报错，但会被当成数字处理，前导 0 被丢掉（`007` → `7`），等于悄悄改了密码。
>
> 正确写法：`$env:MYSQL_PASSWORD='<你的密码>'`。`DATA_KEY` 里含 `+` 和 `=`，更是必须单引号。

#### 2.1.1 把 `docker\.env` 注入当前窗口（手动启动时用）

`docker\start-local.ps1` 自己会读 `docker\.env`，**用脚本启动不需要这一步**。
只有手动 `mvn spring-boot:run` 时才需要把配置放进当前进程：

```powershell
. .\tools\local-env.ps1          # 前面那个点不能省，点源才会作用在当前窗口
. .\tools\local-env.ps1 -Quiet   # 只想看校验结果
```

它做三件事：逐行读 `docker\.env` 并注入当前窗口、把密钥打成 `49***3d` 再回显（端口/账号照实显示）、
按上面那张表校验六个必填项、`JWT_SECRET` 长度、`DATA_KEY` 的 32 字节以及 `TICKET_ID_HMAC_KEY`/`TICKET_QR_SIGNING_KEY` 至少 32 字符——不通过就直接告诉你缺哪项、错在哪，
可以在启动服务前定位配置错误。

两个容易踩的点：

- 环境变量只对**当前窗口**和它启动的子进程有效，新开终端要重新执行一次。
- IDEA 里点绿色三角 Run 是**另一个进程**，读不到这里设的变量；要么在 Run Configuration 的
  Environment variables 里另配，要么就在终端里 `mvn ... spring-boot:run`。

常用可选配置：

| 变量 | 默认值 | 说明 |
|---|---|---|
| `MYSQL_HOST` / `MYSQL_PORT` / `MYSQL_USER` | `127.0.0.1` / `3306` / `ticket` | 数据库连接 |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` | `127.0.0.1` / `6379` / 空 | Redis 连接 |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` / `RABBITMQ_USER` / `RABBITMQ_VHOST` | `127.0.0.1` / `5672` / `ticket` / `/` | RabbitMQ 连接；通知中心与交易核心使用 |
| `AI_BASE_URL` / `AI_API_KEY` / `AI_MODEL` | `https://api.deepseek.com` / 空 / `deepseek-chat` | 仅 AI 助手功能需要，不影响启动 |
| `BROWSER_ORIGINS` | 脚本默认 `http://localhost:5173,http://127.0.0.1:5173` | 浏览器登录和 Cookie 写请求的 Origin 校验；换前端端口/域名时同步修改 |
| `SESSION_COOKIE_SECURE` | 脚本默认 `false` | HTTPS 部署应为 `true`；本地 HTTP 调试保持 `false` |
| `NACOS_SERVER_ADDR` | `127.0.0.1:8848` | 配置中心地址，没起 Nacos 会降级 |
| `ADMIN_ALERT_WEBHOOK` | 空 | 监控中心告警（只在日志里告警） |

### 2.2 初始化 MySQL（非 Docker 必做，只需一次）

用 root 连上本机 MySQL，先建业务账号（密码要和 `docker\.env` 的 `MYSQL_PASSWORD` 一致）：

```sql
CREATE USER IF NOT EXISTS 'ticket'@'%' IDENTIFIED BY '你的MySQL密码';
```

然后在项目根目录按文件名顺序执行 `sql\` 下的 8 个初始化脚本（`01_ticket_user.sql` → `08_ticket_notification.sql`；`06_ticket_admin.sql` 内含运维库授权，`07_grants.sql` 汇总授权）：

```powershell
$env:MYSQL_PWD='你的root密码'   # 用完记得删掉这个环境变量
Get-ChildItem sql\*.sql | Sort-Object Name | ForEach-Object {
    Write-Host "执行 $($_.Name)"
    cmd /c "mysql -h127.0.0.1 -P3306 -uroot --default-character-set=utf8mb4 < `"$($_.FullName)`""
}
Remove-Item Env:MYSQL_PWD
```

说明：

- `03_ticket_trade.sql` 创建**交易核心分片库**（`ticket_order_0/1`，含订单分片表、票务单表与通知发件箱），`04_ticket_pay.sql` 创建支付分片库（`ticket_pay_0/1`），这是默认口径；`01_ticket_user.sql` 已包含原基础数据表 `d_area`/`d_channel`，`06_ticket_admin.sql` 创建运维库 `ticket_admin`，`08_ticket_notification.sql` 创建通知中心库 `ticket_notification`（站内信/投递/死信/偏好/审计）。
- 从旧版本（12 服务 / Kafka）升级时库布局已变化，本项目允许重建数据库；已有库的迁移方式见 [deployment.md](deployment.md) 的「已有部署更新」，`sql\migrations\` 是历史增量脚本，不覆盖本次库合并。

### 2.3 可选组件（不装也能启动）

| 组件 | 不装的影响 | 本机启动前的开关 |
|---|---|---|
| Nacos | 打印 `WARN: Nacos 不可用`，用本地 yml；想用就 `powershell -File tools\nacos\seed-config.ps1` 发默认配置。若服务启动后 Nacos 才恢复，需重启服务才会接上热更新（启动时未注册监听） | — |
| Elasticsearch | 搜索降级 MySQL | `$env:PROGRAM_ES_ENABLED='false'` |

开关是给「本次启动」用的：在同一个终端先设环境变量，再执行启动脚本，子进程会继承。

## 3. 启动

### 3.1 一键启动

```powershell
.\docker\start-local.ps1
```

脚本依次做这些事（任何一步失败都会打印原因并退出）：

1. **Maven 路径检查** + **MySQL / Redis / RabbitMQ 端口预检**；
2. **增量 `mvn -B -DskipTests install`**：服务是按模块 `spring-boot:run` 单独启动的，框架/API 模块
   （`ticket-common-*`、`ticket-*-api`）必须先在本地仓库里；这一步就是治「依赖找不到 → 全部未就绪」的根因。
   源码没变时约 10~20 秒，首次或大改后可能 1~3 分钟；
3. 启动 eureka，**轮询等待** `/actuator/health` UP（最多 90 秒）；
4. 依次启动 gateway、user、program、trade、notification、pay、agent、admin，每个间隔 3 秒；
5. **逐个轮询健康状态**（最多 180 秒），成功的打印 `UP`，失败的打印 `未就绪` + 该服务日志里的首条 `[ERROR]`；
6. 打印访问入口和日志目录。

正常输出长这样：

```text
安装内部依赖模块（mvn -B -DskipTests install）...
启动 ticket-eureka-server ...
...
全部服务已启动，等待健康状态（最多 180 秒）...
  eureka           :8761 => UP
  gateway          :8080 => UP
  user-service     :8091 => UP
  program-service  :8083 => UP
  trade-service    :8084 => UP
  pay-service      :8085 => UP
  agent-service    :8086 => UP
  admin-service   :10082 => UP
```

想跳过第 2 步（确认这轮没改框架/API 模块、只重启服务）：

```powershell
.\docker\start-local.ps1 -SkipBuild
```

### 3.2 服务与端口

| 服务 | 端口 | 日志文件（`logs\` 下） |
|---|---|---|
| ticket-eureka-server | 8761 | `eureka.log` / `eureka.err.log` |
| ticket-gateway | 8080 | `gateway.log` |
| ticket-user-service | 8091 | `user-service.log`（含原 base-data） |
| ticket-program-service | 8083 | `program-service.log` |
| ticket-trade-service | 8084 | `trade-service.log` |
| ticket-notification-service | 8089 | `notification-service.log`（SSE/通知管理页/死信查询） |
| ticket-pay-service | 8085 | `pay-service.log`（自动带 `local` profile，启用 Mock 支付） |
| ticket-agent-service | 8086 | `agent-service.log`（含内置 MCP `/mcp`） |
| ticket-admin-service（监控中心 + 限流规则） | 10082 | `admin-service.log`，前端通过网关访问 |

### 3.3 手动逐个启动（不用脚本时）

**每个新开的终端都要先执行一次**（环境变量不跨窗口）：

```powershell
# 项目根目录执行；把 docker\.env 注入当前窗口并校验
. .\tools\local-env.ps1
```

首次还需在根目录做两件一次性准备：

```powershell
# 安装框架/API 模块
mvn -B -DskipTests install

# 生成/复用服务身份密钥（与 docker/start-local.ps1 相同）
java ticket-framework/ticket-common-core/src/main/java/com/ticket/common/core/util/ServiceIdentityKeys.java .service-identities
```

然后按顺序各开一个终端启动（顺序不能乱，eureka 先起）。每个终端（包括 eureka）都先注入环境并设置公钥目录：

```powershell
. .\tools\local-env.ps1
$env:TICKET_SERVICE_IDENTITY_PUBLIC_KEYS = (Resolve-Path .service-identities/public).Path
```

**仅 gateway/trade/pay/agent** 的终端再设置自己的私钥（其他服务不要设置；trade 使用 `ticket-trade-service.key`）：

```powershell
$env:TICKET_SERVICE_IDENTITY_PRIVATE_KEY = (Resolve-Path .service-identities/private/ticket-gateway.key).Path
```

每个服务一个终端，依次启动：

```powershell
# eureka 先起
mvn -q -pl ticket-services/ticket-eureka-server spring-boot:run
mvn -q -pl ticket-services/ticket-gateway spring-boot:run
mvn -q -pl ticket-services/ticket-user-service spring-boot:run
mvn -q -pl ticket-services/ticket-program-service spring-boot:run
mvn -q -pl ticket-services/ticket-trade-service spring-boot:run
# 通知中心只需要公钥验签网关令牌，不需要私钥
mvn -q -pl ticket-services/ticket-notification-service spring-boot:run
# 支付服务必须带 local（或 test）profile 才注册 Mock 渠道与 Mock 回调
mvn -q -pl ticket-services/ticket-pay-service -Dspring-boot.run.profiles=local spring-boot:run
mvn -q -pl ticket-services/ticket-agent-service spring-boot:run
mvn -q -pl ticket-services/ticket-admin-service spring-boot:run
```

> 不设置身份密钥时，网关会在启动时报「未配置服务签名私钥」，下游校验网关凭证也会失败。
> `docker\start-local.ps1` 会自动生成密钥并按服务注入，日常仍推荐使用脚本。

不想每个窗口都敲一遍，就在一个终端里用子进程启动，环境变量会被继承：

```powershell
. .\tools\local-env.ps1
$env:TICKET_SERVICE_IDENTITY_PUBLIC_KEYS = (Resolve-Path .service-identities/public).Path
$env:TICKET_SERVICE_IDENTITY_PRIVATE_KEY = (Resolve-Path .service-identities/private/ticket-gateway.key).Path
Start-Process powershell -ArgumentList '-NoExit','-Command','mvn -q -pl ticket-services/ticket-gateway spring-boot:run'
```

手动方式的业务配置来自 `docker\.env`（`MYSQL_*`、`REDIS_*`、`JWT_SECRET`、`DATA_KEY` 等），
服务身份密钥来自 `.service-identities`（见上）；所以 `docker\.env` 填错会在这条路径上暴露。环境变量说明见 [deployment.md](deployment.md) §5，手动启动步骤见 §4。
日常推荐还是用 `.\docker\start-local.ps1`，它自己读 `docker\.env`，不用关心引号和窗口。

## 4. 访问与冒烟验证

### 4.1 后端

- 接口文档：http://localhost:8080/swagger-ui.html （全服务聚合，spec 同源拉取，无跨域）
- 网关根路径 `http://localhost:8080` 会 302 跳到文档页，不会白屏
- Eureka 控制台：http://localhost:8761 ，应看到 `TICKET-*` 全部 UP
- Nacos（如果起了）：http://localhost:8848/nacos

命令行冒烟：

```powershell
# 节目列表（免登录）
Invoke-RestMethod 'http://localhost:8080/api/program/programs?page=1&size=10'

# 登录（用初始化脚本里的测试账号，若没有先注册）
Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/api/user/auth/login' `
  -ContentType 'application/json' `
  -Body '{"account":"<手机号或邮箱>","password":"<密码>"}'
```

### 4.2 前端

```powershell
cd frontend
npm install      # 首次
npm run dev      # 起 Vite，默认 http://localhost:5173
```

前端只通过 `/api` 访问网关，`vite.config` 已把 `/api` 代理到 `http://localhost:8080`，
所以**后端必须先起**，否则页面能打开但接口全失败。

## 5. 停止与重启

手动启动的服务在对应终端按 `Ctrl+C`，在 IDEA 启动的服务用对应 Run 配置的停止按钮。脚本启动的服务可按端口定位，下面以网关为例。核对进程命令行属于本项目后，再结束对应 PID。

```powershell
$ticketGatewayPid = (Get-NetTCPConnection -LocalPort 8080 -State Listen).OwningProcess | Select-Object -First 1
Get-CimInstance Win32_Process -Filter "ProcessId=$ticketGatewayPid" | Select-Object ProcessId,CommandLine
# 确认上面显示的是 Ticket-System 网关
Stop-Process -Id $ticketGatewayPid
```

重启（改了代码之后）：

| 改了什么 | 怎么重启 |
|---|---|
| 只改某个业务服务的代码 | 停止该服务，在注入项目环境变量的终端重新执行 `mvn -q -pl ticket-services/<模块> spring-boot:run` |
| 改了 `ticket-framework` / `ticket-api` 里的模块 | 停止相关应用，先执行 `mvn -B -DskipTests install` 再重启这些应用。整组通过本地脚本启动时，结束本项目的后端进程再执行 `.\docker\start-local.ps1`，使用默认的依赖安装步骤 |
| 只改前端 | 页面代码由 Vite 热更新。更新 `vite.config.js` 或代理环境变量后重启 Vite |

改动涉及公共模块和多个服务时，使用上表的跨模块流程。限流规则由 `ticket-admin-service` 启动后从 `ticket_admin` 库重建到 Redis，旧版本迁移脚本仅作历史参考。

## 6. 常见问题

| 现象 | 原因 / 处理 |
|---|---|
| 9 个服务端口全「未就绪」 | 以前是缺本地仓库依赖（脚本已自动 install 修复）。如果还出现，看脚本打印的「日志首条错误」，或直接看 `logs\<服务>.log` 第 1 行的 `[ERROR]` |
| `use-java21.ps1` 报 `JDK 21 is required` | `JAVA_HOME`/`TICKET_JAVA_HOME` 指向的不是 21；按 [1. 环境要求](#1-环境要求) 设置 |
| `找不到 Maven：E:\Maven\...` | 脚本开头的 `$mavenCmd` 改成你的 `mvn.cmd` 路径 |
| `MySQL 连不上` / `Redis 连不上` / `RabbitMQ 连不上` | 先启动对应服务；MySQL 还要执行过 `sql\` 初始化脚本，RabbitMQ 账号密码要与 `docker\.env` 一致 |
| `Access denied for user 'ticket'@'localhost'` | `docker\.env` 的 `MYSQL_PASSWORD` 与本机 MySQL 里 `ticket` 账号的真实密码不一致（还留着 `change-me-app` 就是这样）；改掉后重跑，或启动时传 `-MySqlPassword` |
| 设环境变量报 `无法将"xxx"项识别为 cmdlet` | 值没加单引号，PowerShell 把 `ticket2024` 当命令执行，变量没设上：改成 `$env:MYSQL_PASSWORD='...'`。纯数字值不报错但会被当数字（`007` → `7`） |
| 服务报 `ticket.jwt.secret 未配置或长度不足 32 位` | 变量没进到启动 mvn 的那个进程：设在了别的窗口，或在 IDEA 里点 Run（另一个进程）。在同一个窗口 `. .\tools\local-env.ps1` 后用 `$env:JWT_SECRET` 回显确认，长度至少 32（§2.1 示例生成 48 位） |
| user-service 报 `DATA_KEY` 缺失/格式错误 | 变量没注入、沿用模板占位符，或不是 32 字节的 Base64。`AesGcmCipher` 会拒绝启动（不会改用临时密钥）；用 `. .\tools\local-env.ps1` 预检并按 §2.1 填写，已加密数据必须沿用原密钥 |
| 网关报 `未配置服务签名私钥` | 手动启动时没有设置 `TICKET_SERVICE_IDENTITY_PRIVATE_KEY`（或 `.service-identities/private/ticket-gateway.key` 不存在）。先生成密钥并注入，或直接用 `.\docker\start-local.ps1` |
| 支付报“不支持的支付渠道” | 支付服务没有带 `local`/`test` profile（Mock 渠道未注册，手动启动加 `-Dspring-boot.run.profiles=local`）；或选了 `ALIPAY` 但未设置 `PAY_ALIPAY_ENABLED=true` 与完整 `ALIPAY_*` 配置，见 `docs/alipay-integration.md` |
| 加载脚本报 `因为在此系统上禁止运行脚本` / `AuthorizationManager check failed` | 执行策略限制，先 `Set-ExecutionPolicy -Scope Process Bypass` 再执行；或开子进程：`powershell -ExecutionPolicy Bypass -NoExit -Command ". .\tools\local-env.ps1"`（`start-local.ps1` 也受同一限制） |
| `WARN: Nacos 不可用` | 正常现象，服务用本地 yml 启动；想用配置中心再起 Nacos 并 `-SeedConfig`。若服务启动后 Nacos 才恢复，需重启服务才会接上配置监听 |
| 端口被占用（`Port 8080 was already in use`） | 上次的服务没退干净：`netstat -ano \| findstr ":8080"` 查 PID 后 `taskkill /PID <PID> /F`，再重跑脚本 |
| 浏览器打开 8080 是白页 | 当前版本已改为 302 跳 `/swagger-ui.html`；如果还是白页，说明网关没起来，按上面的日志排查 |
| IDEA 里点链接弹出空白窗口 + 「GPU 进程(JCEF)重启次数过多」 | IDEA 内置浏览器（JCEF）自身渲染问题，和项目无关；换外部 Chrome 打开即可。也可以 IDEA 设置里禁用 GPU 加速 / 只用外部浏览器 |
| 前端页面正常但接口 404 / 跨域 | 后端没起、或没通过 `npm run dev`（代理在 Vite 里）访问 |
| 启动很慢 | 每个服务是独立 JVM，健康检查脚本最多等待 180 秒 |
| `agent-service` 起不来，报 `No qualifying bean of type RestClient$Builder` | 缺 `spring-boot-starter-restclient`（Boot 4 把它拆成独立 starter 了）；当前仓库已补在 agent（内置 MCP）和 admin 的 pom 里 |

## 7. 日志与排查

- 日志目录：`logs\`（脚本启动时打印全路径）
- 每个服务一份 `*.log`（stdout）和 `*.err.log`（stderr）；启动失败先看 `*.log` 开头的 `[ERROR]`
- 服务状态：`http://localhost:<端口>/actuator/health`；`?show-details=always` 可看依赖项
- 服务注册：http://localhost:8761

## 8. 与 Docker 方式的区别

| 对比项 | `.\docker\start-local.ps1`（本文） | `.\docker\build-and-run.ps1` |
|---|---|---|
| 依赖 | 本机 MySQL / Redis / RabbitMQ（其余可选） | Docker Desktop 提供全部依赖（含 Nacos/ES/RabbitMQ） |
| 构建 | 自动增量 `mvn install`，再 `spring-boot:run` | `mvn package` + 构建镜像 + compose up |
| 端口 | 直接占用宿主机 8080/8091/8083/8084/8089/8085/8086/10082/8761 | 同样暴露宿主机端口 |
| 适用 | 本机调代码最方便（改完重启快） | 演示 / 联调 / 接近生产的多容器拓扑 |
