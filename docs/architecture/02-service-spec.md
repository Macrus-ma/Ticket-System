# Ticket-System 服务实现规格

> 本文件是编码阶段的验收依据。架构总览见 `01-architecture-design.md`，表结构以 `sql/*.sql` 为准，
> 跨服务契约以 `ticket-api/*` 中的 Feign 客户端与 DTO 为准（不允许改动已定义的类名/字段/路径）。

## 0. 通用约定

### 0.1 编译与工具链

- 本地开发、Maven 构建、GitHub Actions 与 Docker 统一使用 JDK 21，编译目标为 `--release 21`。
- Maven 仓库：使用本机默认仓库即可（如需要可加 `-Dmaven.repo.local=<目录>`）。命令行示例：
  ```powershell
  $env:JAVA_HOME='<JDK21 目录>'
  ```
- 单模块编译（在项目根目录 `E:\code\Ticket-System` 下）：
  ```powershell
  mvn -B -q -pl ticket-services/ticket-user-service -am compile
  ```
- 禁止修改 `ticket-framework/*` 与 `ticket-api/*` 的公开类（如需新增方法，先与 Lead 确认）。
- 所有 Java 文件 UTF-8；注释用中文，只解释“为什么”。

### 0.2 包结构与分层

服务内先按职责分层，再按业务细分。以用户服务为例：

```text
com.ticket.user
├── UserServiceApplication.java
├── controller/account/UserAuthController.java
├── controller/basedata/AreaController.java
├── dto/account/LoginRequest.java
├── vo/account/LoginResponse.java
├── converter/account/UserAssembler.java
├── service/account/UserAuthService.java
├── service/impl/account/UserAuthServiceImpl.java
├── service/impl/basedata/AreaQueryServiceImpl.java
├── entity/account/User.java
├── entity/basedata/Area.java
├── mapper/basedata/AreaMapper.java
├── repository/account/UserRepository.java
├── repository/impl/account/UserRepositoryImpl.java
├── rule/account/PasswordPolicy.java
└── cache/basedata/RedisAreaCacheRepository.java
```

- Controller 只负责协议接入、请求校验、调用服务和返回响应。
- 业务实现和独立持久化服务声明事务。实体不发起远程调用，不负责状态流转。
- 地区查询直接使用 Mapper，购票人证件号等特殊映射保留独立 PO 与转换器。
- Mapper 由各服务自己的 `@MapperScan` 扫描。

### 0.3 启动类模板

```java
@SpringBootApplication(scanBasePackages = {"com.ticket.user", "com.ticket.common"})
@EnableFeignClients(basePackages = "com.ticket.api")
@MapperScan("com.ticket.user.mapper")
@EnableScheduling
public class UserServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(UserServiceApplication.class, args);
    }
}
```

不需要 Feign / 定时任务的服务可去掉对应注解；但如果存在 Feign 客户端，必须加 `@EnableFeignClients`。

### 0.4 application.yml 模板

```yaml
server:
  port: 8091
spring:
  application:
    name: ticket-user-service
  datasource:
    url: jdbc:mysql://${MYSQL_HOST:localhost}:${MYSQL_PORT:3306}/ticket_user?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true
    username: ${MYSQL_USER:ticket}
    password: ${MYSQL_PASSWORD:}
    driver-class-name: com.mysql.cj.jdbc.Driver
  data:
    redis:
      host: ${REDIS_HOST:localhost}
      port: ${REDIS_PORT:6379}
      password: ${REDIS_PASSWORD:}
      timeout: 3000ms
ticket:
  jwt:
    secret: ${JWT_SECRET:}
    expire-minutes: ${JWT_EXPIRE_MINUTES:120}
eureka:
  client:
    service-url:
      defaultZone: ${EUREKA_URL:http://localhost:8761/eureka/}
  instance:
    prefer-ip-address: true
    lease-renewal-interval-in-seconds: 5
    lease-expiration-duration-in-seconds: 15
mybatis-plus:
  configuration:
    map-underscore-to-camel-case: true
  global-config:
    db-config:
      logic-delete-field: deleted
      logic-delete-value: 1
      logic-not-delete-value: 0
management:
  endpoints:
    web:
      exposure:
        include: health,info,metrics
  endpoint:
    health:
      show-details: always
springdoc:
  swagger-ui:
    path: /swagger-ui.html
```

- 端口：gateway 8080、user 8091（含原 base-data）、program 8083、trade 8084（原 order 与 ticket 合并）、pay 8085、agent 8086（含原 mcp）、admin 10082（含原 customize）、eureka 8761（8081 常被本机其他程序占用，用户服务改用 8091）。已释放端口：8082、8087、8088、8090。
- **禁止**在 yml 中写死真实密码/密钥，全部走 `${ENV:默认值}`。
- 数据库连接池使用 Boot 默认 Hikari，显式配置 `maximum-pool-size: 10`。
- 日志：`logging.pattern.console` 带上 `%X{traceId:-}`；不要打印请求体中的密码/证件号。

### 0.5 认证与请求头

- 网关校验 JWT（`Authorization: Bearer`、`token` 头或 `ticket_session` HttpOnly Cookie）并核对 Redis 会话（generation 与 session）；随后剥离外部身份头，签发 `X-Ticket-Gateway-Token`（RS256、15 秒，绑定目标服务/方法/路径/用户），并透传 `traceparent`。响应返回 `X-Trace-Id`。
- 业务服务只接受该签名令牌，`TicketRequestContextFilter` 验签后写入 `UserContext`；`UserContext.requireUserId()` 是用户身份唯一来源，**禁止从请求体/查询参数接收 userId**。会话校验失败 401；Redis 会话校验不可用 503。
- 浏览器登录走 `POST /user/auth/browser-login` 下发 HttpOnly Cookie（`ticket_session`，SameSite=Lax，Path=/api）；脚本可用 Bearer/`token` 头。
- 内部接口 `/internal/**`、`/channel/internal/**` 由 Feign 自动附加 `X-Service-Token`（RS256，60 秒，校验签发方、audience 与有效期）；网关不路由这些路径。
- 密码使用 `PasswordEncoder`（BCrypt）；实名证件号使用 AES-GCM 加密（见 0.8）。

### 0.6 返回值与异常

- 统一返回 `com.ticket.common.core.api.Result<T>`（record），分页使用 `PageResult<T>`。
- 业务失败抛 `BusinessException(ResultCode.XXX, "中文提示")`；禁止 `return null` 表示错误。
- 参数校验用 `jakarta.validation` 注解 + `@Valid`。
- 全局异常处理已由 `ticket-common-web` 提供，不要重复定义。

### 0.7 数据库与事务

- 只允许访问本部署单元对应的 database（见 sql 脚本）；交易核心 `ticket-trade-service` 统一使用 `ticket_order_0/1`（订单分片表 + `!SINGLE` 票务单表），票务单表只在 `ticket_order_0`。
- 主键 `IdType.INPUT` + `SnowflakeIdGenerator.getInstance().nextId()` 生成。
- 审计字段由 `BasePO` + `AuditMetaObjectHandler` 自动填充，业务代码不要手写。
- 状态更新必须使用 CAS（`UPDATE ... SET status = #{target}, version = version + 1 WHERE order_number = ? AND status = #{expected}`），通过 Mapper 自定义 SQL 实现。
- 交易核心与支付服务是分库分表实现的（订单 2 库 × 4 表、支付 2 库 × 2 表，见架构文档 §7.1），
  写 SQL 时必须让 `WHERE` 带上分片列：`d_order` 用 `user_id` 或 `order_number`，
  `d_order_item` / `d_order_ticket_user` / `d_order_refund_ledger` / `d_order_stock_task` / `d_reconcile_record` 用 `order_number`，
  `d_order_request` 用 `user_id` 或 `order_number`，`d_pay_bill` / `d_refund_bill` / `d_pay_order_notification` / `d_mock_refund` 用 `order_number` 或 `out_order_no`；
  按 `client_token` 查询必须同时带 `user_id`。到期扫描、对账这类无分片键的查询会广播到全部分片，必须带 `LIMIT`，只用于定时/兜底任务。
  票务单表（`d_ticket`、`d_ticket_quota_*`、`d_risk_*`、`d_ticket_verify_log`、`d_ticket_refund` 等）通过 `!SINGLE` 固定路由到 `ds_0`，与订单分片分别提交事务。

