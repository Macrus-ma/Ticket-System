# 票务系统业务侧技术规格 —— 用户 / 基础数据 / 网关 / 公共框架

> 文档编号：`docs/spec/01-business.md`
> 定位：票务系统后端（用户 / 基础数据 / 网关 / 公共框架）的技术规格，作为本项目分层与实现的依据。
> 覆盖范围：`pom.xml`、`README.md`、`ticket-common`、`ticket-spring-cloud-framework`（service-common / service-component / service-initialize + 灰度概述）、`ticket-gateway-service`、`ticket-user-service`、`ticket-base-data-service`、`ticket-admin-service`（简述）、`ticket-customize-service`（简述）、`ticket-user-client`、`ticket-base-data-client`、`ticket-mybatis-plus-service`、各服务 `application*.yml` / `shardingsphere-*.yaml`、`sql/cloud/*.sql`
> 配套交付：`docs/spec/sql/user.sql`、`base_data.sql`、`admin.sql`、`customize.sql`；高层摘要 `docs/spec/01-business-summary.md`

---

## 0. 结论速览（先看这一段）

1. **这是一个 Spring Cloud 全家桶单体仓库**：Java 17 / Spring Boot 3.3.0 / Spring Cloud 2023.0.2 / Spring Cloud Alibaba 2023.0.1.0；10 个聚合模块、9 个业务服务、7 个 Feign client 模块。
2. **认证不是"网关统一登录"，而是"网关验签 + 网关查 Redis 会话"**：前端用渠道私钥对 `{businessBody, code}` 做 SHA256withRSA 签名放进 body，网关用 `d_channel_data.sign_public_key` 验签；再从 Header `token` 解析 JWT 拿到 `userId`，回 Redis 查 `ticket-user_login_{code}_{userId}` 拿到完整 `UserVo`，然后**以 HTTP Header 形式把 `userId`/`code`/`traceId`/`gray` 透传给下游**。下游服务只读 Header，不做二次鉴权。
3. **接口路径有"双层前缀"**：网关对外是 `/ticket/{短名}/**`（短名 `user`/`basedata`/`program`/`order`/`pay`/`customize`/`job`/`admin`），`StripPrefix=2` 之后再到服务内的 `/user/**`、`/area/**` 等。所以前端实际调用形如 `/ticket/user/user/login`、`/ticket/basedata/area/hot`。
4. **用户库是 2 库 × 2 表 = 4 分片**，分片键：`d_user` 用 `id`、`d_user_mobile` 用 `mobile.hashCode()`、`d_user_email` 用 `email.hashCode()`、`d_ticket_user` 用 `user_id`；`d_user.mobile/password/id_number` 与 `d_user_mobile.mobile` 走 ShardingSphere **SM4 列加密**（key/iv 硬编码在 yaml 里，属安全债）。
5. **公共组件很全但横切分散**：`ApiResponse` + `BaseCode` 统一返回与错误码、`DefaultExceptionHandler` 全局异常、`ServiceLock`（Redisson 分布式锁）、`RepeatExecuteLimit`（幂等）、`BusinessThreadPool`（MDC + ThreadLocal 透传）、`BloomFilterHandler`（防缓存穿透）、`CompositeContainer`（组合模式校验树）、`IdGenerator`（UidGenerator + Redis 分配 workId）。
6. **主要"杂乱"点**：`skipCheckToken` 命名与语义相反、Feign 路径与 Controller 不一致（`/user/getById` vs `/user/get/id`）、网关路由表里有不存在的 `job-service`、用户服务里 `TokenService` 是死代码且 Redis key 少传参、缓存"只读不回填/只写不清空"、明文密码 + 硬编码密钥。

---

## 1. 模块清单与职责

### 1.1 根工程

| 项 | 值 | 证据 |
|---|---|---|
| groupId / artifactId / version | `com.example` / `ticket` / `${revision}=0.0.1-SNAPSHOT` | `pom.xml:23-25,49` |
| Java | 17 | `pom.xml:50` |
| Spring Boot | 3.3.0 | `pom.xml:52` |
| Spring Cloud | 2023.0.2 | `pom.xml:53` |
| Spring Cloud Alibaba | 2023.0.1.0 | `pom.xml:54` |
| MyBatis-Plus | 3.5.7 | `pom.xml:74` |
| ShardingSphere | 5.3.2 | `pom.xml:84` |
| Redisson | 3.32.0 | `pom.xml:81` |
| jjwt | 0.9.1（`io.jsonwebtoken` 旧 API） | `pom.xml:68` |
| fastjson | 属性被覆盖两次：1.2.83 后又写 2.0.9，但代码里大量 `com.alibaba.fastjson.*`(1.x API) | `pom.xml:55,65` |
| knife4j / springdoc | 4.3.0 / 2.2.0 | `pom.xml:79-80` |
| 模块聚合 | `ticket-common`、`ticket-redis-tool-framework`、`ticket-elasticsearch-framework`、`ticket-id-generator-framework`、`ticket-spring-cloud-framework`、`ticket-thread-pool-framework`、`ticket-redisson-framework`、`ticket-services`、`ticket-api`、`ticket-captcha-manage-framework` | `pom.xml:35-46` |

### 1.2 模块职责（一句话）

| 模块 | 职责一句话 | 本次分析 |
|---|---|---|
| `ticket-common` | 全项目共享内核：统一返回体 `ApiResponse`、错误码 `BaseCode`、异常体系、`TokenUtil`(JWT)、Jackson 定制、log4j2 JSON 布局、`BaseParameterHolder`(ThreadLocal)、RSA 工具 | 全量 |
| `ticket-redis-tool-framework` | `RedisCache`/`RedisCacheImpl` 对 Spring Data Redis 的二次封装 + `RedisKeyManage`/`RedisKeyBuild` 统一 key 管理 + Redis Stream 消息 | 读关键类（key 设计必读） |
| `ticket-id-generator-framework` | UidGenerator 二次封装：Redis Lua 分配 `workId`/`dataCenterId`，产出 `SnowflakeIdGenerator` | 读关键类 |
| `ticket-thread-pool-framework` | 全局 `BusinessThreadPool`（CPU+1 核心、0.2 倒数扩容、600 队列），提交任务时透传 MDC 与 ThreadLocal | 读关键类 |
| `ticket-redisson-framework` | bloom-filter、service-lock、repeat-execute-limit（幂等）、delay-queue 四个子组件 | 读关键类 |
| `ticket-spring-cloud-framework/ticket-service-common` | 服务端公共配置：全局异常、MyBatis-Plus 分页/自动填充、分页 DTO/VO、订单分库分表算法、Swagger | 全量 |
| `ticket-spring-cloud-framework/ticket-service-component` | Servlet 侧公共组件：Request body 可重复读包装、基础参数过滤器、Feign 拦截器（透传 traceId/code/gray） | 全量 |
| `ticket-spring-cloud-framework/ticket-service-initialize` | 启动初始化框架：4 种生命周期策略 + 组合模式容器 `CompositeContainer` | 全量 |
| `ticket-spring-cloud-framework/ticket-service-gray-transition-framework` | 灰度发布：Nacos metadata `gray` + 自定义 LoadBalancer 过滤 + 网关上下文透传 | 概述 |
| `ticket-services/ticket-gateway-service` | 统一入口：签名验签、JWT 会话校验、限流（Lua）、响应加密、CORS、路由、Sentinel、Kafka 埋点 | 全量 |
| `ticket-services/ticket-user-service` | 用户域：注册/登录/退出/改密/实名、购票人管理、图形验证码、注册防刷 | 全量 |
| `ticket-services/ticket-base-data-service` | 基础数据：地区树、渠道密钥（渠道数据是网关安全链路的根） | 全量 |
| `ticket-services/ticket-customize-service` | 定制化：限流规则（普通/深度）配置 + 触发限流的明细落库（Kafka 消费） | 简述 |
| `ticket-services/ticket-admin-service` | Spring Boot Admin 监控中心 + 钉钉告警；**无数据库** | 简述 |
| `ticket-services/ticket-mybatis-plus-service` | MyBatis-Plus 代码生成器示例（不参与运行） | 简述 |
| `ticket-api/ticket-user-client` | 用户服务 RPC：`UserClient` + 全部用户域 DTO/VO（被订单/节目服务依赖） | 全量 |
| `ticket-api/ticket-base-data-client` | 基础数据 RPC：`BaseDataClient` + 地区/渠道 DTO/VO | 全量 |
| `ticket-captcha-manage-framework` | AJ-Captcha 改造版：滑块/点选验证码、Redis 存储、`CaptchaHandle` 适配层 | 读关键类 |

### 1.3 不在本次范围内的服务（仅登记）

`ticket-order-service`、`ticket-program-service`、`ticket-pay-service` 未在本次范围内，但网关路由、错误码、Feign 依赖里反复出现，重写时需与订单/节目/支付同学对齐（尤其 `BaseCode` 里 40000~60024 段几乎全是他们的错误码）。

---

## 2. 服务拓扑：端口 / 应用名 / 路径 / Nacos

### 2.1 总表

| 服务 | 端口 | `spring.application.name` | context-path | 对外网关前缀（StripPrefix=2 后） | 配置来源 |
|---|---|---|---|---|---|
| gateway | **6085** | `${prefix.distinction.name:ticket}-gateway-service` | 未配置（空） | — | `ticket-gateway-service/src/main/resources/application.yml:2-10` |
| user | **6082** | `${prefix.distinction.name:ticket}-user-service` | 未配置（空） | `/ticket/user/**` → `/user/**`、`/ticket/user/**` | `ticket-user-service/.../application.yml:2-9` |
| base-data | **6083** | `${prefix.distinction.name:ticket}-base-data-service` | 未配置（空） | `/ticket/basedata/**` → `/area/**`、`/channel/data/**` | `ticket-base-data-service/.../application.yml:2-9` |
| customize | **6084** | `${prefix.distinction.name:ticket}-customize-service` | 未配置（空） | `/ticket/customize/**` | `ticket-customize-service/.../application.yml:2-9` |
| admin | **10082** | `${prefix.distinction.name:ticket}-admin-service` | Spring Boot Admin 默认（`/`） | `/ticket/admin/**` | `ticket-admin-service/.../application.yml:2-7` |
| order（范围内外） | 未读 | `ticket-order-service` | — | `/ticket/order/**` | `gateway application-pro.yml:36-44` |
| program | 未读 | `ticket-program-service` | — | `/ticket/program/**` | `gateway application-pro.yml:54-62` |
| pay | 未读 | `ticket-pay-service` | — | `/ticket/pay/**` | `gateway application-pro.yml:45-53` |
| **job（不存在）** | — | `ticket-job-service` | — | `/ticket/job/**` | `gateway application-pro.yml:27-35`；但 `ticket-services/pom.xml:19-29` 没有该模块 ⚠️ |

**关键结论：所有服务都没有配置 `server.servlet.context-path`**，路径完全由 Controller 上的 `@RequestMapping` 决定。网关用 `Path=/ticket/{短名}/**` + `StripPrefix=2` 把 `/ticket` 和 `{短名}` 两段砍掉。
由于 user 服务 Controller 自身是 `@RequestMapping("/user")`，所以完整对外路径是 `/ticket/user/user/login`（**连续两个 user**）；base-data 短名是 `basedata`（无横线），而服务名是 `base-data-service`（有横线），二者不一致，是易踩坑点。

### 2.2 Nacos 与注册配置

