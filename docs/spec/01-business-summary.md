# 票务系统业务侧技术摘要（≤60 行）

> 详版：`docs/spec/01-business.md`；建表：`docs/spec/sql/{user,base_data,admin,customize}.sql`

## 服务边界（Java 17 / Boot 3.3.0 / Cloud 2023.0.2 / SCA 2023.0.1.0）
- **gateway 6085**：唯一入口。验签→JWT 会话→限流(Lua)→响应加密→路由(`Path=/ticket/{短名}/**` + `StripPrefix=2`)+CORS+Sentinel。
- **user 6082**：注册/登录/退出/改密/实名/购票人/图形验证码。**base-data 6083**：地区树 + 渠道密钥（网关安全链路的根）。
- **customize 6084**：限流规则配置 + 命中明细落库（Kafka `save_api_data`）。**admin 10082**：Spring Boot Admin + 钉钉告警，**无数据库**。
- 全部服务**没有 context-path**；Nacos 只做 discovery（无 config center，全仓无 bootstrap.yml）。

## 核心接口（对外路径）
- 认证：`/ticket/user/user/{login,register,logout,exist,update*,authentication}`、`/ticket/user/user/captcha/{check/need,get,verify}`
- 购票人：`/ticket/user/ticket/user/{list,add,delete}`（需登录）；用户查询：`/ticket/user/user/get/{id,mobile}`（免登录）
- 基础数据：`/ticket/basedata/area/{selectCityData,selectByIdList,getById,current,hot}`、`/ticket/basedata/channel/data/{getByCode,add}`
- 定制化：`/ticket/customize/{allRule,rule,depthRule,apiData,broadcast}/**`

## 认证链路（必须保留的技术点）
1. 前端 body = `{code, businessBody, sign}`，`sign=SHA256withRSA(字典序 k=v&k=v, 渠道私钥)`；`no_verify:true` 可绕过（默认允许，高危）。
2. 网关验签 → `token` 头解析 JWT(HS256, sub=`{"userId":x}`, 密钥=`d_channel_data.token_secret`, TTL 40min) → 查 Redis `ticket-user_login_{code}_{userId}` 得 `UserVo`。
3. 向下游只透传 Header：`traceId`(雪花)/`code`/`userId`/`gray`；业务服务 `BaseParameterFilter` 写 ThreadLocal+MDC；**Feign 只透传 traceId/code/gray（不漏 userId，需修）**。
4. 白名单语义反直觉：`skip.check.token.paths` 里列的是"**必须登录**"的路径，其余一律匿名。
5. 验证码由全局 1 秒 QPS 触发（Lua `checkNeedCaptcha.lua`，`always_verify_captcha=1`），`verifyCaptchaId` 存 Redis 60s，注册时二次校验 `captchaVerification`。

## 关键表与分片
- 2 库×2 表：`d_user(id%2 / id.intdiv(2)%2)`、`d_user_mobile(abs(mobile.hashCode()))`、`d_user_email(abs(email.hashCode()))`、`d_ticket_user(user_id%2 …)`。
- SM4 列加密：`d_user.{mobile,password,id_number}`、`d_user_mobile.mobile`（key/iv 硬编码 yaml，安全问题）。
- 基础数据：`d_area`(parent_id 树, type 1省/2市/3县)、`d_channel_data`(unique code，存 sign/data 密钥对 + token_secret)。
- 定制化：`d_rule`(全局唯一普通规则)、`d_depth_rule`(时间窗阈值)、`d_api_data`(7 个时间/维度索引)。
- 缓存：全部 `StringRedisTemplate` + fastjson JSON；key 前缀 `ticket-`；核心键 `user_login_{code}_{uid}`、`channel_data_{code}`、`all_rule_hash`(Hash: rule/depth_rule)、`verify_captcha_id_*`、`login_user_*_error_*`。

## 公共组件
`ApiResponse{code,message,data}` + `BaseCode`(0/-100/500~70004 分号段) + `TicketFrameException`/`DefaultExceptionHandler`；`@ServiceLock`(Redisson 4 种锁)、`@RepeatExecuteLimit`(幂等)、`BloomFilterHandler`(防穿透)；`BusinessThreadPool`(MDC+ThreadLocal 透传)；`SnowflakeIdGenerator`+Redis 分配 workId；`TicketJsonLayout`(log4j2 JSON + traceId + localIp → ELK)；`CompositeContainer`(组合模式校验树)。

## 重写必改（Top 10 风险）
1. `skipToken` 语义反向 → 拆 `authRequiredPaths`/`permitAllPaths`。 2. `no_verify` 默认可绕过验签。
3. 密码明文、SM4/jasypt/RSA 密钥及 DB 口令硬编码。 4. `/channel/data/getByCode` 匿名可取渠道私钥。
5. `updateMobile` 更新分片键 → 运行期报错。 6. 布隆过滤器容量 1000，超量误判。
7. `TicketUserService.list` 只读缓存从不回填。 8. 网关 404 响应体为 null。
9. `@ServiceLock` 超时后仍 `proceed()`。 10. `UserClient.getById` 路径 `/user/getById` 与 Controller `/user/get/id` 不一致 → 404。

## 待确认
`job-service` 路由存在但模块缺失；`UidGenerator` 具体实现（雪花 vs CachedUidGenerator）需看 `WorkerNodeConfig`；pro 环境地址/密钥为示例，不可继承；`d_area` 全量 3408 行未完整搬运。