### 0.8 敏感数据处理

`ticket-user-service` 需要 AES-GCM 工具：
- 密钥来自 `ticket.security.data-key`（Base64，32 字节），环境变量 `DATA_KEY`。
- 接口：`String encrypt(String plain)`、`String decrypt(String cipher)`；随机 12 字节 IV，密文格式 `Base64(iv||cipher||tag)`。
- 证件号落库加密，另存 `id_masked`（保留前 3 后 4）；列表接口只返回 masked。

### 0.9 测试要求

- 每个服务至少一个 `@SpringBootTest` 上下文测试（不连真实 MySQL/Redis 时可只做纯单元测试）。
- 本地/容器实测命令写入 `docs/deployment.md`（由 Lead 维护）。

---

## 1. ticket-user-service（8091 / ticket_user）

### 公共接口

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| GET | `/user/auth/captcha` | 否 | 返回 `{captchaId, imageBase64}`，4 位字符，Redis 60s |
| POST | `/user/auth/register` | 否 | `{mobile?,email?,password,nickName?,captchaId?,captchaCode?}`；手机号/邮箱至少填一个，手机号注册需图形验证码 |
| POST | `/user/auth/login` | 否 | `{account?,mobile?,password,channelCode?}` → `{token,user:{...}}`；account 支持手机号或邮箱，mobile 为兼容字段 |
| POST | `/user/auth/browser-login` | 否 | 同登录参数，凭证写入 HttpOnly Cookie，响应体返回用户 |
| POST | `/user/auth/logout` | 是 | 删除当前会话并清 Cookie |
| GET | `/user/me` | 是 | 当前用户信息 |
| PUT | `/user/me` | 是 | `{nickName,avatar}` |
| GET | `/user/ticket-users` | 是 | 我的购票人列表（证件号脱敏） |
| POST | `/user/ticket-users` | 是 | `{name,idType,idNumber,mobile}` |
| DELETE | `/user/ticket-users/{id}` | 是 | 只能删自己的 |

### 内部接口（必须与 `UserClient` 一致）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/internal/users/{id}` | `Result<UserDTO>` |
| GET | `/internal/users/by-mobile?mobile=` | `Result<UserDTO>` |
| GET | `/internal/ticket-users/{id}` | `Result<TicketUserDTO>`，内部返回解密后的证件号 |
| GET | `/internal/ticket-users?userId=` | `Result<List<TicketUserDTO>>` |

### 业务规则

1. 注册：手机号/邮箱至少一个且各自全局唯一；手机号注册需验证码（校验后删除）；密码 8-32 位且包含字母+数字，BCrypt 存储。
2. 登录：account 支持手机号或邮箱（兼容旧字段 mobile）；失败 5 次锁定 15 分钟（Redis `ticket:user:login:fail:{account}`）；成功后写会话 `ticket:user:auth:{userId}:generation` 与 `:session:{sessionId}`（TTL 与 JWT 一致），返回 JWT；可带 `channelCode` 走渠道登录。
3. 登出：删除当前 session key 并清 Cookie；改密/禁用会撤销该用户全部会话（删除 generation key）。
4. 购票人：最多 10 个；删除为逻辑删除。

---

## 2. 基础数据（已并入 ticket-user-service / ticket_user，8082 端口取消）

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| GET | `/base-data/areas/tree` | 否 | 返回城市列表（`type=2`，按 sort） |
| GET | `/base-data/areas/hot` | 否 | 热门城市 |
| GET | `/base-data/areas/{id}` | 否 | 地区详情 |
| GET | `/internal/areas/{id}` | 内部 | `Result<AreaDTO>` |
| GET | `/internal/areas?parentId=` | 内部 | `Result<List<AreaDTO>>` |
| GET | `/internal/areas/hot-cities` | 内部 | `Result<List<AreaDTO>>` |

业务规则：结果缓存 Redis `ticket:basedata:area:*` 30 分钟；更新数据时删除缓存。实现位于 `ticket-user-service` 各层的 `basedata` 子包，库表 `d_area`、`d_channel` 已并入 `ticket_user`；网关 `/api/base-data/**` 路径保持不变（转发到 `ticket-user-service`），渠道公钥缓存 `ticket:basedata:channel` 仍供网关与用户服务读取。原 `BaseDataClient` 已随 `ticket-base-data-api` 删除（无调用方）。

---

## 3. ticket-program-service（8083 / ticket_program）

### 公共接口

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| GET | `/program/programs?cityId=&categoryId=&keyword=&page=1&size=10&sort=showTime` | 否 | 分页列表，Elasticsearch 优先、MySQL 降级，`PageResult<ProgramCardDTO>` |
| GET | `/program/programs/{id}` | 否 | 详情 `ProgramDTO` |
| GET | `/program/programs/{id}/categories?showTimeId=` | 否 | 票档列表 `List<TicketCategoryDTO>`；省略 showTimeId 时仅当该节目恰有一个可售场次才自动选择 |
| GET | `/program/programs/{id}/seat-map?categoryId=&showTimeId=` | 否 | 座位图 `SeatMapDTO`（懒生成布局并返回实时状态）；场次解析规则同上 |
| GET | `/program/programs/{id}/show-times` | 否 | 场次列表 `List<ShowTimeDTO>` |
| GET | `/program/groups` | 否 | 节目分组列表 |
| POST | `/program/admin/programs` | ADMIN | 新增节目 |
| PUT | `/program/admin/programs/{id}` | ADMIN | 编辑节目 |
| POST | `/program/admin/programs/{id}/status?status=` | ADMIN | 上下架 |
| POST | `/program/admin/programs/{id}/show-times` | ADMIN | 新增场次（可同时提交 categories 初始化票档） |
| PUT | `/program/admin/show-times/{id}` | ADMIN | 编辑场次 |
| DELETE | `/program/admin/show-times/{id}` | ADMIN | 删除场次 |
| POST | `/program/admin/groups` | ADMIN | 新增节目分组 |
| PUT | `/program/admin/groups/{id}` | ADMIN | 编辑节目分组 |
| POST | `/program/admin/groups/{id}/status?status=` | ADMIN | 分组上下架 |
| DELETE | `/program/admin/groups/{id}` | ADMIN | 删除节目分组 |
| POST | `/program/admin/es/reindex` | ADMIN | 全量重建 ES 索引，返回文档数 |
| GET | `/program/admin/es/status` | ADMIN | ES 状态：enabled/available/indexName/documentCount |

### 搜索（Elasticsearch）

- 索引 `ticket_program`，字段：title/subtitle/venueName/description（cjk 分词）、cityName、categoryId、areaId、
  showTime、showTimeEpoch、minPrice、maxPrice、status；查询多字段匹配 + 过滤 + 排序 + 分页。
- 启动时 `ensureIndex` 并按 `reindex-on-startup` 全量重建；管理端新增/编辑/上下架实时同步；
  索引同步失败只记日志，由下次启动或手动 reindex 修复。
- 配置：`spring.elasticsearch.uris`（`ELASTICSEARCH_URIS`）、`ticket.program.es.enabled/index-name/reindex-on-startup`。
- 降级：ES 不可用时列表与 AI 搜索回退 MySQL，接口结构不变；详见 `04-elasticsearch-search.md`。

### 内部接口（必须与 `ProgramClient` 一致）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/internal/programs/{id}` | `Result<ProgramDTO>` |
| GET | `/internal/programs/{id}/categories` | `Result<List<TicketCategoryDTO>>` |
| GET | `/internal/programs/search?cityId=&keyword=&page=&size=` | `Result<List<ProgramDTO>>`（供 AI 工具） |
| POST | `/internal/programs/stock/deduct` | `Result<StockDeductResult>`，请求含 `seatNos`、`seatMode`、`showTimeId` |
| POST | `/internal/programs/stock/release` | `Result<Void>` |
| POST | `/internal/programs/stock/confirm` | `Result<Void>`，支付成功把锁定座位迁移为已售 |
| GET | `/internal/stock-logs/{orderNumber}` | `Result<List<StockLogDTO>>`（订单侧三方对账） |
| GET | `/internal/stock-logs/unreleased?through=&afterTime=&afterId=` | `Result<List<StockLogDTO>>`（反向库存对账） |