```yaml
spring:
  cloud:
    nacos:
      discovery:
        server-addr: 127.0.0.1:8848
        username: nacos
        password: nacos
        metadata:
          gray: false             # 网关有；业务服务默认 ${spring.cloud.nacos.discovery.metadata.gray:false}
```
- **只用 Nacos 做服务发现，没有用 Nacos Config**（所有模块都没有 `spring.cloud.nacos.config` 配置，也没有 `bootstrap.yml`；全仓库 `**/bootstrap*.yml` 搜索结果为空）。
- 服务名前缀变量：`prefix.distinction.name`，默认 `ticket`，由 `SpringUtil.getPrefixDistinctionName()` 读取（`ticket-common/.../core/SpringUtil.java:20-23`，`Constant.java:33-37`）。它同时用于：**服务名前缀、Redis key 前缀、Kafka topic 前缀、布隆过滤器名前缀**。
- 灰度：Nacos 实例 metadata 上打 `gray: true/false`，消费方按请求头 `gray` 过滤实例（见 §4.7）。

### 2.3 gateway 其它基础设施配置（`gateway application.yml`）

| 配置 | 值 | 说明 |
|---|---|---|
| `spring.data.redis` | 127.0.0.1:6379 / db0 / timeout 3000 | 查会话、渠道缓存、限流 Lua |
| `spring.cloud.sentinel` | `eager: true`，transport `8768`，dashboard `127.0.0.1:8082` | 网关限流熔断；datasource 段被注释掉 |
| `spring.cloud.gateway.default-filters` | `DedupeResponseHeader=Access-Control-Allow-Origin Access-Control-Allow-Credentials` | 解决 CORS 头重复 |
| `spring.kafka` | `127.0.0.1:9092`，topic `save_api_data`，String 序列化 | 限流命中明细发 Kafka |
| `api.limit.paths` | `/**/customize/test/test` | 需要限流的路径（**注意：只有这一条，且指向 customize 的测试接口**） |
| `rate.switch` / `rate.permits` | 未配置 → `false` / `200` | 网关本地 Semaphore 限流开关 |
| `feign` | okhttp=true、httpclient=false、compression 开、sentinel=false（hystrix=true 但实际未引 hystrix） | |
| `jasypt.encryptor` | password `已脱敏`，`PBEWithMD5AndDES` | ⚠️ 明文口令硬编码（4 个服务都一样） |
| `knife4j.gateway` | `enabled: true`、`strategy: discover`、`version: openapi3` | 网关聚合各服务 Swagger |
| CORS | `allowedOriginPatterns("*")` + `allowCredentials(true)` + `maxAge 3600` | `ticket-gateway-service/.../conf/Config.java:48-56` |
| 线程池 Bean | core=CPU、max=CPU+10、queue 无界、线程名 `listen-start-thread-N` | `Config.java:58-68`（`ChannelDataService` 用它 10s 超时拉渠道数据） |

### 2.4 user / base-data 数据源

- **user**：`spring.datasource.driver-class-name=org.apache.shardingsphere.driver.ShardingSphereDriver`，`url=jdbc:shardingsphere:classpath:shardingsphere-user-${spring.profiles.active}.yaml`，profiles `local|pro` 两套（`application.yml:22-24`）。
- **base-data**：直连 Hikari，`application-local.yml` → `jdbc:mysql://127.0.0.1:3306/ticket_base_data`，`application-pro.yml` → `db.example.com:3306`（⚠️ pro 环境明文账号口令）。
- **customize**：直连 `ticket_customize`（local/pro 同上）。
- **admin**：无数据源。

---

## 3. 登录 / 注册 / 验证码 / 退出 / JWT 全链路

### 3.1 协议总览：请求体就是"信封"

前端（`vue3\src\utils\request.js:72-112`）对每个业务请求做一次封装：

```jsonc
// POST body（Content-Type: application/json）
{
  "code": "0001",                 // 渠道码
  "businessBody": "{\"mobile\":\"138...\",\"password\":\"...\"}",  // 业务参数序列化成字符串
  "sign": "Base64(SHA256withRSA(排序后的 code=..&businessBody=..))"
}
// Header
//   token: <JWT>            （登录后带）
//   no_verify: true/false   （true = 跳过验签，用于本地联调）
//   encrypt: v2             （可选，v2 = businessBody 先 RSA 加密）
```
- 签名串构造：把参数按 key 字典序拼 `k=v&k=v`，**不含 `sign`/`files`**（`ticket-common/.../util/RsaSignTool.java:74-157`）。
- `no_verify=true` 时，`allow.normal.access`（默认 true）放行；若 `allow.normal.access=false` 则直接抛 `517 ONLY_SIGNATURE_ACCESS_IS_ALLOWED`（`RequestValidationFilter.java:196-199`）。
- `encrypt=v2`：`businessBody` 先用渠道 `data_secret_key`（RSA 私钥）解密得到明文业务参数再做验签；响应方向用 `data_public_key` 加密 `data` 字段（`RequestValidationFilter.java:210-213`、`ResponseValidationFilter.java:122-139`）。

### 3.2 验证码链路（"是否需要验证码"是全局 QPS 触发的）

| 步骤 | 接口（对外） | 入参 | 出参 | 关键逻辑 |
|---|---|---|---|---|
| ① 探测 | `POST /ticket/user/user/captcha/check/need` | 无 body | `CheckNeedCaptchaDataVo{verifyCaptcha:Boolean, captchaId:Long}` | Redis Lua `checkNeedCaptcha.lua`：全局计数器（`ticket-d_counter_count` / `ticket-d_counter_timestamp`），**1 秒窗口内超过 `verify_captcha_threshold`(默认10) 就要求验证码**；`always_verify_captcha=1` 时永远要求（user 服务 yml 就设成了 1）。同时把 `yes/no` 写入 `ticket-d_verify_captcha_id_{captchaId}`，TTL `verify_captcha_id_expire_time`(默认60 秒) |
| ② 取图 | `POST /ticket/user/user/captcha/get` | `CaptchaVO{captchaType,...}` | **`ResponseModel`**（不是 `ApiResponse`）：`repCode="0000"` 成功、`repData{originalImageBase64, jigsawImageBase64, token, secretKey}` | `CaptchaHandle.getCaptcha` 用 `RemoteUtil.getRemoteId(request)`（`X-Forwarded-For` 首段 + UA）作为 `browserInfo` 做频率限制维度 |
| ③ 校验 | `POST /ticket/user/user/captcha/verify` | `CaptchaVO{token, pointJson, captchaType}` | `ResponseModel`，`repData.captchaVerification` = `AES(token + "---" + pointJson, secretKey)` | 前端把这个字符串原样带到注册接口 |
| ④ 注册时二次确认 | 见 3.3 | `captchaId` + `captchaVerification` | — | 服务端读 `verify_captcha_id_{captchaId}`：`yes` → 必须带 `captchaVerification` 并调 `captchaHandle.verification`；`no` → 直接放过 |

### 3.3 注册

**接口**：`POST /ticket/user/user/register`（需验签，不需要 token）

**入参 `UserRegisterDto`**（`ticket-user-client/.../dto/UserRegisterDto.java`）：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `name` | String | 否 | 昵称 |
| `relName` | String | 否 | 真实姓名 |
| `gender` | Integer | 否 | 1 男 / 2 女 |
| `password` | String | ✅ `@NotBlank` | 明文密码（无哈希） |
| `confirmPassword` | String | ✅ `@NotBlank` | 二次确认 |
| `mobile` | String | ✅ `@NotBlank` | 手机号 |
| `mailStatus` | Integer | 否 | 0/1，字段名与实体 `emailStatus` 不一致 |
| `mail` | String | 否 | 邮箱，字段名与实体 `email` 不一致 |
| `relAuthenticationStatus` | Integer | 否 | 实名状态 0/1 |
| `idNumber` | String | 否 | 身份证号 |
| `captchaId` | String | ✅ `@NotBlank` | 来自 ①② |
| `captchaVerification` | String | 否（`verifyCaptcha=yes` 时实际必填） | 来自 ③ |

**出参**：`ApiResponse<Boolean>`（`data=true`）

**执行顺序**（`UserService.register` + `CompositeContainer`）：

```
1. @ServiceLock(Write, name="d_register_user_lock", keys="#userRegisterDto.mobile")   ← Redisson 写锁，注册串行化
2. @Transactional(rollbackFor=Exception.class)
3. compositeContainer.execute("user_register_check", dto)
   ├─ Tier1 / Order1 : UserRegisterVerifyCaptcha
   │     ① password != confirmPassword → 509 TWO_PASSWORDS_DIFFERENT
   │     ② 读 verify_captcha_id_{captchaId}；空 → 503；yes → 必须 captchaVerification 且校验通过 → 504/第三方 repCode
   ├─ Tier2 / Order1 : UserRegisterCountCheckHandler
   │     RequestCounter.onRequest()：单机 1 秒 > request_count_threshold(默认1000) → 40013 USER_REGISTER_FREQUENCY
   └─ Tier2 / Order2 : UserExistCheckHandler
         布隆过滤器 contains(mobile) ? 查 d_user_mobile : 不存在则通过；存在 → 20003 USER_EXIST
4. insert d_user     (id = SnowflakeIdGenerator.getUid())
5. insert d_user_mobile(id = Snowflake, user_id = user.id, mobile)
6. bloomFilterHandler.add(mobile)
```
⚠️ **没有事务外的一致性保障**：`d_user.mobile` 与 `d_user_mobile.mobile` 双写，靠同一个 `@Transactional` 兜底，但两者分片键不同（`id` vs `mobile.hashCode()`），实际是跨库本地事务（ShardingSphere 单库事务），需要确认数据源路由是否同库（`ticket_user_0` 与 `ticket_user_1` 两个数据源 → **本地事务无法保证**）。

**返回结构**：`{code:0, message:null, data:true}`

### 3.4 登录

**接口**：`POST /ticket/user/user/login`（需验签，不需要 token）

**入参 `UserLoginDto`**：`{ code:String✅, mobile:String?, email:String?, password:String✅ }`（mobile/email 二选一）

**出参 `UserLoginVo`**：`{ userId:Long, token:String }`

**伪代码**（`UserService.login`，`UserService.java:152-204`）：

```
if mobile 和 email 都空 → 20001 USER_MOBILE_AND_EMAIL_NOT_EXIST
if mobile:
    err = get(ticket-d_login_user_mobile_error_{mobile})
    if err >= 5 → 518 MOBILE_ERROR_COUNT_TOO_MANY
    um = selectOne(d_user_mobile where mobile=?)
    if null → incrBy(key,1) + expire(key,1,MINUTE) → 20002 USER_MOBILE_EMPTY
    userId = um.user_id
else:  // email 分支同上，错误码 519 / 70002
user = selectOne(d_user where id=userId and password=?)
if null → 501 NAME_PASSWORD_ERROR
redis.set(ticket-user_login_{code}_{userId}, user, token.expire.time(40), MINUTES)
token = JWT(HS256, jti=snowflake, sub={"userId":userId}, exp=40min, secret=d_channel_data.token_secret)
return {userId, token}
```

⚠️ 注意：密码错误计数**没有**在密码错误分支累加，只有"账号不存在"才累加；且 `expire(key,1,MINUTE)` 在每次 incr 后重置为 1 分钟，等于"1 分钟内最多试 5 次"。

### 3.5 JWT 生成与校验

| 项 | 值 | 证据 |
|---|---|---|
| 算法 | `SignatureAlgorithm.HS256` | `ticket-common/.../jwt/TokenUtil.java:22` |
| Header/Payload | `jti`=雪花ID、`iat`=签发时间、`sub`=业务 JSON、`exp`=iat+ttl | `TokenUtil.java:29-39` |
| `sub` 内容 | `{"userId": 1818770834261614594}` | `UserService.java:220-224` |
| 密钥 | 每渠道的 `d_channel_data.token_secret`（**不是全局密钥**） | `UserService.java:202`；`ChannelDataService` |
| TTL | `token.expire.time` 默认 40 分钟（毫秒 = 40*60*1000） | `UserService.java:105,223` |
| 解析 | `Jwts.parser().setSigningKey(secret).parseClaimsJws(token).getBody().getSubject()`；`ExpiredJwtException` → `10055 TOKEN_EXPIRE` | `TokenUtil.java:42-54` |
| 会话存储 | Redis `ticket-user_login_{code}_{userId}` = 整个 `User` JSON，TTL 40 分钟 | `UserService.java:199-200` |

