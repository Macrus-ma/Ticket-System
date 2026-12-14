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

每个服务固定四层（以 user 为例）：

```
com.ticket.user
├── UserServiceApplication.java
├── interfaces/rest/UserAuthController.java
├── interfaces/dto/LoginRequest.java
├── interfaces/assembler/UserAssembler.java
├── service/impl/UserAuthServiceImpl.java
├── application/command/...
├── domain/model/User.java
├── domain/repository/UserRepository.java
├── domain/service/...
└── infrastructure/persistence/{po,mapper,UserRepositoryImpl}.java
    infrastructure/cache/...
    infrastructure/config/...
```

- Controller 只做参数校验 + 调用 application + 组装 response；禁止注入 Mapper。
- `@Transactional` 只出现在 application 层。
- domain 层不出现 Spring/MyBatis 注解。
- 实体与 PO 分离；PO 继承 `com.ticket.common.mybatis.domain.BasePO`。
- Mapper 接口放在 `infrastructure/persistence/mapper`，用 `@Mapper` 注解（避免 @MapperScan 跨服务误扫）。

### 0.3 启动类模板

```java
@SpringBootApplication(scanBasePackages = {"com.ticket.user", "com.ticket.common"})
@EnableFeignClients(basePackages = "com.ticket.api")
@MapperScan("com.ticket.user.infrastructure.persistence.mapper")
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

- 端口：gateway 8080、user 8091、base-data 8082、program 8083、order 8084、pay 8085、agent 8086、mcp 8087、eureka 8761（8081 常被本机其他程序占用，用户服务改用 8091）。
- **禁止**在 yml 中写死真实密码/密钥，全部走 `${ENV:默认值}`。
- 数据库连接池使用 Boot 默认 Hikari，显式配置 `maximum-pool-size: 10`。
- 日志：`logging.pattern.console` 带上 `%X{traceId:-}`；不要打印请求体中的密码/证件号。

### 0.5 认证与请求头

- 网关用短期服务凭证传递已验证的用户和会话，并通过 `traceparent` 传递链路上下文。响应返回 `X-Trace-Id`。
- 业务服务通过 `UserContext.requireUserId()` 获取用户；**禁止从请求体/查询参数接收 userId**。
- 内部接口通过 `X-Service-Token` 验证服务身份。网关屏蔽 `/internal/**` 和 `/channel/internal/**`。
- 密码使用 `PasswordEncoder`（BCrypt）；实名证件号使用 AES-GCM 加密（见 0.8）。

### 0.6 返回值与异常

- 统一返回 `com.ticket.common.core.api.Result<T>`（record），分页使用 `PageResult<T>`。
- 业务失败抛 `BusinessException(ResultCode.XXX, "中文提示")`；禁止 `return null` 表示错误。
- 参数校验用 `jakarta.validation` 注解 + `@Valid`。
- 全局异常处理已由 `ticket-common-web` 提供，不要重复定义。

### 0.7 数据库与事务

- 只允许访问本服务对应的 database（见 sql 脚本）。
- 主键 `IdType.INPUT` + `SnowflakeIdGenerator.getInstance().nextId()` 生成。
- 审计字段由 `BasePO` + `AuditMetaObjectHandler` 自动填充，业务代码不要手写。
- 状态更新必须使用 CAS（`UPDATE ... SET status = #{target}, version = version + 1 WHERE order_number = ? AND status = #{expected}`），通过 Mapper 自定义 SQL 实现。
- 订单/支付服务是分库分表实现的（订单 2 库 × 4 表、支付 2 库 × 2 表，见架构文档 §7.1），
  写 SQL 时必须让 `WHERE` 带上分片列：`d_order` 用 `user_id` 或 `order_number`，
  `d_order_item` / `d_order_ticket_user` 用 `order_number`，`d_pay_bill` / `d_refund_bill` 用 `order_number` 或 `out_order_no`；
  只按 `client_token` 这类非分片列查询会广播到全部分片，禁止出现在在线链路里。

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
| POST | `/user/auth/register` | 否 | `{mobile,password,nickName,captchaId,captchaCode}` |
| POST | `/user/auth/login` | 否 | `{mobile,password}` → `{token,user:{id,mobile,nickName,avatar,role}}` |
| POST | `/user/auth/logout` | 是 | 删除 Redis 会话 |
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

1. 注册：手机号唯一；验证码校验后删除；密码 8-32 位且包含字母+数字，BCrypt 存储。
2. 登录：失败 5 次锁定 15 分钟（Redis `ticket:user:login:fail:{mobile}`）；成功后写 Redis 会话 `ticket:user:login:{userId}`（TTL 与 JWT 一致），返回 JWT。
3. 登出：删除 Redis 会话；网关后续请求因会话不存在而 401（网关可选校验）。
4. 购票人：最多 10 个；删除为逻辑删除。

---

## 2. ticket-base-data-service（8082 / ticket_base_data）

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| GET | `/base-data/areas/tree` | 否 | 返回城市列表（`type=2`，按 sort） |
| GET | `/base-data/areas/hot` | 否 | 热门城市 |
| GET | `/base-data/areas/{id}` | 否 | 地区详情 |
| GET | `/internal/areas/{id}` | 内部 | `Result<AreaDTO>` |
| GET | `/internal/areas?parentId=` | 内部 | `Result<List<AreaDTO>>` |
| GET | `/internal/areas/hot-cities` | 内部 | `Result<List<AreaDTO>>` |

业务规则：结果缓存 Redis `ticket:basedata:area:*` 30 分钟；更新数据时删除缓存；无更新接口时提供 admin 更新可选。

---

## 3. ticket-program-service（8083 / ticket_program）

### 公共接口

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| GET | `/program/programs?cityId=&categoryId=&keyword=&page=1&size=10&sort=showTime` | 否 | 分页列表，Elasticsearch 优先、MySQL 降级，`PageResult<ProgramCardDTO>` |
| GET | `/program/programs/{id}` | 否 | 详情 `ProgramDTO` |
| GET | `/program/programs/{id}/categories` | 否 | `List<TicketCategoryDTO>` |
| GET | `/program/programs/{id}/seat-map?categoryId=` | 否 | 座位图 `SeatMapDTO`（懒生成布局并返回实时状态） |
| GET | `/program/categories` | 否 | 节目分类列表 |
| POST | `/program/admin/programs` | ADMIN | 新增节目 |
| PUT | `/program/admin/programs/{id}` | ADMIN | 编辑节目 |
| POST | `/program/admin/programs/{id}/status?status=` | ADMIN | 上下架 |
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
| GET | `/internal/programs/search?cityId=&keyword=&page=&size=` | `Result<List<ProgramDTO>>`（供 AI 工具，见下） |
| POST | `/internal/programs/stock/deduct` | `Result<StockDeductResult>`，请求含 `seatNos` + `seatMode` |
| POST | `/internal/programs/stock/release` | `Result<Void>` |
| POST | `/internal/programs/stock/confirm` | `Result<Void>`，支付成功把锁定座位迁移为已售 |

> 说明：`ProgramClient` 需要新增 `searchPrograms` 方法（Lead 已确认允许扩展）。参数：`Long cityId, String keyword, Integer page, Integer size`，返回 `Result<List<ProgramDTO>>`。

### 选座模式（新增）

- `SeatMode`：`NONE`（默认，按票档余票）、`SPECIFIC`（指定座位）、`AUTO`（自动配座）。
- 三 Hash：`ticket:seat:{programId}:{categoryId}:unsold|locked|sold`，锁定/已售 value 为 `orderNumber|座位信息`。
- Lua：`seat_deduct.lua`（校验余票与座位 → 扣余票 → 未售→锁定）、
  `seat_confirm.lua`（锁定→已售）、`seat_release.lua`（锁定/已售→未售 + 余票回补）。
- 座位布局懒生成：首次查座位图/选座时按 `total_stock` 生成（每排 20 座），写入 `d_seat` 并初始化三 Hash。
- 下单：`d_seat` 锁定 + 票档余量 CAS + `d_stock_log(seat_mode,seat_info)` 在同一事务；
  DB 失败回滚 Redis 座位；取消/退款按流水中的 `seat_info` 回退座位与余票。
- 详细设计见 `03-seat-selection.md`。

### 库存设计（核心）

Redis：
- 余票 Hash：`ticket:stock:{programId}`，field = `categoryId`，value = 余量；TTL = 距开演时间（最少 1 小时，最多 30 天）。
- 预扣流水：`ticket:stock:deduct:{orderNumber}` = `"programId:categoryId:quantity"`，TTL 24h。

扣减流程（`deductStock`）：
1. 参数校验：数量 1-6，订单号非空。
2. Redis `SETNX ticket:stock:deduct:{orderNumber}`：
   - 失败 → 查询 `d_stock_log`（order_number + type=1）；存在则按流水返回原结果（幂等），不存在返回冲突。
3. 初始化余票 Hash（不存在时）：`SELECT` 票档，写入 Hash（`HSETNX` 每个票档），并设置 TTL。
4. 执行 Lua（`resources/lua/stock_deduct.lua`）：
   - 校验 field 存在且余量 >= quantity；
   - `HINCRBY -quantity`；
   - 返回新余量；不足返回 -1。
5. DB 事务：`UPDATE d_ticket_category SET remain_stock = remain_stock - #{qty}, version = version + 1 WHERE id = #{id} AND remain_stock >= #{qty}`；
   `INSERT d_stock_log(order_number, type=1, ...)`。任一失败 → 回滚 Redis（HINCRBY +quantity、删除预扣 key）并抛业务异常。
6. 返回单价/总额/新余量。

释放流程（`releaseStock`）：
1. 先查 `d_stock_log`（order_number + type=2）：存在则幂等返回。
2. Lua `HINCRBY +quantity`（若 key 不存在则跳过，靠对账兜底）。
3. DB：`UPDATE ... remain_stock = remain_stock + qty`；`INSERT d_stock_log(type=2)`。
4. 删除预扣 key（可选，保留 24h 更利于排查）。

缓存：
- 详情：Caffeine（1 分钟，1000 条）+ Redis `ticket:program:detail:{id}`（30 分钟 ± 随机 5 分钟）。
- 票档：Redis `ticket:program:categories:{id}`（10 分钟）。
- 更新节目/票档后删除对应缓存。

对账任务：`@Scheduled(cron = "0 0 3 * * ?")` 比对 Redis 余量与 `d_ticket_category.remain_stock`，差异记录日志并告警（`log.error`），不自动覆盖 Redis。

---

## 4. ticket-order-service（8084 / ticket_order）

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
| POST | `/internal/orders/{orderNumber}/paid` | `Result<Void>`，body `OrderPaidCommand` |
| POST | `/internal/orders/{orderNumber}/refunded` | `Result<Void>` |
| GET | `/internal/orders/users/{userId}/latest` | `Result<OrderDTO>` |

### 创建订单流程

1. `OrderServiceImpl` 校验购票人数和唯一性，统一选座模式。仅 `SPECIFIC` 可提交座位号，座位号必须互不重复且与票数相同。
2. `OrderCreationService` 按用户与 `clientToken` 查询 `d_order_request`，兼容只有订单记录的历史数据。新请求由唯一索引去重，同一键的请求指纹不一致时返回冲突。
3. 请求线程和定时重试任务通过条件更新认领 `REQUESTED` 请求。`OrderReservationService` 核对购票人归属、读取节目并按订单号预占库存，使用服务端价格和座位生成快照。未指定座位时不生成排号与座号。
4. `OrderPersistenceService.prepare` 在同一事务内将请求推进到 `READY` 并写入发件箱，提交后投递 Kafka。缺少发布器或投递失败时尝试同步建单。消费和同步建单共用 `complete` 事务，确认事件、更新请求状态并写入订单、票品与购票人。
5. 落库完成后调度超时关单。请求线程最多等待 `confirm-timeout-ms` 确认落库，超时返回 `pending=true`。客户端可轮询状态接口，成功后再加载详情。
6. 不可重试错误、请求过期或发件箱判死会触发补偿。库存释放成功后请求置为 `FAILED`，保留原幂等键用于查询失败结果。重新购票需使用新键。遇到网络超时应先用原键重试，避免重复下单。

### 超时关单与状态机

- 每 10 秒合并数据库到期订单和 Redis 延迟队列，只有仍待支付且已到期的订单可以超时关闭。Redis 不可用时仍扫描数据库。
- 取消或超时执行 1→2，支付执行 1→3，退款执行 3→4。状态更新与库存任务写入同一事务，后台分别确认或释放座位。
- 支付回写必须提供与路径一致的订单号、实付金额和支付时间。金额不符返回冲突，订单已取消或支付时间达到截止时间返回 `ORDER_STATUS_INVALID`，支付服务据此申请退款。

---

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
| POST | `/pay/refunds` | 是 | `{orderNumber,amount?,reason?}` 整单退款，金额省略或等于实付金额 |

### 内部接口（必须与 `PayClient` 一致）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/internal/payments` | `Result<PayBillDTO>`，body `PayCreateCommand`，按 orderNumber 幂等 |
| GET | `/internal/payments/orders/{orderNumber}` | `Result<PayBillDTO>` |
| POST | `/internal/refunds` | `Result<RefundBillDTO>`，body `RefundCommand` |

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
- `MockPaymentChannel`：`payUrl` 返回 `mock://pay/{outOrderNo}`；`verifyCallback` 校验金额一致。
- `AlipayPaymentChannel`：可用 properties 开关，未配置密钥时 `@ConditionalOnProperty` 不注册；实现占位但编译通过。

### 回调流程

1. 按 `outOrderNo` 查询支付单，核对渠道和金额。Mock 仅在 local 和 test 环境启用。
2. 将待支付单更新为已支付，同时在本地事务写入 `PAID` 通知。立即投递和定时重试通过同一条条件更新认领通知。
3. 订单服务确认成功后删除通知。如果订单已取消或支付超时，先持久化退款申请再确认通知。其他失败保留通知并重试。

### 退款流程

1. 每个订单只允许一笔全额退款。用户入口先校验支付单归属，新申请要求支付单已支付。当前服务未实现知识库示例中的阶梯手续费。
2. 插入处理中退款单，固定退款号为 `R + 订单号`。按退款号先查渠道结果，未找到才发起退款。结果未确定时等待重试。
3. 渠道确认成功后，在本地事务内将退款单置为成功、支付单置为已退款并创建 `REFUNDED` 通知。订单服务确认后标记同步完成并删除通知。
4. 升级前若有待处理退款单金额与实付金额不符，重试任务会保留记录并写入错误日志，需人工核对渠道流水。已完成的历史退款不会自动改写。

---

## 6. ticket-agent-service（8086 / ticket_agent）

### 公共接口

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/agent/chat` | `{type:assistant|rule|ops, chatId?, message}`，SSE 流式返回（`SseEmitter`，事件名 `message`，结束事件 `done`） |
| POST | `/agent/chat/sync` | 同上，非流式返回 `{chatId,answer}`，便于测试 |
| GET | `/agent/chat/sessions` | 当前用户会话列表 |
| GET | `/agent/chat/sessions/{chatId}/messages` | 会话消息 |
| DELETE | `/agent/chat/sessions/{chatId}` | 删除会话（逻辑删除） |
| POST | `/agent/structured/intent` | `{text}` → `{intent,confidence}` |
| POST | `/agent/structured/recommend` | `{text}` → `{keyword,city,category}` |
| GET | `/agent/observability/today` | 今日调用量/成功率/平均耗时/tokens |
| GET | `/agent/observability/traces?limit=20` | 最近调用链路 |
| GET | `/agent/observability/conversations` | 会话维度统计 |

### AI 接入

- 依赖 `spring-ai-starter-model-openai`；`application.yml`：
  ```yaml
  spring:
    ai:
      openai:
        base-url: ${AI_BASE_URL:https://api.deepseek.com}
        api-key: ${AI_API_KEY:}
        chat:
          options:
            model: ${AI_MODEL:deepseek-chat}
            temperature: 0.7
  ticket:
    ai:
      enabled: ${AI_ENABLED:true}
      max-history-messages: 10
  ```
- `ChatClient` 通过 `ChatClient.Builder` 构造，`defaultSystem` 按助手类型设置。
- API Key 为空或 `dummy` 时：`/agent/chat*` 返回 `AI_MODEL_NOT_CONFIGURED` 中文提示；服务必须能正常启动。
- 会话：`d_chat_session` + `d_chat_history`；每轮取最近 `max-history-messages` 条拼成历史。
- 可观测：每次调用写 `d_ai_trace`（成功/失败都写）。

### 工具（assistant 类型）

`@Tool` 方法放在 `domain/tool/TicketTools.java`，通过 `ChatClient.prompt().tools(ticketTools)` 注入：

| 工具 | 入参 | 逻辑 |
|---|---|---|
| `searchPrograms` | cityName?, keyword?, categoryName? | 调 `ProgramClient.searchPrograms`，返回精简列表文本 |
| `getProgramDetail` | programId | `ProgramClient.getProgram` |
| `listTicketCategories` | programId | `ProgramClient.listCategories` |
| `createOrder` | programId, categoryId, quantity, ticketUserName? | 每张票对应一位实名购票人，多人姓名用逗号分隔。仅有一位购票人且购买一张时可省略姓名。同一轮工具调用按节目、票档及有序购票人 ID 列表复用 `clientToken`。 |
| `getLatestOrder` | 无 | `OrderClient.getLatestOrder(userId)` |

> 工具内不能抛异常给模型：捕获后返回中文错误说明字符串。

### RAG（rule 类型，v2：向量 + 关键词混合检索 + 重排）

1. 启动时读取 `src/main/resources/knowledge/*.md`（至少放两份：订票规则、退票规则，内容基于技术规格文档整理），
   按标题/分隔线切块，内存保存 `List<KnowledgeChunk>{title, content, keywords}`。
2. **向量化**：`EmbeddingModel` 可插拔——默认 `LocalHashEmbeddingModel`（中文 2-gram/英文词哈希到 512 维 + L2 归一化，
   零网络依赖、结果确定）；`ticket.ai.embedding.provider=openai` 时改用任意 OpenAI 兼容 `/embeddings`
   （如百炼 `text-embedding-v3`）。
3. **向量库**：启动时把全部片段写入 Spring AI `SimpleVectorStore`（进程内内存，重启重建）；
   索引构建失败时自动降级，不影响服务启动。
4. **混合召回**：向量路（余弦相似度，阈值 `similarity-threshold`）+ 关键词路（BM25）各取
   `topK × candidate-multiplier` 个候选。
5. **RRF 融合**：`score = Σ 1/(rrf-k + rank)`，只依赖名次，不用手工调两路权重。
6. **重排**：`coverage-weight × 查询词覆盖率 + title-weight × 标题命中 + vector-weight × 向量相似度`，
   压制「只命中一个泛词」的片段；`rerank=false` 时直接用 RRF 分。
7. 拼 Prompt：`以下是官方规则片段：... 用户问题：... 只依据片段回答，无法确定时明确说明`。
8. 无模型时返回命中片段原文（离线可用）；检索模式与分数可通过 `GET /agent/rag/search?q=` 查看。
9. `ticket.ai.rag.version=1` 可回退到纯关键词检索（向量索引不可用时也会自动回退）。

### 多模型切换

- 配置 `ticket.ai.models[]`：每个条目是独立的 OpenAI 兼容端点（id / base-url / api-key / model / temperature），
  启动时按需懒构建 `ChatClient`，构建失败或没有 Key 的模型标记为不可用，不影响服务启动。
- 请求体 `{"model":"qwen-max", ...}` 指定模型；未指定或指定了不可用模型时回退 `ticket.ai.default-model`。
- `GET /agent/models` 返回可切换清单（含 `available` 标记）。
- 调用链路 `d_ai_trace.model` 记录实际使用的模型 id，便于按模型统计成功率与耗时。

### 运维（ops 类型）

本地工具（不依赖 MCP 客户端，降低部署复杂度）：
- `getServiceList`：注入 `DiscoveryClient` 列出全部服务及实例。
- `getServiceHealth(serviceName)`：通过 `RestClient` 调实例 `/actuator/health`。
- `getJvmMetrics(serviceName)`：调 `/actuator/metrics/jvm.memory.used`。
- `queryOperationLogs(keyword?, level?, traceId?, limit=20)`：查 `d_operation_log`。
- `queryAiTraces(limit=10)`：查 `d_ai_trace`。

---

## 7. ticket-mcp-server（8087 / ticket_agent 库）

- 使用 `spring-ai-starter-mcp-server-webmvc`，传输 Streamable HTTP，端点 `/mcp`（如框架版本默认不同，按官方配置调整并在 README 记录）。
- 工具（通过 `ToolCallbackProvider` 暴露，与 agent 运维工具能力一致）：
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
- 要求：服务启动日志打印「MCP server started」，并可通过 curl 调用工具（无 MCP 客户端时可用 `/mcp` 协议测试，或提供 `/internal/mcp/tools` 调试接口列出工具名）。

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
   - 未配置 Key 时 `/agent/chat` 返回明确中文提示，服务不崩溃；
   - 配置 Key 后 `/agent/chat/sync` 可返回模型回答；
   - `/agent/chat` SSE 有增量事件；
   - RAG 接口能命中规则片段。
5. `docs/deployment.md` 中的接口冒烟命令全部可执行通过。