> 说明：`ProgramClient` 已包含 `searchPrograms`（`cityId/keyword/page/size`）。库存流水接口由 `StockLogInternalController` 提供。

### 选座模式

- `SeatMode`：`NONE`（默认，只扣票档余票）、`SPECIFIC`（指定座位）、`AUTO`（自动配座，优先同排连续座位）。
- 座位布局懒生成：首次查座位图/选座时按票档总库存生成（每排 20 座），写入 `d_seat`（`show_time_id + seat_no` 唯一）。
- 选座下单在节目服务一个 MySQL 事务内完成：`d_stock_reservation` 订单行锁 → 票档余量条件更新 → `d_seat` 条件锁定（0→1，`order_number` 归属）→ `d_stock_log`；`d_stock_cache_task` 递增 revision。
- `SeatServiceImpl.refreshSeatViews` 按 revision 重建 Redis 座位视图 `ticket:seat:view:{showTimeId}:{categoryId}`（30 秒 TTL）；读不到/Redis 不可用时回源 DB。
- 取消/超时/退款按订单号释放已锁定/已售座位并回补余票；支付成功只把该订单的锁定座位转为已售。
- 详细设计见 `03-seat-selection.md`。

### 库存设计（核心）

库存权威在 MySQL（`ticket-program-service`），普通订单由 StockDbService 处理，批量扣减由 StockBatchDeductionServiceImpl 处理，改签与退票由 TicketStockServiceImpl 调用 TicketStockTransaction 处理；交易服务在指定座位下单时先用 Redis 短时预占，节目服务仍以 MySQL 事务判断最终能否扣座。

扣减（`POST /internal/programs/stock/deduct` → `StockService.deduct`）：
1. 一个 MySQL 事务（READ_COMMITTED）：先对 `d_stock_reservation` 按订单号 `INSERT ... ON DUPLICATE KEY UPDATE` 取订单行锁；若已 `released` 或已有 RELEASE 流水，返回 40900 拒绝迟到扣减。
2. 幂等：按 `(order_number, type=扣减)` 查 `d_stock_log`；已存在则校验 program/category/quantity/seatMode/seatNos 后重放原结果，不一致返回 40900。
3. 校验节目/场次/票档在售与归属；`UPDATE d_ticket_category SET remain_stock = remain_stock - ? WHERE remain_stock >= ?`，影响 0 行返回 40903。
4. 选座：`SPECIFIC` 校验所选座位并条件锁定 `d_seat`；`AUTO` 优先同排连续可用座位，无连续则取前 N 个。
5. 写 `d_stock_log`（含 `remain_after`、`seat_mode`、`seat_info`），并在同一事务递增 `d_stock_cache_task` 的 revision。
6. 可选开关 `ticket.program.stock.conditional-deduct-enabled`（默认 false）：无选座且带 `showTimeId` 时走一条带节目/场次在售条件的条件更新 SQL。
7. 返回服务端定价、实付总额与座位快照。

释放（`release`）：
1. 同一订单行锁；`released=true` 直接返回（幂等）。
2. 只有存在扣减流水且尚未释放才回补：`remain_stock + quantity`（不超过 total_stock）、释放该订单座位（锁定/已售→未售并清归属）、写 RELEASE 流水、递增缓存任务。
3. 无论是否回补都置 `released=true`，用于拒绝迟到的同单扣减。

确认（`confirm`）：支付成功后把该订单锁定座位（1→已售 2）；无扣减流水、无座位信息或已释放的订单跳过；同样递增缓存任务。

缓存：
- 详情：Caffeine（1 分钟，1000 条）+ Redis `ticket:program:detail:{id}`（30 分钟 ± 随机 5 分钟）。
- 票档：Redis `ticket:program:categories:{id}`（10 分钟）。
- 更新节目/票档后删除对应缓存并经 Pub/Sub 清理其他实例 L1。

对账任务：每日 03:00 `StockReconcileJob` 比对（兼容保留的）Redis 余票 Hash 与 `d_ticket_category.remain_stock`，差异记录 `log.error` 并告警，不自动覆盖；Hash 未初始化/已过期时跳过。当前扣减/释放路径不再维护该 Hash，库存是否一致以 `d_stock_log` 和 DB 为准。

---

## 4. ticket-trade-service（8084 / ticket_order_0、ticket_order_1）

交易核心：合并原 order-service 与 ticket-service，统一在 `com.ticket.trade` 各层下划分 `order` 和 `ticket`。订单、票务额度/风控、出票、退改签、核销共用 ShardingSphere 逻辑数据源，按物理库分别提交事务；user、program、pay 仍是远程服务。原 Kafka `order-create` / `order-paid` 与旧发件箱链路已移除；后续新增的 `d_trade_notification_outbox` 只服务用户通知（见第 10 节 / ADR-0004），不参与交易主事务的跨服务桥接。

### 公共接口

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| POST | `/order/orders` | 是 | `{programId,showTimeId?,categoryId,quantity,ticketUserIds,clientToken,seatMode?,seatNos?}` → `OrderDTO` |
| GET | `/order/orders?status=&page=&size=` | 是 | 我的订单分页 `PageResult<OrderDTO>` |
| GET | `/order/orders/{orderNumber}` | 是 | 详情（只能查自己的） |
| POST | `/order/orders/{orderNumber}/cancel` | 是 | 取消（仅待支付） |
| POST | `/order/orders/{orderNumber}/pay` | 是 | 创建支付单，返回 `{outOrderNo,payUrl,channel,amount}` |
| GET | `/order/orders/{orderNumber}/status` | 是 | 轮询建单与支付状态，包含 `pending`、`failureCode` 和 `failureReason` |

### 内部接口（必须与 `OrderClient` 一致）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/internal/orders/{orderNumber}` | `Result<OrderDTO>` |
| POST | `/internal/orders` | `Result<OrderDTO>`，body `OrderCreateCommand`（AI 助手创建订单用，userId 来自命令） |
| POST | `/internal/orders/{orderNumber}/paid` | `Result<Void>`，body `OrderPaidCommand`；提交已支付状态和出票任务，电子票稍后可见 |
| POST | `/internal/orders/{orderNumber}/refunded` | `Result<Void>` |
| GET | `/internal/orders/users/{userId}/latest` | `Result<OrderDTO>` |
| GET | `/internal/orders/paid` | `Result<List<OrderDTO>>`（补票/对账游标查询） |
| POST | `/internal/orders/refunds` | `Result<OrderDTO>`，票级退款台账（由票务模块本地调用，同时保留内部端点兼容） |
| POST | `/internal/tickets/purchase-admissions` | 下单准入（票务模块本地调用为主，端点保留） |
| POST | `/internal/tickets/purchase-admissions/{orderNumber}/release` | 释放额度 |
| GET | `/internal/tickets/orders/{orderNumber}/issued` | 是否已出票（支付服务旧整单退款前置校验） |

### 创建订单流程

1. `OrderCreationServiceImpl` 校验购票人数和唯一性，统一选座模式。仅 `SPECIFIC` 可提交座位号，座位号必须互不重复且与票数相同。
2. 先查历史订单，新请求按用户与 `clientToken` 唯一键插入 `ADMITTING`。相同键存在请求记录时校验指纹，不一致返回 40900。获得租约后核验购票人、风控和实名额度。验证码挑战保留原订单号，客户端携带原 token 重试。
3. 正常路径保留原租约直到落单事务，恢复任务核实占位后推进到 `REQUESTED`。首次请求复用准入时的购票人快照，重试时重新加载并核对实名占位。读取节目并按订单号远程预占库存，使用服务端价格和座位生成订单快照。
4. `OrderPersistenceService.completeLocal` 在一个本地事务内将请求推进到 `CREATED` 并写入订单、明细与购票人快照，随后把订单号放入 Redis 超时关单队列。请求线程直接返回持久化订单；并发竞争/尚未提交时返回 `pending=true`，客户端轮询状态接口。
5. 不可重试错误、请求过期或补偿流程会触发补偿：`COMPENSATING` 下先本地释放票务额度，再远程释放 program 库存，成功后置为 `FAILED`；保留原幂等键用于查询失败结果，重新购票需使用新键。
6. 支付回调 `markPaid` 在订单分片提交支付状态、库存确认和出票任务。出票失败保留支付状态，租约到期后重试。超时补偿与补票共用票务库行锁。