⚠️ **JWT 本身无状态但会话有状态**：网关必须查到 Redis 才算登录（`TokenService.getUser` → 空则 `516 LOGIN_USER_NOT_EXIST`）。所以"token 有效但 Redis 过期"会返回 516，"JWT 过期"返回 10055；前端 `request.js:46` 两个码都当"登录过期"处理。

### 3.6 退出

**接口**：`POST /ticket/user/user/logout` **入参** `UserLogoutDto{code✅, token✅}` **出参** `ApiResponse<Boolean>`

```
sub = TokenUtil.parseToken(body.token, channelData(code).token_secret)
userId = JSON.parseObject(sub).userId
redis.del(ticket-user_login_{code}_{userId})   ← 仅删服务端会话，JWT 不吊销（无黑名单）
return true
```
退出接口**不在**网关强制 token 白名单里（见 3.7），token 从 body 传而非 Header，这是刻意的（退出时 header 里的 token 可能已过期）。

### 3.7 网关过滤器执行链与"白名单"

#### 3.7.1 执行顺序（gateway）

| 顺序 | 组件 | order | 职责 | 证据 |
|---|---|---|---|---|
| 1 | `GatewayWorkRouteFilter`（灰度框架） | `HIGHEST_PRECEDENCE` | 把 `ServerWebExchange` 放进 `GatewayContextHolder`，供灰度过滤器读 header | `ticket-service-gray-transition-gateway-framework/.../GatewayWorkRouteFilter.java:25-27` |
| 2 | `RequestValidationFilter` | `-2` | 本地 Semaphore 限流（可选）→ 验签 → 解析 token → 查 Redis 会话 → 限流 Lua → 改写 body/header | `RequestValidationFilter.java:288-291` |
| 3 | `ResponseValidationFilter` | `-2` | `encrypt=v2` 时 RSA 加密响应 `data` | `ResponseValidationFilter.java:58-61` |
| 4 | `SentinelGatewayFilter` | `-1` | Sentinel 网关流控 | `conf/sentinel/GatewaySentinelConfiguration.java:40-44` |
| 5 | 路由 `Path=/ticket/{短名}/**` + `StripPrefix=2` | — | 转发到 `lb://{prefix}-{service}` | `application-pro.yml` |
| 6 | `GatewayWorkClearFilter`（灰度框架） | 低优先级 | 清理上下文 | — |
| 7（错误） | `GatewayDefaultExceptionHandler` | `ErrorWebExceptionHandler` `@Order(-2)` | 统一异常响应 | `conf/Config.java:41-45` |
| 8（CORS） | `Config implements WebFluxConfigurer` | — | 全局 CORS（`/ticket-gateway-service` 的 `AutoConfiguration.imports` 注册） | `conf/Config.java:48-56` + `META-INF/spring/...imports` |

> ⚠️ `RequestValidationFilter` 与 `ResponseValidationFilter` **同为 order=-2**，排序取决于 Bean 注册先后，属于不稳定因素（见 §9）。

#### 3.7.2 三个"白名单"配置（`GatewayProperty`）

```java
// ticket-gateway-service/.../property/GatewayProperty.java
api.limit.paths             默认 /**/customize/test/test           // 需限流路径
skip.check.token.paths      默认 /**/program/order/create/v1..v4, /**/ticket/user/add|delete|list,
                                 /**/user/authentication, /**/user/update, /**/user/update/email|mobile|password,
                                 /**/order/cancel, /**/order/create, /**/order/pay,
                                 /**/order/select/list, /**/order/get
skip.check.parmeter.paths   默认 /**/alipay/notify                    // 跳过验签（支付回调）
allow.normal.access         默认 true                                // 是否允许 no_verify 直连
userId.paths                默认 /**/program/detail, /v1, /v2         // 可选登录（有 token 就解析 userId）
```

**⚠️ 最容易踩的坑：`skipCheckToken()` 的返回值语义是反的。**

```java
public boolean skipCheckToken(String url){          // 命中 checkTokenPaths → return false（=需要token）
    for (String p : gatewayProperty.getCheckTokenPaths()) {
        if (new AntPathMatcher().match(p, url)) return false;
    }
    return true;                                     // 没命中 → return true（=不需要token）
}
// 调用处： if (!skipCheckTokenResult) { 要求 token 并用 token 换 userId }
```
⇒ **配置在 `skip.check.token.paths` 里的路径反而"必须登录"**；不在列表里的路径一律免登录。命名与语义完全相反，是重写时必须纠正的第一号问题。

#### 3.7.3 完整登录态判定流程（`RequestValidationFilter.doExecute`）

```
1. if !allowNormalAccess && header.no_verify==true → 517
2. if checkParameter(有 body 且 no_verify!=true) && !skipCheckParameter(url):
     a. code = body.code（空 → 10053 CODE_EMPTY）
     b. channelData = channelDataService.getChannelDataByCode(code)
          → 先读 Redis ticket-channel_data_{code}，miss 则 Feign base-data，**10s 线程池超时**
     c. if header.encrypt == "v2": body.businessBody = RSA-decrypt(businessBody, channelData.dataSecretKey)
     d. if !RsaSignTool.verifyRsaSign256(body, channelData.signPublicKey) → 10000 RSA_SIGN_ERROR
     e. needToken = !skipCheckToken(url)
        if needToken && header.token 为空 → 参数异常 10051（ArgumentError: token 参数为空）
        if needToken → userVo = tokenService.getUser(token, code, channelData.tokenSecret); userId = userVo.id
        if userId 空 && checkNeedUserId(url) && token 非空 → 再解析一次（可选登录）
     f. requestBody = body.businessBody     // 真正转发给下游的 body 只有业务参数，不含 code/sign
3. apiRestrictService.apiRestrict(userId, url, request)    // Lua 限流，命中 → 10056
4. 输出 header：code、userId（非空才放）
```

#### 3.7.4 用户上下文透传方式

```
[前端] header: token / no_verify / encrypt
   ↓ (gateway)
[gateway] 解析 → 重写请求：
    body   = businessBody（纯业务 JSON）
    header = { traceId(新生成雪花字符串), gray, code, userId }
   ↓ (HTTP，服务发现 + 灰度负载均衡)
[业务服务] RequestWrapperFilter(-10) 包装 body 可重复读
           BaseParameterFilter(1) 把 4 个 header 写入：
             - BaseParameterHolder (ThreadLocal<Map<String,String>>)
             - MDC（log4j2 JSON 里的 traceId 字段来源）
   ↓ (feign 调用下一跳)
[FeignRequestInterceptor] 透传 traceId / code / gray —— ⚠️ 不透传 userId
   ↓ (线程池异步)
[BusinessThreadPool] 提交时拷贝 MDC + BaseParameterHolder，任务结束还原
```
- `traceId` 缺省由网关用 `uidGenerator.getUid()` 生成（`RequestValidationFilter.java:124-126`）。
- 业务服务读上下文：`BaseParameterHolder.getParameter(Constant.USER_ID)`，MDC 里同名 key 供日志布局使用。
- 灰度标识 `gray`：网关只透传；Feign 若无 header 则用本服务 `spring.cloud.nacos.discovery.metadata.gray` 兜底（`FeignRequestInterceptor.java:42-44`）。

### 3.8 统一返回体与错误码（认证链相关部分）

`ApiResponse<T>{ code:int, message:String, data:T }`（`ticket-common/.../common/ApiResponse.java`）
- `ok()` → `code=0`；`ok(t)` → `code=0,data=t`；`error(BaseCode)` → `code=码,message=msg`；`error()` → `code=-100, message="系统错误，请稍后重试!"`
- `error(String)`/`error(Integer,T)` 硬编码 `code=-100`（**忽略入参 code**，实现 bug）

认证/用户域关键错误码（`BaseCode.java`）：

| code | 含义 | 触发点 |
|---|---|---|
| 0 | 成功 | — |
| -1 | 系统异常 | 兜底 |
| -100 | "系统错误，请稍后重试" | `ApiResponse.error()` |
| 501 | 账号名或登录密码不正确 | login |
| 503 / 504 | 校验验证码 id 不存在 / 二次校验参数为空 | register |
| 509 | 两次输入密码不同 | register |
| 516 | 用户没有登录 | gateway 查会话失败 |
| 517 | 只允许签名访问 | no_verify + allowNormalAccess=false |
| 518 / 519 | 手机号 / 邮箱错误次数过多 | login |
| 10000~10003 | RSA 签名/解密/加密、AES 校验失败 | gateway 验签 |
| 10051~10055 | 基础参数为空 / Header 参数为空 / code 为空 / 参数验证异常 / token 过期 | gateway |
| 10056 | 用户调用太过频繁（限流） | gateway Lua |
| 20002 / 20003 | 手机号不存在 / 用户已存在 | login / register |
| 40013 | 用户注册频繁 | register 计数器 |
| 60001~60006 | 用户状态、用户id为空、用户不存在、购票人已存在/不存在 | user 服务 |
| 70002 | 用户邮箱不存在 | login(email 分支) |

---

## 4. 数据模型

DDL 与种子数据见 `docs/spec/sql/*.sql`，这里只讲结构与规则。

### 4.1 用户库 `ticket_user_0` / `ticket_user_1`

| 逻辑表 | 物理表 | 分片键 | 库规则 | 表规则 | 说明 |
|---|---|---|---|---|---|
| `d_user` | `d_user_0/1` × 2 库 | `id` | `ds_{id % 2}` | `d_user_{(id.intdiv(2)) % 2}` | 用户主表（含 mobile/email 冗余） |
| `d_user_mobile` | `d_user_mobile_0/1` × 2 库 | `mobile` | `ds_{abs(mobile.hashCode()) % 2}` | `d_user_mobile_{(abs(mobile.hashCode()).intdiv(2)) % 2}` | 手机号 → userId 索引表，**避免按手机号登录时全库广播** |
| `d_user_email` | `d_user_email_0/1` × 2 库 | `email` | `ds_{abs(email.hashCode()) % 2}` | `d_user_email_{(abs(email.hashCode()).intdiv(2)) % 2}` | 邮箱 → userId 索引表 |
| `d_ticket_user` | `d_ticket_user_0/1` × 2 库 | `user_id` | `ds_{user_id % 2}` | `d_ticket_user_{(user_id.intdiv(2)) % 2}` | 购票人/观演人 |

证据：`ticket-user-service/src/main/resources/shardingsphere-user-pro.yaml:16-90`（local 与 pro 仅数据源地址不同）。

**列加密（ShardingSphere `!ENCRYPT`）**：

| 表 | 列 | 算法 | 参数 |
|---|---|---|---|
| `d_user` | `mobile`、`password`、`id_number` | SM4 | `sm4-key=已脱敏`，`sm4-mode=CBC`，`sm4-iv=已脱敏`，`PKCS7Padding` |
| `d_user_mobile` | `mobile` | SM4 | 同上 |

⚠️ 要点：
1. key/iv 明文写在 yaml 且 local/pro 完全相同 → 属高危配置债。
2. 加密列的**查询条件必须是明文**（ShardingSphere 会自动加密后匹配），所以 `d_user_mobile.mobile` 上的索引实际是"密文索引"。
3. 分片键 `mobile.hashCode()` 是**先哈希明文再取模**，与 encrypt 规则组合后，等值查询才可路由；范围查询/模糊查询不可用。

**字段清单**

