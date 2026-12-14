# ADR-0002：用 Nacos 作为配置中心（自研轻量客户端接入 Boot 4.2 ConfigData）

- 状态：已采纳
- 日期：2026-12-09
- 决策人：项目维护者

## 背景

项目采用 Spring Cloud 2026.0.0 + Spring Boot 4.2.0，注册中心是 Eureka。全仓库只有
`application.yml` + 环境变量，没有任何配置中心：

1. 环境差异全靠 11 份 yml 复制粘贴，改一个限流参数要改代码、重新打包、重启全部实例；
2. 无法在线调整业务参数（限流阈值、关单时长、发件箱补偿、缓存 TTL、AI 检索参数）；
3. 配置漂移无人发现，yml 与部署脚本各写一份默认值。

目标：引入配置中心，支持集中管理 + 启动时拉取 + 运行期热更新，同时**不牺牲可用性**：
配置中心故障时服务仍能用本地配置启动。

## 方案对比

| 方案 | 结论 | 原因 |
|---|---|---|
| `spring-cloud-starter-alibaba-nacos-config`（2023.0.3.2） | 放弃 | 该版本编译依赖 Boot 3.2 的 `org.springframework.boot.actuate.*`（Boot 4.2 已迁到 `spring-boot-health` 等新包）与 `org.springframework.boot.BootstrapRegistry`（Boot 4.2 已移到 `org.springframework.boot.bootstrap`）；本地离线仓库也没有与 Boot 4.2 / Cloud 2026 对齐的 SCA 版本。实测加载即 `NoClassDefFoundError`，不是改几个版本号能解决的 |
| 降级到 Boot 3.5 + Cloud 2025 + SCA 2025 | 放弃 | 与项目已采纳的版本矩阵（ADR-0001）冲突，且要连带降 Spring AI / Security / Kafka，成本与风险远大于收益 |
| Spring Cloud Config Server | 放弃 | 引入额外服务端 + Git 后端，运维面更大；用户明确要求用 Nacos |
| Nacos 官方客户端 + Boot 4.2 ConfigData 扩展点（本方案） | 采纳 | nacos-client 2.3.2 只依赖 Nacos 协议，与 Spring 版本解耦；ConfigData 是 Boot 官方扩展点，`spring.config.import=nacos:` 的写法和 SCA 完全一致，后续 SCA 出 Boot 4 版本时可直接换回 starter |

## 决策

新增框架模块 `ticket-framework/ticket-common-config`：

- 用 `ConfigDataLocationResolver` + `ConfigDataLoader` 注册 `nacos:` 协议，
  写法与 SCA 一致：`spring.config.import: optional:nacos:<dataId>.yml?group=ticket-system`；
- 配置项命名沿用 SCA：`spring.cloud.nacos.config.*`（server-addr / namespace / group /
  file-extension / username / password / timeout / refresh-enabled / preference）；
- `preference=remote`（默认）时把 Nacos 配置标记为 profile-specific，实现**远端覆盖本地默认值**；
  `preference=local` 可切回本地优先，方便本地联调；
- 所有 import 都写 `optional:`：Nacos 不可用时记 WARN 继续启动，本地 yml 是完整可用的默认值；
- 热更新链路：Nacos 监听回调 → 原地替换属性源里的 Map → 发布 `EnvironmentChangeEvent`
  （`@ConfigurationProperties` 重新绑定）→ 刷新 `@RefreshScope` bean；
- 依赖放在 `ticket-services` 父 POM，11 个服务统一获得，避免漏配；
- 配置内容按 `docker/nacos/config/<dataId>.yml` 版本化，`tools/nacos/seed-config.ps1` 一键发布。

## 后果

- 正向：
  - 可调参数集中到 Nacos，发布后秒级生效，不用重新打包；
  - 配置中心故障不影响启动（optional 降级），且本地 yml 仍可独立跑；
  - 不引入与 Boot 4.2 不兼容的第三方 starter，版本矩阵（ADR-0001）不被破坏；
  - 全链路有日志可观测：`[Nacos Config] 加载配置成功 ...` / `配置已热更新 ... 变更键=[...]`。
- 负向：
  - 自研模块需要自己维护（见 `ticket-framework/ticket-common-config`），SCA 出 Boot 4 版本后可平滑换回；
  - 只支持 yml/yaml/properties 三种格式（SCA 还支持 json/xml，本项目用不到）；
  - 暂时没有提供 actuator 端点查看“当前加载了哪些 dataId”，只有启动日志与热更新日志；
  - 启动时若 Nacos 不可用：本次启动不注册热更新监听（避免客户端无意义重试刷 ERROR），
    用本地配置运行；Nacos 恢复后需重启服务才能接上配置中心。

## 验证

- `mvn -DskipTests compile`：全模块编译通过；
- 本机 Nacos 2.5.2（standalone）实测：服务启动日志出现 `[Nacos Config] 加载配置成功`，
  Nacos 中的 `server.port` 覆盖本地 yml（服务实际监听 Nacos 指定端口）；
  修改 `eureka.server.eviction-interval-timer-in-ms` 后日志出现
  `配置已热更新 ... 变更键=[...]`，当时额外暴露的 `/actuator/env` 与 `/actuator/configprops` 中的值同步变化（9000 → 12000）；
- 停掉 Nacos（指向不可达地址）后启动：日志 WARN 提示配置中心不可用、服务 5 秒级启动完成
  且 `/actuator/health` 返回 UP，说明 optional 降级生效。

## 参考

- [Spring Boot ConfigData API](https://docs.spring.io/spring-boot/reference/features/external-config.html)
- [Nacos 配置中心](https://nacos.io/docs/latest/manual/admin/config/)
- `docs/deployment.md` 的「配置中心」一节
- `tools/nacos/seed-config.ps1`