补充：
- 下单由 `ADMITTING`（首次请求）或 `REQUESTED`（已准入的恢复请求）进入 `CREATED`。失败走 `COMPENSATING` → `FAILED`。请求线程与重试任务用条件更新 claim（写入下一次执行时间，REQUESTED 约 30 秒、COMPENSATING 约 15 秒），`OrderCreationService.retryRequests` 默认每秒重试；请求 5 分钟截止。FAILED 为粘性终态。
- `OrderPersistenceService` 在取消、支付确认、退款时与状态 CAS 同事务写入 `d_order_stock_task`（RELEASE/CONFIRM），由 `OrderStockTaskJob` 领取重试；库存释放/确认由节目服务按订单号幂等处理。
- 不再存在旧 Kafka 生产者/消费者、DLT、`d_order_event`、`d_order_paid_event` 与旧 relay job；只保留通知事件发件箱 `d_trade_notification_outbox` 与 `NotificationOutboxRelayJob`，由独立通知中心消费，详见第 10 节。

### 超时关单与状态机

- 每 10 秒合并数据库到期订单和 Redis 延迟队列，只有仍待支付且已到期的订单可以超时关闭。Redis 不可用时仍扫描数据库。
- 取消或超时执行 1→2，支付执行 1→3，退款执行 3→4。状态更新与库存任务写入同一事务，后台分别确认或释放座位。
- 支付回写必须提供与路径一致的订单号、实付金额和支付时间。金额不符返回冲突，订单已取消或支付时间达到截止时间返回 `ORDER_STATUS_INVALID`，支付服务据此申请退款。
- 票务模块（原 ticket-trade-service）与订单共用启动类、数据源和事务管理器：公开接口 `/ticket/tickets*`、`/ticket/refunds*`、`/ticket/changes*`、`/ticket/verify*`，管理端 `/ticket/admin/**`、`/ticket/admin/risk/**`、`/ticket/admin/purchase-rules`，内部接口 `/internal/tickets/**` 全部由交易核心提供；路径与前端契约不变。票务退款先本地冻结票/建退款单，再远程调 pay 部分退款与 program 释放库存，本地写订单退款台账、释放额度并标记票退款；远程步骤失败由 `TicketRefundRetryJob` 幂等重试。改签同理保留 `TicketChangeRetryJob`。

---

### 改签业务入口

外部和内部票务 Controller 均依赖 `service.ticket` 下的接口。实现位于 `service.impl.ticket`，各自负责下列业务。

- `TicketChangeService` 受理改签，推进目标库存、额度迁移、原库存释放和改签完成。
- `TicketChangeQueryService` 负责可选场次、票档和改签记录归属查询。
- `TicketChangePaymentService` 查询补款单，确认已支付后调用改签主流程继续推进。支付状态未知时保留重试，超时撤销前释放目标库存。
- `TicketChangeRefundService` 对退差价和迟到支付退款进行独立重试。

`TicketChangeRetryJob` 按任务状态调用主流程、补款或退款接口。`TicketChangePersistenceService` 继续负责票务本地事务和 Outbox。跨分片记账与远程库存操作仍依赖幂等及补偿。

## 5. ticket-pay-service（8085 / ticket_pay）

数据库为 2 库 × 2 表（`ticket_pay_0/1` × `d_pay_bill_0/1`，退款单同拓扑）。分片列 `order_number,out_order_no`，
基因同样取订单号末 4 位：支付单号是 `P+订单号`、退款单号是 `R+订单号`，前缀被算法忽略，
所以「回调按 out_order_no 查」「按订单号查」都只命中一个分片。

### 公共接口

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| POST | `/pay/payments` | 是 | `{orderNumber,channel?}` → `{outOrderNo,payUrl,channel,amount}` |
| GET | `/pay/payments/orders/{orderNumber}` | 是 | 支付单查询 |
| POST | `/pay/callback/mock` | 否（仅 MOCK 渠道） | `{outOrderNo,tradeNumber,amount}` 模拟支付成功，用于本地演示 |
| POST | `/pay/refunds` | 仅 ADMIN | `{orderNumber,amount?,reason?}` 旧整单退款，仅用于无票历史订单（已出票订单被 `hasTickets` 拒绝） |

### 内部接口（必须与 `PayClient` 一致）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/internal/payments` | `Result<PayBillDTO>`，body `PayCreateCommand`，按 orderNumber 幂等 |
| GET | `/internal/payments/orders/{orderNumber}` | `Result<PayBillDTO>` |
| POST | `/internal/refunds` | `Result<RefundBillDTO>`，body `RefundCommand` |
| GET | `/internal/bills/{orderNumber}` | `Result<PayBillDTO>`（订单侧对账） |
| GET | `/internal/refunds/orders/{orderNumber}` | `Result<RefundBillDTO>`（订单侧对账） |

### 渠道抽象

```java
public interface PaymentChannel {
    String code();                                   // MOCK / ALIPAY
    PayCreateResult create(PayBill bill);            // 返回 payUrl 等
    boolean verifyCallback(PayCallbackRequest req);  // 验签
    RefundResult refund(PayBill bill, String refundNumber, BigDecimal amount);
    RefundQueryStatus queryRefund(PayBill bill, String refundNumber);
}
```
- `MockPaymentChannel`：`@Profile({"local","test"})`；`payUrl` 返回 `mock://pay/{outOrderNo}`；`verifyCallback` 校验金额与支付单一致；退款记录写入 `d_mock_refund`。
- `AlipayPaymentChannel`：仅 `ticket.pay.alipay.enabled=true` 时注册；公钥模式 RSA2、默认沙箱网关、自实现最小协议客户端（无官方 SDK）。支持 `page.pay`（返回收银台 URL）、`trade.query`、`trade.refund`、`refund.query` 与异步通知验签；`PaymentChannel` 新增默认 `query(PayBill)` 用于回调丢失补偿。密钥只走环境变量，默认关闭，详见 [支付宝接入](../alipay-integration.md)。
- 渠道侧对账：`ChannelReconcileJob` 每日 02:20 对前一自然日执行（Redis 锁），优先解析支付宝 `trade` 日账单，账单不可用或渠道无账单能力时降级逐笔查询；批次/差异落 `d_pay_channel_reconcile_batch`、`d_pay_channel_reconcile_finding`（`ds_0` 单表）。主对账只报告不自动修复，ADMIN 接口 `POST /pay/admin/reconcile` 可手动补跑，只读页 `/admin/pay-reconcile` 查看。对账表通过支付服务 `single-tables` 映射到 `ds_0`。
- 改签差价结算：`d_pay_bill.biz_type=CHANGE_DIFF` + `biz_no=changeNo`，`out_order_no=PC{changeNo}-{订单基因}` 保留分片路由；支付回调/查单补偿对 CHANGE_DIFF 只确认支付，不触发原订单 PAID 通知。退款按订单聚合已支付 ORDER+CHANGE_DIFF 支付单余额；跨多张支付单时创建聚合父请求与子退款单（`parent_refund_request_no`/`aggregate_flag`），父请求汇总子单状态，子单各自绑定支付单渠道并幂等重试，已成功子单不重发。

### 回调流程