`d_user`：`id bigint PK`、`name varchar(256)`、`rel_name varchar(256)`、`mobile varchar(512) NOT NULL`（加密）、`gender int default 1`、`password varchar(512)`（加密）、`email_status tinyint(1) default 0`、`email varchar(256)`、`rel_authentication_status tinyint(1) default 0`、`id_number varchar(512)`（加密）、`address varchar(256)`、`create_time datetime`、`edit_time datetime`、`status tinyint(1) default 1`。
- 索引：**只有 PRIMARY(id)**。没有任何 `mobile`/`email` 唯一索引（唯一性靠 `d_user_mobile`/`d_user_email` + 布隆过滤器 + 分布式锁）。
- `status` 同时被 MyBatis-Plus 全局配置当作**逻辑删除字段**（`logic-delete-field: status`，`logic-delete-value: 0`）和业务状态使用。

`d_user_mobile`：`id PK`、`user_id bigint NOT NULL`、`mobile varchar(512) NOT NULL`（加密）、`create_time`、`edit_time`、`status`；索引 `KEY mobile_idx(mobile)`（**非唯一**）。
`d_user_email`：`id PK`、`user_id`、`email varchar(512)`、时间/状态；索引 `email_idx`（**非唯一**）。
`d_ticket_user`：`id PK`、`user_id`、`rel_name varchar(256) NOT NULL`、`id_type int default 1`（1 身份证/2 港澳台居住证/3 港澳通行证/4 台湾通行证/5 护照/6 外国人永居）、`id_number varchar(512) NOT NULL`、时间/状态；**无任何二级索引**。

### 4.2 基础数据库 `ticket_base_data`

| 表 | 关键字段 | 索引 | 说明 |
|---|---|---|---|
| `d_area` | `id`(AUTO_INCREMENT)、`parent_id`、`name varchar(120)`、`type int`(1省/2区/3县，但"全国"=0)、`municipality tinyint(1)`、时间/状态 | `PRIMARY(id)`、`parent_id`、`ctype(type)` | 省市县树，`AUTO_INCREMENT=3409`；`municipality=1` 表示直辖市/特别行政区 |
| `d_channel_data` | `id bigint`(非自增，雪花)、`name varchar(50)`、`code varchar(50) NOT NULL`、`introduce varchar(500)`、`sign_public_key text`、`sign_secret_key text`、`aes_key text`、`data_public_key text`、`data_secret_key text`、`token_secret text`、`status`、时间 | `PRIMARY(id)`、`UNIQUE code_IDX(code)` | **网关安全链路的根**：验签公钥、RSA 加解密密钥对、JWT 密钥全在这里 |

种子渠道（`CodeType` 枚举，`ticket-common/.../enums/CodeType.java`）：`0001` pc网站、`0002` 微信小程序、`0003` 支付宝小程序。

### 4.3 定制化库 `ticket_customize`

| 表 | 用途 | 索引 |
|---|---|---|
| `d_api_data` | 触发限流的请求明细（Kafka 异步落库） | `create_time`、`api_address`、`api_url`、`call_day_time`、`call_hour_time`、`call_minute_time`、`call_second_time` 共 7 个二级索引 |
| `d_depth_rule` | 深度规则：在 `start_time_window`~`end_time_window`（当日 HH:mm:ss）内使用独立 `threshold`/`effective_time` | 仅 PRIMARY |
| `d_rule` | 普通规则：全局唯一一条（`Add` 前先 `delAll`） | 仅 PRIMARY |

### 4.4 缓存键设计（Redis）

统一构造入口：`RedisKeyBuild.createRedisKey(RedisKeyManage.X, args...)` → `{prefix}-{格式化后的key}`，`prefix = SpringUtil.getPrefixDistinctionName()`（默认 `ticket`）。证据：`ticket-redis-tool-framework/ticket-redis-framework/.../RedisKeyBuild.java:31-34`、`RedisKeyManage.java`。

序列化：全部走 `StringRedisTemplate` + `StringRedisSerializer`，复杂对象由 `RedisCacheImpl` 用 fastjson 转 JSON 字符串（`RedisCacheImpl.java:39-79`）。

| 用途 | 实际 key 模式 | 数据结构 | TTL | 写入点 | 读取点 | 备注 |
|---|---|---|---|---|---|---|
| 登录会话 | `ticket-user_login_{code}_{userId}` | String(JSON `User`) | 40 分钟 | `UserService.login` | 网关 `TokenService.getUser` | **认证核心** |
| 验证码开关 | `ticket-d_verify_captcha_id_{captchaId}` | String `yes`/`no` | 60 秒 | `checkNeedCaptcha.lua` | `UserRegisterVerifyCaptcha` | |
| 全局 QPS 计数 | `ticket-d_counter_count` | String int | 无 | Lua | Lua | 1 秒滑窗 |
| 全局 QPS 时间戳 | `ticket-d_counter_timestamp` | String ms | 无 | Lua | Lua | |
| 登录失败计数(手机) | `ticket-d_login_user_mobile_error_{mobile}` | String int | 1 分钟 | login 失败分支 | login | 阈值 5 |
| 登录失败计数(邮箱) | `ticket-d_login_user_email_error_{email}` | String int | 1 分钟 | login 失败分支 | login | 阈值 5 |
| 渠道数据 | `ticket-channel_data_{code}` | String(JSON `GetChannelDataVo`) | **无** | base-data `add`、网关回填 | 网关 / user | 永不失效，改密钥要手动删 |
| 购票人列表 | `ticket-d_ticket_user_list_{userId}` | String(JSON `List<TicketUserVo>`) | 无 | **没有任何写入点** | `TicketUserService.list` | ⚠️ 只读不写 → 永远 miss；`add/delete` 只 `del` |
| 地区列表 | `ticket-d_area_province_list` | List(JSON `AreaVo`) | 无 | `AreaService.selectCityData` | 同左 | ⚠️ 用 `leftPushAll` 且不清空 → 每次 miss 都追加，会重复膨胀 |
| 限流普通规则 | `ticket-all_rule_hash`（Hash，字段 `ticket-rule`） | Hash | 无 | customize `RuleService.saveAllRuleCache` | 网关 `ApiRestrictService` | 每次全删重建 |
| 限流深度规则 | `ticket-all_rule_hash`（字段 `ticket-depth_rule`） | Hash(JSON 数组) | 无 | 同上 | 同上 | |
| 限流计数 | `ticket-rule_limit_{ip_[userId_]url}` | String | `effective_time` | `apiLimit.lua` | Lua | 命中即封禁窗口 |
| 限流 ZSet | `ticket-z_set_rule_stat_{commonKey}` | ZSet(score=ms) | 无 | Lua | Lua | 深度规则滑窗 |
| 深度限流计数 | `ticket-depth_rule_limit_{i}_{commonKey}` | String | `effective_time` | Lua | Lua | |
| 雪花 workId | `snowflake_work_id` | String | 无 | `workAndDataCenterId.lua` | 启动时 | **无 `ticket-` 前缀** |
| 雪花 dataCenterId | `snowflake_data_center_id` | String | 无 | 同上 | 同上 | 同上 |
| 布隆过滤器 | `ticket-user-register-bloom-filter` | Redisson RBloomFilter | 无 | 启动预热 + 注册 | register/exist | `expectedInsertions=1000`、`falseProbability=0.01` ⚠️ 容量太小 |

### 4.5 分片与"读扩散"设计取舍（可借鉴点）

- **为什么拆 `d_user_mobile` / `d_user_email`**：`d_user` 按 `id` 分片，如果直接用 `mobile` 登录，就必须 4 个分片全扫（读扩散）。拆出以 `mobile`/`email` 自身 hash 为分片键的索引表后，登录变成单分片点查。
- **代价**：注册/改手机时要双写两张表，且两张表可能落在**不同物理库**（`id%2` vs `mobile.hashCode()%2`），本地事务无法覆盖 → 需要最终一致补偿（参考实现没有，是真实缺陷）。
- **`UserService.updateMobile` 的额外坑**：先用 `oldMobile` 查 `d_user_mobile` 再 `update ... where mobile=oldMobile`，而 `mobile` 是分片键 → **更新分片键会导致路由失败**（ShardingSphere 不允许更新分片键，会抛异常）。

### 4.6 订单分库分表算法（在 service-common 里，供订单同学参考）

`DatabaseOrderComplexGeneArithmetic` / `TableOrderComplexGeneArithmetic`（`ticket-service-common/.../shardingsphere/`）：
- 复合分片键 `order_number`、`user_id`，二者任一存在即可路由；
- 库：取 spliceKey 二进制串的**低 log2(tableCount) 位**作为"基因"，再 `hash ^ (hash>>>16)` 后 `(dbCount-1) & hash`；
- 表：`(tableCount-1) & value`。
- 注意：这是"就近取低位基因"的方案，代码注释里明确说 pro 版本才解决了数据均匀分布问题 → 说明当前实现**存在数据倾斜**。

### 4.7 灰度发布方案概述（只做概述）

- 判定输入：请求头 `gray` → `BaseParameterHolder` → 本服务 Nacos metadata `gray`（`ServerGrayFilter.java:54-93`）。
- 过滤：`ServerGrayFilter` 从 Nacos 实例列表里筛出 `metadata.gray` 与请求 `gray` 相同的实例；若请求要灰度但**没有任何灰度实例**，则回退到全部实例（`result = true`）。
- 网关侧：`GatewayWorkRouteFilter`（`HIGHEST_PRECEDENCE`）把 exchange 放 ThreadLocal，`GatewayContextHandler.getValueFromHeader` 供过滤器读头；请求结束 `GatewayWorkClearFilter` 清理（防止 Reactor 线程复用串号）。
- 接入方式：自定义 `ServiceInstanceListSupplier`（`ExtCachingServiceInstanceListSupplier`、`EnhanceServiceInstanceListSupplierBuilder`）+ 自定义 `FilterLoadBalance`。
- 重写建议：这套"metadata + 请求头"的灰度在 Nacos 下可用，但**强耦合 Spring Cloud LoadBalancer 内部 API**（`ExtCachingServiceInstanceListSupplier` 继承内部类），升级风险高；建议改为显式的 `gray` 标签 + 独立的 `ReactorServiceInstanceLoadBalancer` 实现。

---

## 5. HTTP 接口清单

> 统一约定：全部 `POST`、`Content-Type: application/json`、返回 `ApiResponse<T>`（验证码两个接口除外，返回 AJ-Captcha 的 `ResponseModel`）。
> "需登录"列是**网关实际行为**（依据 §3.7.2 白名单反推），不是接口自身声明。

### 5.1 用户服务（网关前缀 `/ticket/user`）

