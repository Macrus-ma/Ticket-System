# ADR-0001：版本矩阵对齐（Boot 4.2.0 + Cloud 2026.0.0 + AI 2.1.0）

- 状态：已采纳
- 日期：2026-12-09
- 决策人：项目维护者

## 背景

项目最初使用 **Spring Boot 4.1.3 + Spring Cloud 2026.0.0 + Spring AI 2.1.0**，并在各服务的 `application.yml` 中设置（当前 9 个部署单元，见 ADR-0003/0004）
`spring.cloud.compatibility-verifier.enabled=false` 让服务能够启动。

这是“绕过校验”，不是“版本对齐”，带来三个问题：

1. 启动检查被关闭后，版本不匹配造成的运行期问题（缺类、方法签名变化、自动配置假设失效）不会在启动时暴露；
2. 面试/评审时无法解释“为什么不报错”，需要额外辩护；
3. 任何人升级/降级任一依赖都可能悄悄破坏兼容性，缺少防漂移机制。

### 事实核查（本地仓库 BOM 与字节码）

| 证据 | 结论 |
|---|---|
| `spring-cloud-dependencies-2026.0.0.pom` 中 `<spring-boot.version>4.2.0</spring-boot.version>` | Cloud 2026.0.0 的官方基线是 Boot 4.2.0 |
| `spring-cloud-commons-5.1.0` 的 `SpringBootVersionVerifier` 静态初始化 `String 4.2` | 校验器默认只接受 Boot 4.2 |
| `CompatibilityVerifierProperties` 存在 `enabled` / `compatibleBootVersions` 两个字段 | 官方提供“关闭”和“声明兼容版本”两种逃生口，后者可审计但仍非对齐 |
| `spring-cloud-commons-4.3.3`（Cloud 2025.0.x）校验器只接受 Boot 3.5 | 本地没有与 Boot 4.1 对齐的 Cloud train，降级路线需连带降 AI/代码，成本更高 |
| Boot 4.1.3 → 4.2.0 传递版本：Framework 7.0.11→7.1.0、Security 7.1.3→7.2.0、Micrometer 1.17.3→1.18.0 | 升级幅度可控，无 Jakarta/Jackson 主版本变化 |

## 决策

升级根 POM `spring-boot.version` 到 **4.2.0**，并**删除全部 11 处** `spring.cloud.compatibility-verifier` 开关，
让兼容性校验保持默认开启；Cloud 2026.0.0 与 AI 2.1.0 版本不变。

同时新增防漂移检查：`tools/ci/verify-matrix.ps1` 校验「根 POM 的 Boot 版本 == Cloud BOM 声明的 `spring-boot.version`」
且全仓库不再出现 `compatibility-verifier` 开关。

## 备选方案与放弃原因

| 方案 | 放弃原因 |
|---|---|
| 保留 Boot 4.1.3，改用 `compatible-boot-versions: 4.1.3` | 仍是“声明兼容”而非官方对齐；运行期风险不消失 |
| 降级 Cloud 到 2025.0.x + Boot 3.5 + AI 1.x | 本地无 Boot 4.1 对应的 Cloud train；AI 2.1 API、MCP SDK、ShardingSphere 需大改，成本远高于升级 |
| AI 服务单独构建（双 BOM） | agent 同样依赖 Eureka/Feign（Cloud 5.1），拆开后 Cloud 版本撕裂，运维复杂度更高 |

## 验证

- `mvn -DskipTests compile`：全模块编译通过（Boot 4.2.0）。
- `mvn test`：当时的单元测试全部通过（网关验签/限流、节目、订单/对账、AI 评测与防护、监控告警状态机、RAG 离线基线）；当前测试数量与结果以 CI 为准。
- 启动冒烟（verifier 开启）：`ticket-eureka-server` 在 8761 启动、`ticket-gateway` 在 8080 启动，
  `/actuator/health` 均返回 200，日志无 `CompatibilityNotMet` / `not compatible`。
- 唯一编译告警：Spring AI 2.1 的 `OpenAiChatModel.Builder.toolCallingManager` 在 Boot 4.2 下标记过时，属后续清理项，不影响功能。

## 后果

- 正向：版本矩阵可解释、可验证；升级 Cloud/AI 时校验器会第一时间报错；文档不再需要“绕行说明”。
- 负向：Boot 4.2 带来 Framework 7.1 / Security 7.2 等小版本升级，需要按 `docs/deployment.md` 的启动与冒烟说明回归；
  后续升级 Cloud/AI 时必须同步确认其 BOM 声明的 `spring-boot.version`。

## 参考

- `tools/ci/verify-matrix.ps1`：版本漂移检查脚本
- `docs/deployment.md`：部署与启动冒烟说明