1. 回调入口：`POST /pay/callback/mock`（仅 local/test）与 `POST /pay/callback/alipay`（显式开启支付宝时注册，网关公开 POST 白名单）。两者都按 `outOrderNo` 查询支付单，核对渠道和金额；支付宝额外要求参数 RSA2 验签、`app_id` 匹配与 `trade_no` 一致，失败返回纯文本 `failure`，成功返回 `success`。
2. `RefundPersistenceService.confirmPayment` 将待支付单 CAS 1→3，并在同一本地事务写入 `d_pay_order_notification` 的 `PAID` 通知（`PayOrderNotificationService`）。
3. 立即投递和定时重试通过同一条条件更新认领通知；订单服务 `markPaid` 确认成功后删除通知。如果订单已取消或支付超时（返回 40902），先调用 `RefundService.refund` 持久化整单退款申请，再确认通知。其他失败保留通知并重试。
4. 支付宝查单补偿：`AlipayQueryCompensationJob` 每 60 秒扫描创建 2 分钟~24 小时的 `NO_PAY` 支付宝单（批量 100，可配），
   用 `next_query_time` 30 秒租约 CAS 认领；`trade.query` 返回 `TRADE_SUCCESS/TRADE_FINISHED` 且 `total_amount` 与本地一致时
   调用 `confirmPayment` 并立即投递 PAID 通知；失败按 1/2/4…分钟退避（上限 30 分钟）；`TRADE_CLOSED` 或金额不一致停止后续查询。
   新增列/索引通过 `sql/migrations/20261219-pay-alipay-query-*.sql` 升级。

### 退款流程

1. 支持票级部分退款：由交易核心以 `refundRequestNo` 发起（同一退款号幂等，按订单累计处理中+成功金额不得超过可退余额）；同时兼容旧整单退款（`R + 订单号` 唯一，仅 ADMIN 用于无票历史订单）。票级退款的手续费由交易核心按阶梯规则计算后传入。
2. 可退余额按订单聚合：已支付原订单支付单（`ORDER`）+ 改签补款支付单（`CHANGE_DIFF`）- 处理中/成功退款（聚合父行不重复计入）。单张支付单能覆盖时保持原行为（`out_order_no=refundRequestNo`）；需要跨多张支付单时创建父聚合请求（`aggregate_flag=1`，`out_order_no=refundRequestNo`）与子退款单（`parent_refund_request_no`，各自绑定 `pay_bill_id`/渠道，`out_order_no` 末尾带订单基因）。父行不参与渠道退款和重试，仅汇总子单状态：全部成功=成功、任一处理中=处理中、任一明确失败=失败并记录 `fail_reason` 告警线索；已成功子单不重发。
3. 插入处理中退款单（`next_attempt_at` 驱动重试）。`RefundServiceImpl` 每 1 秒巡检、15 秒条件更新认领：先按退款号查渠道结果，未找到才发起退款；渠道结果为 PENDING 或查询异常时保留处理中等待下次重试，渠道明确返回失败时标记失败（终态，不再自动重试）。
4. 渠道确认成功后，在本地事务内将退款单置为成功；旧整单退款才把支付单置为已退款并创建 `REFUNDED` 通知（交易核心 `markRefunded` 订单 3→4 后确认同步）；票级退款/改签退差/迟到退款的订单台账与票状态由交易核心按业务号幂等写入。改签退差不计入退票张数、不改变订单退款状态。
5. 升级前若有待处理退款单金额与实付金额不符，重试任务会保留记录并写入错误日志，需人工核对渠道流水。已完成的历史退款不会自动改写。

---

## 6. ticket-agent-service（8086 / ticket_agent）

聊天入口由 `AgentChatController` 注入三组接口，对应实现位于 `service.impl`。

| 接口 | 业务边界 |
| --- | --- |
| `ChatSyncService` | 同步回答。碰到需要确认的工具时提示转到流式聊天，禁止直接执行写操作 |
| `ChatStreamService` | SSE 对话、模型切换、工具暂停与确认单保存。首段输出或工具执行后停止切换模型 |
| `ChatConfirmationService` | 校验归属和有效期、一次性消费确认单、拒绝或复核并执行工具，成功后续答 |

`ChatContextPreparer` 读取历史、准备当前轮次，统一检索和证据判断。规则证据不足时直接拒答，统一助手仍可用工具补充证据。`ChatAnswerFinalizer` 对模型输出进行裁判和敏感信息过滤，再记录消息、用量、审计与符合条件的缓存。同步回答和流式回答保留各自的响应顺序。