| # | 方法 | 服务内路径 | 对外路径 | 入参 DTO（字段） | 出参 | 需登录 | 证据 |
|---|---|---|---|---|---|---|---|
| 1 | POST | `/user/login` | `/ticket/user/user/login` | `UserLoginDto{code*, mobile, email, password*}` | `UserLoginVo{userId, token}` | 否 | `UserController.java:69` |
| 2 | POST | `/user/register` | `/ticket/user/user/register` | `UserRegisterDto`（§3.3 表） | `Boolean` | 否 | `UserController.java:56` |
| 3 | POST | `/user/logout` | `/ticket/user/user/logout` | `UserLogoutDto{code*, token*}` | `Boolean` | 否（token 在 body） | `UserController.java:75` |
| 4 | POST | `/user/exist` | `/ticket/user/user/exist` | `UserExistDto{mobile*}` | `Void`（存在则抛 20003） | 否 | `UserController.java:62` |
| 5 | POST | `/user/get/mobile` | `/ticket/user/user/get/mobile` | `UserMobileDto{mobile*}` | `UserVo` | 否 | `UserController.java:44` |
| 6 | POST | `/user/get/id` | `/ticket/user/user/get/id` | `UserIdDto{id*}` | `UserVo` | 否 | `UserController.java:50` |
| 7 | POST | `/user/update` | `/ticket/user/user/update` | `UserUpdateDto{id*, name, relName, gender, mobile, idNumber}` | `Void` | **是** | `UserController.java:81` |
| 8 | POST | `/user/update/password` | `/ticket/user/user/update/password` | `UserUpdatePasswordDto{id*, password*}` | `Void` | **是** | `UserController.java:88` |
| 9 | POST | `/user/update/email` | `/ticket/user/user/update/email` | `UserUpdateEmailDto{id*, email*}` | `Void` | **是** | `UserController.java:95` |
| 10 | POST | `/user/update/mobile` | `/ticket/user/user/update/mobile` | `UserUpdateMobileDto{id*, mobile*}` | `Void` | **是** | `UserController.java:102` |
| 11 | POST | `/user/authentication` | `/ticket/user/user/authentication` | `UserAuthenticationDto{id*, relName*, idNumber*}` | `Void` | **是** | `UserController.java:109` |
| 12 | POST | `/user/get/user/ticket/list` | `/ticket/user/user/get/user/ticket/list` | `UserGetAndTicketUserListDto{userId*}` | `UserGetAndTicketUserListVo{userVo, ticketUserVoList}` | 否（内部调用） | `UserController.java:117` |
| 13 | POST | `/user/captcha/check/need` | `/ticket/user/user/captcha/check/need` | 无 | `CheckNeedCaptchaDataVo{verifyCaptcha, captchaId}` | 否 | `UserCaptchaController.java:31` |
| 14 | POST | `/user/captcha/get` | `/ticket/user/user/captcha/get` | `CaptchaVO{captchaType, ...}` | **`ResponseModel`**（repCode/repMsg/repData） | 否 | `UserCaptchaController.java:37` |
| 15 | POST | `/user/captcha/verify` | `/ticket/user/user/captcha/verify` | `CaptchaVO{token, pointJson, captchaType}` | **`ResponseModel`** | 否 | `UserCaptchaController.java:43` |
| 16 | POST | `/ticket/user/list` | `/ticket/user/ticket/user/list` | `TicketUserListDto{userId*}` | `List<TicketUserVo>` | **是** | `TicketUserController.java:35` |
| 17 | POST | `/ticket/user/add` | `/ticket/user/ticket/user/add` | `TicketUserDto{userId*, relName*, idType*, idNumber*}` | `Void` | **是** | `TicketUserController.java:41` |
| 18 | POST | `/ticket/user/delete` | `/ticket/user/ticket/user/delete` | `TicketUserIdDto{id*}` | `Void` | **是** | `TicketUserController.java:48` |

**`UserVo` 出参字段**（`ticket-user-client/.../vo/UserVo.java`）：`id`、`name`、`relName`、`gender`、`mobile`、`emailStatus`、`email`、`relAuthenticationStatus`、`idNumber`、`address`。
**脱敏**：`getMobile()` → HuTool `DesensitizedUtil.mobilePhone`（138****0001）；`getIdNumber()` → `idCardNum(x,4,4)`。`TicketUserVo.getRelName()` → `StrUtil.hide(name,0,1)`（隐藏第 1 个字符）。
⚠️ 反序列化时脱敏值会回写成"真实值"（VO 直接 COPY 回 DTO 的危险用法），重写时脱敏只能放在出参序列化层。

**`UserGetAndTicketUserListVo`**：`userVo:UserVo`、`ticketUserVoList:List<TicketUserVo>`。

**认证/更新类接口的业务规则**：
- `update` / `updatePassword`：先 `selectById` 校验存在（不存在 → 60004），再 `BeanUtil.copyProperties` 整体 `updateById`（**会覆盖未传字段为 null**，因为 copy 后的对象字段全量参与 update）。
- `updateEmail`：`d_user.emailStatus=1` 并更新 `d_user`，再维护 `d_user_email`（不存在则插入，存在则按 `oldEmail` 更新）。
- `updateMobile`：同上，但**更新分片键 `mobile`**（见 §4.5 缺陷）。
- `authentication`：已实名 → 60058 `USER_AUTHENTICATION`；否则写 `relName`/`idNumber`/`relAuthenticationStatus=1`。

### 5.2 基础数据服务（网关前缀 `/ticket/basedata`）

| # | 方法 | 服务内路径 | 对外路径 | 入参 | 出参 | 需登录 | 证据 |
|---|---|---|---|---|---|---|---|
| 1 | POST | `/area/selectCityData` | `/ticket/basedata/area/selectCityData` | 无 | `List<AreaVo>` | 否 | `AreaController.java:34` |
| 2 | POST | `/area/selectByIdList` | `/ticket/basedata/area/selectByIdList` | `AreaSelectDto{idList*:List<Long>}` | `List<AreaVo>` | 否 | `AreaController.java:40` |
| 3 | POST | `/area/getById` | `/ticket/basedata/area/getById` | `AreaGetDto{id*}` | `AreaVo` | 否 | `AreaController.java:46` |
| 4 | POST | `/area/current` | `/ticket/basedata/area/current` | 无 | `AreaVo`（**固定返回 id=2 北京**） | 否 | `AreaService.java:78-87` |
| 5 | POST | `/area/hot` | `/ticket/basedata/area/hot` | 无 | `List<AreaVo>`（`name in ('全国','北京','上海','深圳','广州','杭州','天津','重庆','成都','中国香港')`） | 否 | `AreaService.java:89-94` |
| 6 | POST | `/channel/data/getByCode` | `/ticket/basedata/channel/data/getByCode` | `GetChannelDataByCodeDto{code*}` | `GetChannelDataVo`（含全部密钥！） | 否 | `ChannelDataController.java:32` |
| 7 | POST | `/channel/data/add` | `/ticket/basedata/channel/data/add` | `ChannelDataAddDto{name*, code*, introduce, signPublicKey*, signSecretKey*, aesKey, dataPublicKey, dataSecretKey, tokenSecret*}` | `Boolean` | 否 | `ChannelDataController.java:39` |
| 8 | POST | `/test/testData` /`testData2` /`testData3` | `/ticket/basedata/test/...` | 无 | `Void` | 否 | `TestController.java:29,36,43` |

**`AreaVo`**：`id`、`parentId`、`name`、`type`、`municipality`。
**`GetChannelDataVo`**：`id`、`name`、`code`、`introduce`、`status`、`signPublicKey`、`signSecretKey`、`aesKey`、`dataPublicKey`、`dataSecretKey`、`tokenSecret`。
⚠️ 该接口把**渠道私钥**返回给调用方（网关/用户服务），且网关未限制来源；`/ticket/basedata/channel/data/getByCode` 外部可直接访问 → 严重越权风险（见 §11）。

### 5.3 定制化服务（网关前缀 `/ticket/customize`，简述）

| 路径 | 入参 | 出参 | 说明 |
|---|---|---|---|
| `/allRule/add` | `AllRuleDto{ruleDto, depthRuleDtoList}` | Void | 先删全部深度规则再插，最后刷新 Redis Hash；时间窗口重叠 → 10057 |
| `/allRule/get` | 无 | `AllDepthRuleVo{ruleVo, depthRuleVoList}` | |
| `/rule/add`、`/rule/update`、`/rule/updateStatus`、`/rule/get` | `RuleDto`/`RuleUpdateDto`/`RuleStatusDto`/`RuleGetDto` | Void / `RuleVo` | 普通规则增改查 |
| `/depthRule/add`、`/update`、`/updateStatus`、`/get` | 对应 DTO | Void / `List<DepthRuleVo>` | 深度规则 |
| `/apiData/pageList` | `ApiDataDto`（分页+条件） | `Page<ApiDataVo>` | 限流命中明细查询 |
| `/broadcast/add` | `BroadcastCallDto` | Void | **空实现**（`BroadcastService.call` 方法体为空），`ServiceBroadcastCall` 恒返回 false |

### 5.4 网关自身接口

| 路径 | 说明 |
|---|---|
| `POST/GET /fallBackHandler` | Sentinel/Hystrix 熔断兜底，返回字符串"熔断器执行"（`HystrixFallBackController.java`） |

### 5.5 管理服务

Spring Boot Admin Web UI（登录页 `/login`，默认 `admin/admin`，配置在 `application.yml:20-23`），无业务 REST 接口。`SecurityConfig` 放行 `/assets/**`、`/login`、`/css/**`、`/js/**`、`/image/*`、`/v3/api-docs/**`，其余需认证；CSRF 忽略 `/instances`、`/actuator/**`。

---

## 6. Feign 客户端清单

### 6.1 `ticket-user-client` → `UserClient`

```java
@FeignClient(value = "${prefix.distinction.name:ticket}-user-service", fallback = UserClientFallback.class)
```
| 方法 | 路径 | 入参 | 出参 | 与 Controller 是否一致 |
|---|---|---|---|---|
| `getById(UserIdDto)` | `POST /user/getById` | `{id}` | `ApiResponse<UserVo>` | ❌ **不一致**：Controller 是 `/user/get/id` → 线上 404 |
| `list(TicketUserListDto)` | `POST /ticket/user/list` | `{userId}` | `ApiResponse<List<TicketUserVo>>` | ✅ |
| `getUserAndTicketUserList(UserGetAndTicketUserListDto)` | `POST /user/get/user/ticket/list` | `{userId}` | `ApiResponse<UserGetAndTicketUserListVo>` | ✅ |

Fallback：三个方法统一返回 `ApiResponse.error(BaseCode.SYSTEM_ERROR)`（`UserClientFallback.java`）。
⚠️ 注意 `@FeignClient` 的 `value` 是**占位符字符串**，没有 `@Component` 之外的 `configuration`，并且 `feign.sentinel.enabled=false`，fallback 实际依赖 `feign.hystrix.enabled=true`（Spring Cloud 2023 已移除 Hystrix）→ **fallback 很可能不生效**，接口异常会直接抛给调用方。

### 6.2 `ticket-base-data-client` → `BaseDataClient`

```java
@FeignClient(value = "${prefix.distinction.name:ticket}-base-data-service", fallback = BaseDataClientFallback.class)
```
| 方法 | 路径 | 入参 | 出参 | 与 Controller 是否一致 |
|---|---|---|---|---|
| `getByCode(GetChannelDataByCodeDto)` | `POST /channel/data/getByCode` | `{code}` | `ApiResponse<GetChannelDataVo>` | ✅ |
| `get()` | `POST /get` | 无 | `ApiResponse<TokenDataVo>` | ❌ **无对应 Controller**（base-data 没有 `/get`）→ 404 |
| `selectByIdList(AreaSelectDto)` | `POST /area/selectByIdList` | `{idList}` | `ApiResponse<List<AreaVo>>` | ✅ |
| `getById(AreaGetDto)` | `POST /area/getById` | `{id}` | `ApiResponse<AreaVo>` | ✅ |

`TokenDataDto{name, secret}` / `TokenDataVo{id, name, secret, status, createTime}` 是**孤儿 DTO**（无接口使用）。

### 6.3 调用方与被调用方关系

```
gateway ──(BaseDataClient.getByCode)──> base-data      // 渠道密钥，10s 超时 + Redis 缓存
user    ──(BaseDataClient.getByCode)──> base-data      // 登录时取 tokenSecret
order/program/pay ──(UserClient)──────> user            // 下单校验用户与购票人
```

---

## 7. 公共组件规格

### 7.1 统一返回体 `ApiResponse<T>`

```java
public class ApiResponse<T> implements Serializable {
    private Integer code;      // 0 成功；其余失败
    private String  message;   // 错误信息
    private T       data;      // 业务数据
    public static <T> ApiResponse<T> ok();            // code=0
    public static <T> ApiResponse<T> ok(T t);         // code=0, data
    public static <T> ApiResponse<T> error(BaseCode); // code/msg from enum
    public static <T> ApiResponse<T> error(BaseCode, T data);
    public static <T> ApiResponse<T> error(Integer code, String message);
    public static <T> ApiResponse<T> error(String message);   // code 硬编码 -100
    public static <T> ApiResponse<T> error(Integer code, T data); // code 硬编码 -100（bug）
    public static <T> ApiResponse<T> error();         // code=-100, "系统错误，请稍后重试!"
}
```
私有构造 + 静态工厂；`message` 成功时为 `null`（Jackson 配置 `Include.ALWAYS`，所以响应里会出现 `"message":null`）。

### 7.2 错误码 `BaseCode`（按号段）

| 号段 | 归属 | 示例 |
|---|---|---|
| 0 / -1 / -100 | 通用 | 成功 / 系统异常 / 兜底错误 |
| 500~519 | 框架与登录 | 501 密码错、503/504 验证码、509 密码不一致、513 操作太频繁、516 未登录、517 仅签名访问、518/519 错误次数 |
| 10000~10006 | 网关/RSA/灰度 | 10000 RSA 签名失败、10005 iLoadBalancer 空、10006 服务列表空 |
| 10050~10058 | 网关参数/限流/认证 | 10053 code 为空、10054 参数异常、10055 token 过期、10056 限流、10058 已认证 |
| 20000~20003 | 用户通用 | 20001 手机邮箱要选一个、20002 手机号不存在、20003 用户已存在 |
| 30002~30009 | 库存/任务/消息 | 30003 库存不足 |
| 40000~40032 | 节目/订单/座位 | 40000 节目不存在、40015 订单不存在 |
| 50001~50011 | 延迟队列/座位/购买限制 | 50011 创建订单策略不存在 |
| 60001~60024 | 用户状态/支付/退款 | 60004 用户不存在、60005 购票人已存在 |
| 70000~70004 | 分库分表/基因/锁 | 70001 user_id 不存在、70003 没找到基因、70004 分布式锁失败 |

`BaseCode.getMsg(code)` / `getRc(code)` 线性遍历实现（`BaseCode.java:273-289`）。

### 7.3 异常体系与全局异常处理

```
RuntimeException
 └─ BaseException
     ├─ TicketFrameException   { Integer code; String message; }   ← 业务统一抛这个
     └─ ArgumentException     { Integer code; List<ArgumentError> argumentErrorList; }  ← 参数类
ArgumentError { String argumentName; String message; }
```

`DefaultExceptionHandler`（`@RestControllerAdvice`，`ticket-service-common/.../exception/DefaultExceptionHandler.java`）：

| 捕获 | 返回 |
|---|---|
| `TicketFrameException` | `ApiResponse.error(code, message)` + error 日志（method/url/query） |
| `MethodArgumentNotValidException` | `ApiResponse.error(10054, List<ArgumentError>)`，`data` 是字段错误数组 |
| `Throwable` | `ApiResponse.error()`（code=-100） |

网关侧另有 `GatewayDefaultExceptionHandler implements ErrorWebExceptionHandler`（WebFlux），处理 `ResponseStatusException(404)`、`TicketFrameException`、`ArgumentException`、`Exception`，`response.isCommitted()` 时直接 `Mono.error` 透出。
⚠️ 404 分支里 `ApiResponse.error(...)` **没有赋给 `requestTemporaryWrapper`**，导致响应体为 `null`（`GatewayDefaultExceptionHandler.java:42-46`）。

### 7.4 `GlobalFilter` / `Filter` / 拦截器清单

| 层 | 类 | Order | 作用 |
|---|---|---|---|
| Gateway | `GatewayWorkRouteFilter` | `HIGHEST_PRECEDENCE` | 放 exchange 进 ThreadLocal |
| Gateway | `RequestValidationFilter` | -2 | 见 §3.7.3 |
| Gateway | `ResponseValidationFilter` | -2 | 响应 `data` RSA 加密（v2） |
| Gateway | `SentinelGatewayFilter` | -1 | Sentinel 流控 |
| Gateway | `GatewayWorkClearFilter` | 低 | 清 ThreadLocal |
| Service | `RequestWrapperFilter` | -10 | 包装 `CustomizeRequestWrapper`，body 可重复读 |
| Service | `BaseParameterFilter` | 1 | header → ThreadLocal + MDC，并打印 `current api : uri requestBody` |
| Service | `RequestParamContextFilter`（线程池组件自带） | — | 只把 traceId 放 MDC（与上一个功能重叠） |
| Feign | `FeignRequestInterceptor` | — | 透传 traceId/code/gray |

`CustomizeRequestWrapper` 注意点：`isFinished()` 返回 `false`、`isReady()` 返回 `false`（违反 Servlet 契约），异步 Servlet 场景会有隐患。

### 7.5 限流 / 幂等 / 防刷

| 机制 | 实现 | 粒度 | 配置 |
|---|---|---|---|
| 网关本地限流 | `RateLimiter`（`Semaphore` + `tryAcquire(1, SECONDS)`） | 网关实例级并发 | `rate.switch=false`、`rate.permits=200` |
| 网关接口限流 | Redis Lua `apiLimit.lua` + `d_rule`/`d_depth_rule` | `ip[_userId]_url` 维度 | `api.limit.paths`；规则由 customize 写 Redis Hash |
| 网关 Sentinel | `SentinelGatewayFilter` + `GatewaySentinelConfiguration` | 路由/接口 | dashboard 127.0.0.1:8082，datasource 已注释 |
| 注册防刷 | `RequestCounter`（单机 `AtomicInteger`，1 秒窗口） | 单机 QPS | `request_count_threshold=1000` |
| 验证码防刷 | `checkNeedCaptcha.lua` | 全局 1 秒窗口 | `verify_captcha_threshold=10`、`always_verify_captcha=1` |
| 登录防爆破 | Redis 计数 | mobile/email | 阈值 5 / 1 分钟 |
| 幂等 | `@RepeatExecuteLimit(name, keys, durationTime, message)` + `RepeatExecuteLimitAspect` | 方法级，Redisson 锁 | 示例：`ApiDataService.saveApiData` |
| 防缓存穿透 | `BloomFilterHandler`（Redisson RBloomFilter） | 手机号 | `expectedInsertions=1000`、`falseProbability=0.01` |

**`apiLimit.lua` 逻辑摘要（核心 10 行）**：
```lua
count = INCR rule_key; if count == 1 then EXPIRE rule_key stat_time end
if count - threshold >= 0 then
   if not exists rule_limit_key then
       SET rule_limit_key; EXPIRE rule_limit_key effective_time   -- 触发封禁窗口
       ZADD z_set_key now now_count
   end
   trigger_result = 1
end
if exists rule_limit_key then trigger_result = 1 end
-- apiRuleType == 2 时再遍历 depthRules：在 [start,end] 窗口内按 ZCOUNT 统计并单独封禁
```

### 7.6 分布式锁

`ticket-redisson-framework/ticket-service-lock-framework`：

```java
@ServiceLock(lockType = LockType.Write, name = "d_register_user_lock", keys = {"#userRegisterDto.mobile"})
```
| 项 | 说明 |
|---|---|
| 锁类型 `LockType` | `Reentrant`（默认）/`Fair`/`Read`/`Write`，对应 `RedissonReentrantLocker`/`RedissonFairLocker`/`RedissonReadLocker`/`RedissonWriteLocker` |
| Key 生成 | `LockInfoHandleFactory` + `LockInfoHandle`，`name` + SpEL 解析 `keys` 拼接（`ExtParameterNameDiscoverer` 支持无 `-parameters` 编译的入参名） |
| 等待/超时 | `waitTime=10`、`timeUnit=SECONDS`；`leaseTime` 由实现决定 |
| 超时策略 | `LockTimeOutStrategy`：`FAIL`（默认，抛 70004）/ 自定义方法名 `customLockTimeoutStrategy` |
| AOP 顺序 | `@Order(-10)`，**在事务切面之前**加锁（事务提交后解锁，避免"锁已释放事务未提交"） |
| 业务名常量 | `DistributedLockConstants`：`d_register_user_lock`、`d_login_user_lock`、`d_program_lock`、`d_seat_lock`、`d_remain_number_lock`、`d_program_order_create_v1~v4_lock`、`d_common_pay_lock` 等 |

⚠️ `ServiceLockAspect` 在 `lockTimeoutStrategy().handler(lockName)` 之后**仍然执行 `joinPoint.proceed()`**（`ServiceLockAspect.java:57-66`）—— 如果 `FAIL` 策略只是抛异常，这行不会执行；但如果自定义策略是"记录后继续"，就会在**没拿到锁的情况下执行业务**，是很危险的默认行为。

### 7.7 ID 生成

- `SnowflakeIdGenerator`（`ticket-id-generator-framework/.../toolkit/`）+ `WorkAndDataCenterIdHandler`：启动时用 Redis Lua `workAndDataCenterId.lua` 原子分配 `snowflake_work_id`（0~`MAX_WORKER_ID`）与 `snowflake_data_center_id`（0~`MAX_DATA_CENTER_ID`），避免手填。
- 另有一套`CachedUidGenerator`（`com.ticket.uid`，RingBuffer 预生成），但业务代码里用的是 `UidGenerator` 接口注入 —— 两套共存，注入的到底是哪一个需看 `WorkerNodeConfig`（本次未展开）。
- 用法：`uidGenerator.getUid()`，返回 `Long`；所有表的 `id` 都靠它（除 `d_area` 用自增）。
- ⚠️ 雪花 ID 是 **64 位有符号且高位为时间**，前端 JS 精度会丢；项目用 `JacksonCustom` 的 `WRITE_NUMBERS_AS_STRINGS` 把数字写成字符串规避。

### 7.8 线程池

`BusinessThreadPool extends BaseThreadPool`（`ticket-thread-pool-framework`）：

| 参数 | 值 |
|---|---|
| core | `CPU + 1` |
| max | `CPU / 0.2`（即 CPU × 5） |
| keepAlive | 60 秒 |
| queue | `ArrayBlockingQueue(600)` |
| ThreadFactory | `BusinessNameThreadFactory`（有名字，便于排查） |
| 拒绝策略 | `ThreadPoolRejectedExecutionHandler.BusinessAbortPolicy` |
| 上下文透传 | 提交前抓 `MDC.getCopyOfContextMap()` + `BaseParameterHolder.getParameterMap()`，任务内 `set`，`finally` 还原 |
| 用法 | `BusinessThreadPool.execute(r)` / `submit(c)`（静态方法，全局单例） |

⚠️ `max = CPU/0.2` 在 16 核机器上是 80 线程，但队列只有 600，且是**静态单例**，所有业务共用，慢任务容易互相拖累。

### 7.9 日志与 traceId

- 布局：`TicketJsonLayout extends BaseJsonLayout`（log4j2 `AbstractStringLayout`），输出 JSON，附加字段：`projectName`、`env`、`traceId`（MDC，缺省 `-`）、`localIp`（反射调 Spring Cloud `InetUtils`，降级遍历网卡）。
- `JsonWriterBuilder` 控制是否输出 location/properties/stacktrace。
- 各服务 `log4j2.xml` 里通过 `TicketJsonLayout projectName="..." env="..."` 注入；直接对接 ELK（Logstash→ES→Kibana）。
- traceId 全链路：网关生成/透传 → Header `traceId` → `BaseParameterFilter` 写 MDC → Feign 透传 → 线程池拷贝 MDC。
- ⚠️ `BaseParameterFilter` 把**整个请求 body 打印到 info 日志**（含密码明文），属合规风险。

### 7.10 其它可复用件