### 公共接口

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/agent/chat` | `{type:assistant\|rule\|ops, chatId?, message, model?}`，SSE 流式返回（`SseEmitter`，事件名 `message`，结束事件 `done`，data 含 `{chatId}`；写操作确认会额外推送 `confirmation` 事件） |
| POST | `/agent/chat/sync` | 同上，非流式返回 `{chatId,answer,sources}`，便于测试 |
| POST | `/agent/chat/confirmations/{confirmationId}/approve` | 批准写操作确认单，返回 SSE 续跑流（执行被确认的工具并输出最终回答） |
| POST | `/agent/chat/confirmations/{confirmationId}/reject` | 取消写操作确认单，不执行写工具，取消结果写入会话 |
| GET | `/agent/models` | 可切换模型清单（含 `available`） |
| GET | `/agent/rag/search?q=` | RAG 检索调试（模式、命中与分数） |
| GET | `/agent/chat/sessions` | 当前用户会话列表 |
| GET | `/agent/chat/sessions/{chatId}/messages` | 会话消息 |
| DELETE | `/agent/chat/sessions/{chatId}` | 删除会话（逻辑删除） |
| POST | `/agent/structured/intent` | `{text}` → `{intent,confidence}` |
| POST | `/agent/structured/recommend` | `{text}` → `{keyword,city,category}` |
| GET | `/agent/observability/today` | 今日调用量/成功率/平均耗时/tokens |
| GET | `/agent/observability/traces?limit=20` | 最近调用链路 |
| GET | `/agent/observability/conversations` | 会话维度统计 |
| GET | `/agent/observability/mcp` | MCP 客户端连接状态 |
| POST | `/agent/admin/rag/eval` | ADMIN：RAG 离线评测 |
| POST | `/agent/admin/rag/answer-quality` | ADMIN：回答质量（拒答/幻觉）评测 |
| GET | `/agent/admin/knowledge/status` | ADMIN：知识库 active 版本、Embedding/检索后端状态 |
| GET | `/agent/admin/knowledge/versions` | ADMIN：知识库版本列表 |
| POST | `/agent/admin/knowledge/versions` | ADMIN：创建草稿（classpath 导入或上传 Markdown 文档） |
| POST | `/agent/admin/knowledge/versions/{id}/publish` | ADMIN：发布版本并同步 ES/Redis |
| POST | `/agent/admin/knowledge/versions/{id}/rollback` | ADMIN：回滚版本 |
| POST | `/agent/admin/knowledge/versions/{id}/reindex?reembed=` | ADMIN：重建版本索引 |

### AI 接入

- 聊天模型来源是 `ticket.ai.models[]`（每项为独立 OpenAI 兼容端点：`id` / `base-url` / `api-key` / `model` / `temperature`），`ticket.ai.default-model` 指定默认；`AiModelRegistry` 首次使用时构建并缓存 `ChatClient`，没有 Key 的模型标记为不可用。`spring.ai.openai.*` 仅作兼容保留，不是聊天模型来源。
- 请求字段为 `type`（`assistant`/`rule`/`ops`，缺省 assistant）、`chatId`、`message`、`model`；系统提示由 `AssistantPrompts` 在每次请求时按助手类型注入。
- 模型回退：请求模型不可用 → 默认模型 → 首个可用模型。
- 运行期容灾：每个模型独立熔断（连续失败 3 次/冷却 30 秒/半开单探测）；请求模型优先，失败按 `ticket.ai.models` 配置顺序切换到其他可用模型，仅首包前且未执行任何工具、错误属于超时/连接/429/5xx 等可重试类型时切换；4xx/内容策略拒绝不切换也不计熔断；指标 `ticket.ai.circuit{model}`、`ticket.ai.model.fallback{from,to,result}`。
- 无可用模型时：规则助手仍返回离线检索原文 + 引用（不视为失败）；其他助手同步接口抛 `AI_MODEL_NOT_CONFIGURED`，流式推送提示后以 `done` 结束；文案为「AI 模型未配置：请设置环境变量 AI_API_KEY 后重试。」。
- 会话：`d_chat_session` + `d_chat_history`；每轮取最近 `max-history-messages` 条拼成历史。
- 可观测：每次调用写 `d_ai_trace`（成功/失败都写）；`model` 记录实际模型，规则离线/输入防护/熔断降级时记录 `rag-hybrid`、`rag-keyword`、`guardrail`、`circuit-open` 等标记；每轮模型/工具耗时与 token 写入 `d_operation_log`（logger=`AiRound`）。
- 输入防护与 PII：`GuardrailService` 在调模型前拦截提示注入并脱敏日志；`PiiMaskingContext` 把手机号/身份证号/邮箱/银行卡号替换为稳定占位符，发往模型的消息与历史、工具结果回传模型前均脱敏，流式/同步回答与工具参数还原；脱敏链路异常 fail-closed 拒绝本次模型调用。
- 跨轮下单幂等：`OrderIdempotencyService` 用 Redis 存会话级 token（键=userId+chatId+购票参数指纹，TTL 30 分钟）；同参数跨轮复用，`newOrder=true` 轮换；结果未知保留 token 并自动查询一次最新订单；Redis 故障普通下单退化为确定性哈希，`newOrder` fail-closed。
- 写操作确认：`createOrder` 使用 Spring AI `requiresConfirmation` 元数据；模型请求只暂停不执行，服务端只读预校验节目/票档/数量/购票人/预估金额后写 Redis 确认单（5 分钟、一次性、绑定用户/会话/工具/参数指纹）；前端聊天流内卡片确认，`POST /agent/chat/confirmations/{id}/approve` 返回 SSE 续跑并执行工具，最终回答由模型基于工具结果生成；同步接口遇写工具直接拒绝并提示去流式聊天确认；确认前后消息均写入会话历史。
- 工具轮次：`AiToolRoundAdvisor` 位于 ToolCallingAdvisor 内层，达到 `ticket.ai.tool-calling.max-rounds`（默认 5）后剥离工具定义，强制模型基于已有结果收尾；`TracingToolCallingManager` 记录每轮工具执行耗时/token。工具轮次轨迹复用已有 `d_operation_log`，不迁移 `d_ai_trace`。

### 工具（assistant 类型）

`@Tool` 方法放在 `tool/TicketTools.java`，通过 `ChatClient.prompt().tools(ticketTools)` 注入：

| 工具 | 入参 | 逻辑 |
|---|---|---|
| `searchPrograms` | cityName?, keyword?, categoryName? | 调 `ProgramClient.searchPrograms`，返回精简列表文本 |
| `getProgramDetail` | programId | `ProgramClient.getProgram` |
| `listTicketCategories` | programId | `ProgramClient.listCategories` |
| `createOrder` | programId, categoryId, quantity, ticketUserName?, newOrder? | 每张票对应一位实名购票人，多人姓名用逗号分隔。仅有一位购票人且购买一张时可省略姓名。同一用户/会话/购票参数跨轮复用 `clientToken`（Redis，30 分钟）；只有用户明确要求再买一单时传 `newOrder=true` 轮换。结果未知时不要重复调用，先查最新订单。标记 `requiresConfirmation=true`，执行前必须经过两步确认。 |
| `getLatestOrder` | 无 | `OrderClient.getLatestOrder(userId)` |

> 工具内不能抛异常给模型：捕获后返回中文错误说明字符串。

### RAG（rule 类型，v2：向量 + 关键词混合检索 + 重排 + 证据门槛/裁判）

1. 知识库事实源：MySQL 不可变版本/文档/片段表（`d_knowledge_version`、`d_knowledge_document`、`d_knowledge_chunk`）；
   未发布版本时退回 `src/main/resources/knowledge/*.md`。正式知识库当前 103 个片段；支持多实例短轮询 active 版本无重启生效。
2. **向量化**：`EmbeddingModel` 可插拔——默认 `openai`（Ollama `qwen3-embedding:0.6b`，1024 维，OpenAI 兼容 `/v1/embeddings`）；
   远程不可用或 `provider=local` 时使用 `LocalHashEmbeddingModel`（中文 2-gram/英文词哈希 + L2 归一化）。
3. **向量库与降级**：主检索走 ES 3 节点 dense_vector kNN（多节点客户端轮询/故障摘除，每版本独立索引）；
   ES 不可用时从 Redis 快照加载内存 `SimpleVectorStore` 做语义降级；Redis 也不可用时退回关键词。发布/回滚同步 ES/Redis。
4. **混合召回**：向量路 + 关键词路（BM25）各取 `topK × candidate-multiplier` 个候选；
   RRF 融合，再按 `coverage-weight × 查询词覆盖率 + title-weight × 标题命中 + vector-weight × 向量相似度` 重排
   （默认权重 0.45 / 0.15 / 0.40）。
5. **证据门槛**：`EvidenceGate` 校验证据数量、覆盖度、重排分、向量相似度（真实 embedding 与关键词/本地哈希阈值分开）；
   不足时固定拒答，不调用生成模型；阈值用 41 主题 + 5 校准留出题 + 3 无答案题校准（见 `docs/ai-eval.md`）。
6. **生成后裁判**：本轮有检索片段或工具/MCP 结果时，回答生成后经 `AnswerJudgeService` 校验；
   `supported/partial/unsupported` 三态，仅 `unsupported` 拒答，`partial` 保留提示；裁判默认复用回答模型、可独立配置，
   超时/异常 fail-closed；流式回答先缓冲完整答案再输出。
7. 拼 Prompt：规则助手只能依据提供的官方规则片段；未覆盖的内容必须明确说明「规则库未收录」，禁止编造。
8. 无模型时返回命中片段原文并附引用（离线可用；`sources` 同步返回）；检索模式与分数可通过 `GET /agent/rag/search?q=` 查看。
9. `ticket.ai.rag.version=1` 可回退到纯关键词检索；指标 `ticket.ai.answer.guard{type,stage,result}`、`ticket.ai.chat{result=refused}`、
   `d_ai_trace` 记录门槛/裁判拒答原因。详见 [RAG 知识库与向量存储](../rag-vector-store.md) 与 [ADR-0007](../adr/0007-rag-knowledge-index.md)。

### 多模型切换

- 配置 `ticket.ai.models[]`：每个条目是独立的 OpenAI 兼容端点（id / base-url / api-key / model / temperature），
  首次使用时按需构建并缓存 `ChatClient`，构建失败或没有 Key 的模型标记为不可用，不影响服务启动。
- 请求体 `{"model":"qwen-max", ...}` 指定模型；未指定或指定了不可用模型时依次回退 `ticket.ai.default-model` 和首个可用模型。
- `GET /agent/models` 返回可切换清单（含 `available` 标记）。
- 调用链路 `d_ai_trace.model` 记录实际使用的模型 id，便于按模型统计成功率与耗时。

### 运维（ops 类型）

运维助手通过 MCP 客户端调用 agent 内部 MCP 工具服务（`ticket-agent-service:8086/mcp`，`McpToolCatalog`，懒加载 + 失败冷却 + 降级）；MCP 不可用时使用本地 `OpsTools`。两者部分重叠、能力互补：
- MCP 额外：`getGcMetrics`、`getThreadMetrics`、`getCpuMetrics`、`searchLogsByTraceId`。
- 本地额外：`queryOperationLogs`、`queryAiTraces`。
- 共同能力：服务列表、JVM 内存指标、日志检索（MCP `searchLogs` 与本地 `queryOperationLogs` 参数不同）。

本地 `OpsTools` 工具：
- `getServiceList`：注入 `DiscoveryClient` 列出全部服务及实例。
- `getServiceHealth(serviceName)`：通过 `RestClient` 调实例 `/actuator/health`。
- `getJvmMetrics(serviceName)`：调 `/actuator/metrics/jvm.memory.used`。
- `queryOperationLogs(keyword?, level?, traceId?, limit=20)`：查 `d_operation_log`。
- `queryAiTraces(limit=10)`：查 `d_ai_trace`。

MCP 连接关闭或不可用时，冷却期内直接使用本地工具，不阻塞运维请求。

---

## 7. MCP 工具服务（已并入 ticket-agent-service，8087 端口取消）

- 使用 `spring-ai-starter-agent-service-webmvc`，传输 Streamable HTTP，固定端点 `/mcp`（`application.yml` 的 `spring.ai.mcp.server.streamable-http.mcp-endpoint`）。
- 工具（`OpsMcpTools` 的 `@Tool`，经 `McpToolConfig` 的 `ToolCallbackProvider` 暴露；与 agent 本地 `OpsTools` 部分重叠、能力互补，MCP 额外提供 GC/线程/CPU 与按 trace 查日志，本地额外提供 AI 调用链路查询）：
  1. `getServiceList`
  2. `getServiceHealthOverview`
  3. `getJvmMetrics`
  4. `getGcMetrics`
  5. `getThreadMetrics`
  6. `getCpuMetrics`
  7. `searchLogs`（关键字/级别/traceId）
  8. `searchLogsByTraceId`
- 指标读取：`DiscoveryClient` 找到实例 → `RestClient` 调 actuator `/actuator/metrics/{name}`。
- 日志读取：`d_operation_log`。
- 启动后 `McpServerStartupLogger` 打印 `MCP server started, transport=streamable-http, endpoint=/mcp, tools=[...]`；无 MCP 客户端时可调 `/internal/mcp/tools`（受内部令牌保护）查看工具清单。`/mcp` 不要求网关令牌；agent 通过 MCP 客户端或本地降级工具访问。`TicketRequestContextFilter` 仍对 `/mcp` 放行，MCP 客户端默认指向 `http://localhost:8086`。源码位于 agent 的 `com.ticket.mcp` 包，复用 agent 的 `d_operation_log` Mapper（原 mcp 侧重复 PO/Mapper 已删除）。

---

## 8. 验收标准

1. `mvn -B -q -DskipTests install` 全量通过（JDK 21 release）。
2. `docker compose up -d` 后：eureka、gateway、全部业务服务健康检查为 UP。
3. 端到端（mock 支付）：
   - 登录 demo 用户 → 获取 token；
   - 节目列表/详情/票档；
   - 创建订单（clientToken）→ 重复请求返回同一订单；
   - 创建支付单 → mock 回调 → 订单状态变已支付；
   - 取消订单 → 库存回补；
   - 超时关单（可把 timeout 配成 1 分钟验证）→ 库存回补。
4. AI：
   - 未配置 Key 时规则助手 `/agent/chat*` 返回离线检索原文，其他助手返回明确中文提示，服务不崩溃；
   - 配置 Key 后 `/agent/chat/sync` 可返回模型回答；规则回答可带 `sources`；
   - `/agent/chat` SSE 有增量 `message` 事件，结束时推送 `done`（data 含 `{chatId}`）；
   - RAG 接口能命中规则片段。
5. `docs/deployment.md` 中的接口冒烟命令全部可执行通过。

---

## 9. 交易核心票务模块（原 ticket-trade-service，已并入 ticket-trade-service / ticket_order_0）

支付成功之后的票务履约模块，现与订单同进程、同数据源；票务单表通过 `!SINGLE` 规则落在 `ticket_order_0`（原 `ticket_order_0` 库取消）。详细流程、表结构与接口见
[票务闭环：出票、票夹、退改与实名核销](05-ticket-lifecycle.md)。

- 分层包：`ticket-trade-service` 内的 `com.ticket.trade` 下按 controller、service、service.impl、entity、mapper 分层，各层包含 ticket 子包；
- 用户接口 `/ticket/tickets*`、`/ticket/refunds*`、`/ticket/changes*`，核销接口 `/ticket/verify*`；
- 管理端 `/ticket/admin/purchase-rules`、`/ticket/admin/risk/*`、`/ticket/admin/backfill`、
  `/ticket/admin/verifiers`，以及用户角色管理 `/user/admin/users*`（用户服务）；
- 内部接口 `/internal/tickets/**` 由交易核心提供；调用 user/program/pay 仍通过 Feign + 服务身份令牌（`ticket-trade-service` 密钥）；
- 订单支付与出票任务同事务提交。票务库独立确认实名占位、出票并追加通知。退改签由 `d_ticket_refund` / `d_ticket_change` 负责重试，覆盖跨库台账、支付与库存调用。
- 配置前缀 `ticket.ticket`：`id-hmac-key`、`qr-signing-key`、`quota.*`、`verify.*`、`issue.*`；`order-paid-topic` 已随 Kafka 移除；
- 新增验收：
  1. 支付成功后可查询电子票与二维码；重复支付事件不重复出票；
  2. 同一证件并发下单只成功一单；重复核销只成功一次且失败写审计；
  3. 按票退票成功后订单进入部分退款/已退款、库存与额度释放、退款台账有记录；
  4. 改签成功后票面更新（含票面价改为目标票价）、改签次数为 1、原场次库存释放、目标场次库存扣减；补款/退差/超时撤销与迟到支付退款见票务生命周期文档；
  5. CHECKER 只能核销授权场次，管理员可在开演前且核销后 30 分钟内撤销并写审计。

---

## 10. ticket-notification-service（8089 / ticket_notification）

独立通知中心：交易核心通过 RabbitMQ 发来用户通知事件，本服务负责幂等消费、站内信落库、邮件/短信通道投递、
死信管理与 SSE 未读推送。它不调用交易/用户/支付服务，不需要服务签名私钥，只加载网关身份公钥并验签。

### 事件契约（`ticket-notification-api`）

| 事件类型 | 幂等键 | 交易成功点（同一本地事务写 Outbox） | 载荷快照 |
|---|---|---|---|
| `TICKET_ISSUED` | `TICKET_ISSUED:<orderNumber>` | `TicketIssuanceService.issue`（插入电子票之后） | 节目、场馆、场次、票档、数量、总金额、支付时间 |
| `TICKET_REFUNDED` | `TICKET_REFUNDED:<refundNo>` | `TicketRefundPersistenceService.complete` | 票码、节目、场次、票档、实付、手续费、实退金额、退款原因、退款时间 |
| `TICKET_CHANGED` | `TICKET_CHANGED:<changeNo>` | `TicketChangePersistenceService.complete` | 票码、节目、场馆、原/目标场次与票档、原/目标座位信息、改签时间 |
| `TICKET_AUTO_REFUNDED` | `TICKET_AUTO_REFUNDED:<refundNo>` | `TicketAutoRefundPersistenceService.completeSuccess` | 自动退款单号、整单退款金额、退款原因、退款时间 |
| `TICKET_AUTO_REFUND_FAILED` | `TICKET_AUTO_REFUND_FAILED:<refundNo>` | `TicketAutoRefundPersistenceService.completeFailure` | 自动退款单号、退款金额、退款原因、最终失败原因、失败时间 |

- `NotificationEvent` 是统一信封：`eventId/type/userId/orderNumber/occurredAt/payload(JsonNode)`；展示快照由交易核心生成，消费端不回查交易库。
- 按票退票与出票失败整单自动退款分别产生事件；自动退款成功/最终失败的事件与退款状态更新在同一个本地事务提交。
- 队列常量在 `NotificationMessaging`：主交换机 `ticket.notification.exchange`、主队列 `ticket.notification.queue`、死信交换机/队列 `ticket.notification.dlx` / `ticket.notification.dlq`。

### 可靠性

- 交易侧：Outbox relay 每秒扫描到期待投递事件，按 `claim_token` 租约抢占，RabbitMQ publisher confirm 成功才 `SENT`；失败递增尝试次数并按退避继续重试，broker 故障不回滚支付/出票/退款/改签。
- 消费侧：手动 ack；业务失败在监听器内重试（默认 3 次、300ms 间隔），耗尽后写 `d_notification_dead_letter` 并确认原消息；死信落库失败才 NACK 进 RabbitMQ DLQ。
- 站内信必发；站外通道路由可配置，默认邮件 + 短信，并按用户偏好（`d_notification_preference`，无记录默认两项开启）跳过关闭的渠道。邮件通过 `ticket.notification.channels.email.provider=mock|smtp` 选择实现（同一时刻只注册一个 `EMAIL` Bean）：Mock 使用稳定假地址；SMTP 通过 Spring Mail 发送 HTML + 纯文本邮件，投递时调用用户服务内部 `/internal/users/{id}/contact` 获取真实邮箱并回写 `recipient` 快照，查询失败按临时失败重试，无邮箱按永久失败直接 `FAILED`。`d_notification_delivery` 使用租约、退避和最大尝试次数，失败终态为 `FAILED`。dispatcher 发送前再次复核偏好，渠道已关闭的 PENDING 任务取消为 `CANCELLED` 且不调用渠道；已 SENT/FAILED 不回溯修改。
- 投递并发度、超时与按渠道熔断由 Resilience4j 配置；熔断打开时保留 `PENDING` 且不消耗最大尝试次数，冷却后重试。SMTP 4xx/超时/连接失败属于临时失败并计入熔断，普通 5xx 拒收与无效地址属于永久失败、不重试不熔断；MailHealthIndicator 关闭，SMTP 状态由投递熔断/指标体现。Mock 渠道支持模拟延迟用于容量基准。
- 失败投递管理：`GET /notification/admin/deliveries` 只返回最终失败任务；`POST /notification/admin/deliveries/{id}/retry` 把 `FAILED` 条件重置为 `PENDING`、attempts 清零、`next_retry_at=now` 并清空错误，由 dispatcher 异步重试；SENT/PENDING 或并发已变化的记录返回冲突。
- 管理端重放把原始消息发布回主队列，并用 attempts 乐观条件标记 `REPLAYED`；消费端仅按 `event_id` 幂等，不承诺 exactly-once。
- 死信重放、失败投递重试、偏好变更写入管理审计，成功记录操作人与前后状态，拒绝/失败记录结果与原因；
  通知运维台提供审计查询和数据保留清理预览/手动执行。
- 定时任务按保留期清理已读站内信（90 天）、SENT/CANCELLED 投递（30 天）、已重放死信（30 天）、
  已中继 Outbox（30 天）和管理审计（180 天）；待处理、未读、最终失败和待中继数据不自动删除。

### 公共接口（网关前缀 `/api`）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/notification/notifications?page=&size=` | 当前用户通知分页（时间倒序，size 最大 100） |
| GET | `/notification/notifications/unread-count` | 当前用户未读数 |
| POST | `/notification/notifications/{id}/read` | 标记本人单条已读（幂等，不能操作他人通知） |
| POST | `/notification/notifications/read-all` | 全部标记已读，返回本次更新数量 |
| GET | `/notification/notifications/stream` | SSE `text/event-stream`，事件名 `unread`，data 为当前未读数；首帧立即推送 |
| GET | `/notification/preferences`、`PUT /notification/preferences` | 当前用户邮件/短信开关；未保存返回两项开启，保存只影响之后产生的新通知 |
| GET | `/notification/admin/dead-letters?page=&size=` | 死信分页（ADMIN，待处理优先） |
| POST | `/notification/admin/dead-letters/{id}/replay` | 重放原始消息到主队列（ADMIN） |
| GET | `/notification/admin/deliveries?page=&size=` | 最终失败投递分页（ADMIN） |
| POST | `/notification/admin/deliveries/{id}/retry` | 人工重试失败投递，重置后交回 dispatcher（ADMIN） |
| GET | `/notification/admin/audits?page=&size=&action=&result=&operatorId=` | 管理操作审计分页（ADMIN） |
| GET | `/notification/admin/retention/preview` | 通知数据保留清理预览（ADMIN） |
| POST | `/notification/admin/retention/cleanup` | 手动执行通知数据保留清理（ADMIN） |
| GET/POST | `/ticket/admin/notification-outbox/retention/preview`、`/cleanup` | 交易服务提供的 Outbox 已中继事件预览与清理（ADMIN） |
| GET | `/notification/admin/index.html` | 通知运维台静态页（死信、失败投递、审计、保留清理，ADMIN，经网关访问） |

SSE 未读数变化在业务事务提交后触发：先推送本实例连接，再经 Redis Pub/Sub 频道 `ticket:notification:unread` 通知其他实例；消息带实例 ID，本实例回送时忽略。连接注册表按用户维护多个标签页并清理断线/超时连接，定时发送注释心跳。

### 数据表（`ticket_notification`）

| 表 | 说明 |
|---|---|
| `d_notification` | 站内信：`event_id` 唯一、用户/类型/标题/正文/订单号/业务号、发生/已读/创建时间 |
| `d_notification_delivery` | 站外投递：`event_id`+`channel` 唯一、收件人/标题/正文快照、状态（0 待投递/1 已投递/2 最终失败）、attempts、lease、最后错误 |
| `d_notification_dead_letter` | 消费死信：按 `event_id` upsert（解析失败可空）、原始消息、错误、attempts、状态（0 待处理/1 已重放）、重放次数 |
| `d_notification_preference` | 用户站外通知偏好：`user_id` 唯一、邮件/短信开关；无记录按两项开启，站内信不在控制范围 |
| `d_notification_audit` | 通知管理操作审计：操作人、动作、目标、结果、操作前后状态、说明与创建时间 |

### 配置与指标

- 通道：`ticket.notification.channels.default-channels`、`event-channels`、`mock-latency-ms`；投递：`ticket.notification.delivery.*`（batch/claim/max-attempts/backoff/interval/concurrency/resilience）；消费：`ticket.notification.consumer.max-attempts`/`retry-backoff-ms`；重放确认超时、SSE 超时/心跳/频道和保留期/清理 cron 在 `ticket.notification.replay.*` / `ticket.notification.sse.*` / `ticket.notification.retention.*`，默认值见 `ticket-notification-service/src/main/resources/application.yml`，可覆盖项在 `docker/nacos/config/ticket-notification-service.yml`。
- RabbitMQ 连接只走环境变量 `RABBITMQ_HOST/PORT/USER/PASSWORD/VHOST`；`publisher-confirm-type=correlated`、`publisher-returns=true`、监听手动 ack。
- Micrometer 计数：`ticket.trade.notification.outbox.publish{event_type,outcome}`、`ticket.notification.consume{event_type,outcome}`、`ticket.notification.delivery{channel,outcome}`、`ticket.notification.dead_letter{reason}`；Gauge：`ticket.trade.notification.outbox.backlog`、`ticket.trade.notification.outbox.oldest_pending_age_seconds`、`ticket.notification.delivery.backlog{status=PENDING|FAILED}`、`ticket.notification.dead_letter.backlog{status=PENDING}`，经各服务 actuator 暴露。

### 验收

1. 订单支付成功后生成一条站内信与 EMAIL/SMS 两条投递任务，重复消费同一事件不重复创建；
2. 按票退款与改签成功各生成对应站内信；出票失败自动退款不在当前通知范围内；
3. broker 暂停期间支付/出票仍成功，Outbox 保持待投递；broker 恢复后通知最终送达；
4. 消费失败重试耗尽后进入死信表，管理端可见并可重放；死信重放不会误标竞态失败；
5. 最终失败的站外投递在管理端可见、可重试，重试后由 Mock 通道最终变为已投递；重复重试返回冲突；
6. 用户关闭短信后，后续事件仍生成站内信但只创建邮件投递任务；关闭全部站外渠道时仍保留站内信；
7. SSE 首帧返回当前未读数，已读后归零，新通知到达后增长；前端铃铛、通知页和偏好设置可用。
8. 用户关闭渠道后，已入队的 PENDING 投递在发送前被取消为 CANCELLED 且不调用渠道；熔断打开期间保留 PENDING 且不消耗尝试次数；
9. 死信重放、失败投递重试、偏好变更产生审计记录，成功包含操作人和前后状态，冲突/拒绝包含原因；
10. 已读站内信、SENT/CANCELLED 投递、已重放死信、已中继 Outbox 和到期审计可预览并清理，待处理、未读、最终失败与待中继数据保留。