| 类 | 作用 |
|---|---|
| `SpringUtil`（`ApplicationContextInitializer`） | 暴露 `getPrefixDistinctionName()`，供静态工具读配置 |
| `SpringEnvironment`（`EnvironmentPostProcessor`） | 强制 `allowBeanDefinitionOverriding=true` |
| `JacksonCustom` | `Date`/`LocalDateTime`/`LocalDate`/`LocalTime` 统一格式化；数字写成字符串；null 值自定义序列化（字符串→`""`、数字→`""`、布尔→`false`、数组→`[]`）；关闭未知字段报错 |
| `RemoteUtil.getRemoteId` | `X-Forwarded-For[0] + user-agent`，用作验证码频率限制维度 |
| `RsaTool` / `RsaSignTool` | RSA 加解密（SHA256withRSA）与签名/验签；**类里硬编码了 4 个测试密钥**（sign private/public、data public/private），属泄漏 |
| `SwaggerConfiguration` | OpenAPI 3 文档分组（`packages-to-scan: com.ticket.controller`） |
| `PageVo<T>{pageNum, pageSize, totalSize, list}` / `PageUtil` | 分页返回与 `IPage`/`PageInfo` 互转 |
| `BasePageDto{pageNumber*, pageSize*}` | 分页入参基类 |
| `BaseTableData{createTime, editTime, status}` | 所有实体父类；`createTime/editTime` 由 `MybatisPlusMetaObjectHandler` 自动填充（`strictInsertFill`） |
| `MybatisPlusAutoConfiguration` | 注册 `MetaObjectHandler` + `PaginationInnerInterceptor(MYSQL)` |
| `InitializeHandler` 体系 | 4 种初始化策略：`APPLICATION_EVENT_LISTENER`/`POST_CONSTRUCT`/`INITIALIZING_BEAN`/`COMMAND_LINE_RUNNER`；按 `type()` 分组、`executeOrder()` 排序执行（`AbstractApplicationExecute.java:20-29`）；新增初始化逻辑只需实现接口 + 加 `@Component` |
| `CompositeContainer<T>` | 组合模式：按 `type()` 分组，`executeTier()` 分层、`executeParentOrder()` 挂父子、`executeOrder()` 同层排序，`allExecute` 广度优先遍历。用户注册校验就是它的第一个用例（`CompositeCheckType.USER_REGISTER_CHECK`） |

---

## 8. 页面/前端契约要点（重写时对齐用）

证据：`vue3\src\utils\request.js`、`src\api\*.js`

1. **baseURL 走 Vite 代理**，所有业务请求路径以 `/ticket/` 开头。
2. 环境变量控制签名开关：`VITE_SIGN_FLAG == 1` 才对 body 签名，否则发 `{no_verify: true}`（`request.js:13,20-23`）。
3. 签名实现：`KJUR.crypto.Signature({alg:"SHA256withRSA"})` + `VITE_SIGN_SECRET_KEY`（前端内置私钥！），拼接规则与服务端 `RsaSignTool.buildParam` 一致（key 字典序、`k=v`、`&`、不参与 `sign`）。
4. 登录后 token 放 Header `token`。
5. 响应拦截：`code == 10055 || code == 516` → 弹"登录状态已过期"并跳 `/login`；`/ticket/user/user/logout` 直接返回 `response.data`（跳过统一处理）。

⚠️ 前端内置 RSA 私钥等价于"签名密钥公开"，签名机制实际防的是"中间人篡改"而非"恶意调用方伪造"，重写时应改为服务端下发的短期票据（如 nonce + timestamp + HMAC）。

---

## 9. 参考实现分层"杂乱"的具体点（逐条，附证据）

### 9.1 命名与语义

1. **`skipCheckToken()` 返回 false 表示"需要 token"**（`RequestValidationFilter.java:293-301`），配置项 `skip.check.token.paths` 实际是"必须登录的路径清单"，与字面完全相反。
2. **路径双层前缀**：对外 `/ticket/user/user/login`、`/ticket/program/program/xxx`（服务短名 + Controller 前缀重复）。
3. **短名与真实服务名不一致**：`basedata` vs `base-data-service`；`job` 路由指向不存在的服务。
4. **DTO 字段与实体字段命名不一致**：`UserRegisterDto.mail` → `User.email`、`mailStatus` → `emailStatus`；`UserGetAndTicketUserListDto` 的 `@Schema(name="id")` 却是 `userId` 字段。
5. **两个 `UserVo`**：网关自己有一份 `com.ticket.vo.UserVo`（无脱敏、有 password 字段），client 里另有一份（有脱敏）；`TokenService` 里用哪个全靠包名巧合。
6. **`Status` / `BusinessStatus` / `RuleStatus` 三套语义重复的枚举**（都是 1 正常/0 禁用）。
7. **`ApiResponse.error(Integer code, T data)` 忽略入参 code，硬编码 -100**。

### 9.2 职责与分层

8. **Service 既是"服务"又是"Repository"**：`UserService extends ServiceImpl<UserMapper, User>` 同时 `@Autowired UserMapper`，既写业务又写 SQL 条件；`TicketUserService`、`AreaService` 同构。
9. **Controller 无 DTO→Domain 转换层**，直接 `Service(dto)` 返回 VO；`BeanUtil.copyProperties` 满天飞（`update`/`updateEmail`/`updateMobile` 全量覆盖）。
10. **横切逻辑三套并存**：`@ServiceLock`（分布式锁）、`@RepeatExecuteLimit`（幂等）、`CompositeContainer`（组合校验），三者都用 AOP/容器，注册链路串行叠加，异常顺序难以推理。
11. **网关承担了过多的业务语义**：验签、会话、限流、响应加密、灰度、Kafka 埋点全在一个 `RequestValidationFilter`（326 行）；`ResponseValidationFilter` 与它同 order 却无明确先后。
12. **`ChannelDataService` 在网关和用户服务各有一份**（一份带线程池超时+Redis，一份直接同步 Feign），逻辑漂移。
13. **`TokenService` 在网关和用户服务各有一份**：用户服务那份硬编码 `TOKEN_SECRET="CSYZWECHAT"`，且 `createRedisKey(USER_LOGIN, userId)` 少传一个参数（`user_login_%s_%s` 需要两个占位符）→ 运行会抛 `MissingFormatArgumentException`；该 Bean 无人注入，属于**死代码**。
14. **`TestController` / `TestService` / `TestDto` 留在生产模块里**（base-data、user）。
15. **`@Transactional` 与分布式锁的顺序未统一**：`ServiceLockAspect` order=-10 在事务外层（通常是对的），但 `TicketUserService.add` 等没有锁只有事务，`UserService.register` 才有锁。
16. **Feign 路径与 Controller 漂移**（§6.1、§6.2），且 `@FeignClient` 用了 `${...}` 占位但服务名常量 `SPRING_INJECT_PREFIX_DISTINCTION_NAME` 是 `"${prefix.distinction.name:ticket}"` 拼字符串，导致注册名形如 `"${prefix.distinction.name:ticket}-user-service"` —— 依赖 Feign 的占位符解析，若解析不生效会直接注册失败。
17. **同一个服务多种"服务名"来源**：`spring.application.name` / `@FeignClient.value` / 网关路由 `lb://` / `Nacos` 实例名，四处各写一遍。

### 9.3 数据与缓存

18. **缓存反模式 A**：`TicketUserService.list` 只读缓存、`add/delete` 只删缓存，**没有任何写缓存的地方** → 永远 miss，缓存层纯属摆设。
19. **缓存反模式 B**：`AreaService.selectCityData` 用 `leftPushAllForList` 追加且不清空，且整个 List **无 TTL** → 每次 miss 数据翻倍。
20. **缓存反模式 C**：`ticket-channel_data_{code}` 无 TTL，改密钥必须人工删 key。
21. **分片键更新**：`updateMobile` 用 `where mobile=oldMobile` 更新分片键 `mobile`，ShardingSphere 会拒绝。
22. **跨分片本地事务**：注册时 `d_user`（按 id）与 `d_user_mobile`（按 mobile hash）可能不同库，`@Transactional` 只能保证单库。
23. **无唯一约束**：`d_user_mobile.mobile`、`d_user_email.email` 都只是普通索引，唯一性靠布隆过滤器（有假阳性）+ 分布式锁，跨实例并发时仍可能重复注册。
24. **`d_user` 与 `d_user_mobile`/`d_user_email` 三处冗余存 mobile/email**，没有一致性校验。
25. **`d_area.id` 自增**、其余表雪花；`d_area.type` 的 0/1 与枚举 1/2/3 语义打架。

### 9.4 配置与安全

26. **明文密钥**：`shardingsphere-user-*.yaml` 里 SM4 key/iv；`application-pro.yml` 里 DB 明文账号口令；`jasypt.encryptor.password` 明文（`已脱敏`）；`RsaSignTool` 里 4 个硬编码 RSA 密钥；前端 `VITE_SIGN_SECRET_KEY`。
27. **密码不哈希**：`d_user.password` 存明文再被 SM4 列加密，登录时 `where password=?` 直接比对。
28. **`/channel/data/getByCode` 对外暴露全部渠道私钥**。
29. **`BaseParameterFilter` 打印完整 body**（含登录密码）。
30. **`allow.normal.access` 默认 true** + 前端 `no_verify` 开关 → 生产环境只要带 `no_verify:true` 就能绕过验签。

### 9.5 工程/构建

31. **`fastjson` 版本属性被定义两次**（1.2.83 与 2.0.9），且代码同时使用 `com.alibaba.fastjson`（1.x）与 `com.alibaba.fastjson2`（admin 模块），版本治理混乱。
32. **`ticket-gateway-service/pom.xml` 依赖 `ticket-service-lock-framework`**（redisson 子模块）——网关并不用分布式锁，属无意义依赖。
33. **`AutoConfiguration.imports` 被用在 application 模块内部**（`ticket-gateway-service/src/main/resources/META-INF/spring/...` 注册 `com.ticket.conf.Config`），与"starter 自动装配"的语义混用。
34. **`ticket-api` 的 pom 完全空**（只有 parent 声明），依赖管理全靠父 pom，模块间依赖不显式。
35. **没有 `bootstrap.yml`**，Nacos 配置中心能力未使用；所有环境差异靠 `application-{profile}.yml` 手写。
36. **Spring Boot Admin starter 版本混用**：`spring-boot-admin-starter-server 3.3.0`（Boot 3）与 `spring-boot-admin-starter-client 2.3.1`（Boot 2）同时存在。

---

## 10. 重写建议（按优先级）

### P0：先把"契约"钉死

1. **明确对外路径规范**：建议 `/api/{service}/{resource}/...` 单层，用 `spring.mvc.servlet.path` 或网关 `RewritePath` 统一，禁止"短名/服务名/Controller 前缀"三套命名。
2. **认证拆分**：
   - 网关只做两件事：验签（可选）+ JWT 解析 + 会话校验，输出标准化的 `X-User-Id` / `X-Channel-Code` / `X-Trace-Id` / `X-Gray`；
   - 下游服务用 `HandlerInterceptor`/`ArgumentResolver` 把 Header 注入 `UserContext`，**禁止业务代码直接读 Header**；
   - Feign 透传补上 `userId`（参考实现缺）。
3. **纠正白名单语义**：`authRequiredPaths`（需要登录）/ `permitAllPaths`（免登录）分开两个配置，用 `PathPatternParser` 而非 `AntPathMatcher`。
4. **JWT 规范**：`claims = {uid, channel, jti, iat, exp}`，密钥按渠道从配置中心取；`logout` 增加"最小失效时间"记录（或直接改用短 TTL + refresh token）。
5. **统一响应体**：`code` 用字符串错误码（`USER_NOT_FOUND`）或保留数字但集中管理；`ApiResponse.error(Integer, T)` 的 code 透传 bug 必须修掉。验证码接口也要包进统一返回体（`data` 放 `ResponseModel`）。

### P1：数据与缓存

6. **分片键统一**：用户域全部按 `userId`（或 `userId` 派生的 `uid`）分片；`d_user_mobile`/`d_user_email` 作为"辅助索引表"保留，但**必须显式接受最终一致**：注册走 `本地消息表/事务消息` 或 `Redis 幂等 + 对账任务`，不能假装是一个事务。
7. **禁止更新分片键**：改手机号 = 新增一条 `d_user_mobile` + 逻辑删旧记录（保留历史），而不是 `UPDATE ... SET mobile=new`。
8. **唯一约束**：`d_user_mobile(mobile)`、`d_user_email(email)` 加 `UNIQUE`（加密后是密文，密文列上仍可建唯一索引，等值唯一性有效）。布隆过滤器只做"性能前置"，不做唯一性依据。
9. **缓存规范**：
   - 统一 `CacheKey` 常量类 + `{prefix}:{domain}:{id}` 命名（用冒号分层，别用下划线混拼）；
   - 全部带 TTL（渠道配置 30~60 分钟 + 主动刷新）；
   - 一律 cache-aside：读未命中→查库→回填；写后删缓存（或 `Cache-Aside + 延迟双删`）；
   - 列表类缓存必须"先删后写"或用 `SET` 覆盖，禁止 `leftPush` 追加。
10. **密码改 BCrypt**；`mobile`/`id_number` 的加密交给应用层 `TypeHandler`（或 KMS），不要依赖 ShardingSphere ENCRYPT（它把密钥绑在 yaml 里）。

### P2：公共组件收敛

11. **一个响应体 + 一个异常处理器 + 一套错误码**（跨 WebMVC/WebFlux 共享 `ErrorResponse` 定义）。
12. **横切三件套合并**：`@DistributedLock`、`@Idempotent`、`@RateLimit` 放在同一个 `ticket-starter-concurrency`，统一 AOP 顺序（锁 → 幂等 → 限流 → 事务），并补上"锁超时不得继续执行"的强约束。
13. **线程池**：按业务域拆分（`userExecutor`/`notifyExecutor`），拒绝策略用 `CallerRuns` 或显式抛错，禁止全局无界/大 max。
14. **traceId**：接入 Micrometer Tracing / OpenTelemetry，`traceId`/`spanId` 自动进 MDC 与日志，不要再手写 Filter。
15. **灰度**：用 Spring Cloud LoadBalancer 公开扩展点（`ServiceInstanceListSupplier` 的 `Delegating` 组合）替代继承内部类；灰度标签用 `metadata.version`/`metadata.gray` 统一约定。
16. **配置治理**：`prefix.distinction.name` 这类"环境区分前缀"改为 `spring.application.name` + `environment` 两个正交维度，避免 key 里混环境名；引入 Nacos Config + `@RefreshScope`，密钥走 KMS/Vault，禁止 yaml 明文。
17. **模块依赖显式化**：`server-client` 各模块显式声明 `spring-cloud-starter-openfeign`；业务服务不再依赖 `service-lock`（如网关）这类无关组件。

### P3：可维护性

18. DTO/VO/DO/Entity 四层分离：`client` 只放对外契约（request/response），`domain` 放领域对象，`infra` 放 PO；`MapStruct` 做转换，禁止 `BeanUtil.copyProperties` 直接回写实体。
19. `TestController` 等调试代码移到 `test` 源码集。
20. 枚举统一：`Status`/`BusinessStatus`/`RuleStatus` 三合一为 `EnableStatus`；`AreaType` 与 `d_area.type` 的 0 值补齐。
21. 幂等键、锁 key、缓存 key 统一由 `KeyBuilder` 生成，禁止字符串拼接散落各处（参考实现 `"rule_api_limit" + "_" + commonKey` 这种写法）。

---

## 11. 风险与不确定项（诚实清单）

### 11.1 已确认的高危问题（必须在重写版修掉）

| # | 问题 | 影响 | 证据 |
|---|---|---|---|
| 1 | 网关 `checkTokenPaths` 语义反向，默认只有订单/购票人相关路径需要登录 | `/user/update` 等在列表内是对的，但任何新增"需要登录"的接口**忘记加配置就变成匿名可访问** | `RequestValidationFilter.java:293-301` |
| 2 | `no_verify: true` + `allow.normal.access: true`（默认） | 任何客户端可跳过验签直接调接口 | `RequestValidationFilter.java:196-199`、`RateLimiterProperty` 同款默认值风格 |
| 3 | 密码明文 + SM4 密钥硬编码 | 脱库即明文；密钥泄漏 | `shardingsphere-user-pro.yaml:109-116` |
| 4 | `/channel/data/getByCode` 匿名可取渠道私钥 | 可伪造签名、伪造 token | `ChannelDataController.java:32` + 网关无鉴权 |
| 5 | `updateMobile` 更新分片键 | 运行期 ShardingSphere 报错，功能不可用 | `UserService.java:295-321` |
| 6 | 布隆过滤器 `expectedInsertions=1000` | 用户量超过 1000 后假阳性飙升，注册误判"已存在" | `application.yml:37-40` |
| 7 | `TicketUserService.list` 缓存永不写入 | 每次请求都打库，且 `expire` 无意义 | `TicketUserService.java:50-61` |
| 8 | 网关 404 响应体为 null | 前端拿到空 body 解析异常 | `GatewayDefaultExceptionHandler.java:39-46` |
| 9 | `ServiceLockAspect` 锁超时后仍 `proceed()` | 极端情况下并发写 | `ServiceLockAspect.java:57-66` |
| 10 | `UserClient.getById` 路径 `/user/getById` 不存在 | 订单/节目服务调用用户信息必然 404 | `UserClient.java:32` vs `UserController.java:50` |

### 11.2 需要与其它同学/环境确认的点

1. **`job-service`**：网关配了 `/ticket/job/**` 路由，但 `ticket-services` 没有该模块，`ticket-job-client` 存在。是"未开源模块"还是"已废弃"？重写版是否保留？
2. **`UidGenerator` 具体 Bean**：`IdGeneratorAutoConfig` 注册的是 `SnowflakeIdGenerator`，但 `com.ticket.uid.UidGenerator` 接口也被 @Autowired（`UserService` 注入的是 `UidGenerator`）。两者关系需看 `WorkerNodeConfig` / `IdGeneratorRedisConfig`（本次未展开，存在"注入不到就在启动时报错"的可能）。
3. **pro 环境地址**：`db.example.com:3306`、`jasypt` 口令、SM4 密钥均为示例环境，重写版必须替换，不能继承。
4. **`d_area` 全量数据**：原 SQL 有 3408 行（省/市/县），本交付只保留 10 行代表性数据。重写版需要完整行政区划数据源（建议改用国家统计局/高德开放数据）。
5. **`ticket-pro` 差异**：README 提到 pro 版对分库分表均匀性、Redis/MQ 故障恢复做了优化，但本仓库代码注释里明确"pro 才解决数据倾斜"，所以**本仓库的分片算法是有已知缺陷的版本**，不要当最佳实践照搬。
6. **`ticket-elasticsearch-framework`**：在父 pom 模块列表里，但本次未分析，也不在网关/用户/基础数据链路里。
7. **`order/program/pay`** 三个服务的端口与配置未读，网关路由 `lb://` 依赖它们的 `spring.application.name`，需要对齐。

### 11.3 未能验证的部分

- 未运行任何服务，所有"运行时行为"结论均来自静态代码与配置阅读（例如"`no_verify:true` 能绕过验签"来自代码分支，未实测）。
- 交付的 4 个 SQL 文件**未在真实 MySQL 中执行**（本机无 mysql 客户端，docker 守护进程拒绝连接）。已做的验证：逐条 INSERT 的列数/值数一致性脚本校验（`ticket_user.sql` 16 条、`ticket_base_data.sql` 2 条、`ticket_admin.sql` 2 条、`ticket_customize.sql` 3 条，全部一致）、DDL 仅使用 `CREATE DATABASE/TABLE`、`DROP TABLE IF EXISTS`、`INSERT` 三类语句，无存储过程/触发器等难移植语法。执行环境建议 MySQL 8.0+（`utf8mb4`）。
- 未分析 `ticket-order-service` / `ticket-program-service` / `ticket-pay-service` 内部实现，凡涉及它们的接口/错误码只登记不解读。
- 未展开 `ticket-elasticsearch-framework`、`ticket-service-delay-queue-framework`、Redis Stream 消费细节。
- `CaptchaVO`/`ResponseModel` 属于 AJ-Captcha 上游代码，只按调用面解读，未逐字段核对算法。

---

## 12. 证据文件索引

| 主题 | 关键文件 |
|---|---|
| 构建与版本 | `pom.xml`、`ticket-services\pom.xml`、`ticket-spring-cloud-framework\pom.xml`、各模块 `pom.xml` |
| 统一返回/错误码/异常 | `ticket-common\src\main\java\com\ticket\common\ApiResponse.java`、`...\enums\BaseCode.java`、`...\exception\*.java`、`ticket-spring-cloud-framework\ticket-service-common\src\main\java\com\ticket\exception\DefaultExceptionHandler.java` |
| JWT | `ticket-common\...\jwt\TokenUtil.java`、`ticket-gateway-service\...\service\TokenService.java`、`ticket-user-service\...\service\UserService.java`、`...\service\TokenService.java` |
| 网关过滤器 | `ticket-gateway-service\...\filter\RequestValidationFilter.java`、`...\filter\ResponseValidationFilter.java`、`...\property\GatewayProperty.java`、`...\conf\Config.java`、`...\exception\GatewayDefaultExceptionHandler.java` |
| 网关限流 | `ticket-gateway-service\...\service\ApiRestrictService.java`、`...\service\lua\ApiRestrictCacheOperate.java`、`src\main\resources\lua\apiLimit.lua`、`...\pro\limit\*.java` |
| 网关路由 | `ticket-gateway-service\src\main\resources\application.yml`、`application-pro.yml` |
| 用户服务 | `ticket-user-service\src\main\java\com\ticket\service\UserService.java`、`...\service\UserCaptchaService.java`、`...\service\TicketUserService.java`、`...\service\composite\register\**`、`...\service\init\UserBloomFilterInitData.java`、`...\service\tool\RequestCounter.java`、`src\main\resources\lua\checkNeedCaptcha.lua` |
| 分库分表 | `ticket-user-service\src\main\resources\shardingsphere-user-local.yaml`、`shardingsphere-user-pro.yaml`、`ticket-spring-cloud-framework\ticket-service-common\...\shardingsphere\*.java` |
| 基础数据 | `ticket-base-data-service\src\main\java\com\ticket\controller\*.java`、`...\service\AreaService.java`、`...\service\ChannelDataService.java`、`...\entity\*.java` |
| 公共组件 | `ticket-spring-cloud-framework\ticket-service-component\**`、`ticket-service-initialize\**`、`ticket-common\...\threadlocal\BaseParameterHolder.java`、`ticket-redis-tool-framework\**\RedisKeyManage.java`、`RedisKeyBuild.java`、`ticket-redisson-framework\**`、`ticket-thread-pool-framework\**`、`ticket-id-generator-framework\**` |
| 日志 | `ticket-common\...\log4j\BaseJsonLayout.java`、`TicketJsonLayout.java`、`JsonWriterBuilder.java`、各服务 `log4j2.xml` |
| Feign | `ticket-api\ticket-user-client\src\main\java\com\ticket\client\*.java`、`ticket-base-data-client\...\client\*.java` |
| 前端契约 | `vue3\src\utils\request.js`、`vue3\src\api\login.js` 等 |
| SQL | `sql\cloud\1_ticket_cloud_create_database.sql`、`ticket_user_0.sql`、`ticket_user_1.sql`、`ticket_base_data.sql`、`ticket_customize.sql` |
