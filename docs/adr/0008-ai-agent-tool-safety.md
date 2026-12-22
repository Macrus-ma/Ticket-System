# ADR-0008：AI 助手工具调用安全与可靠性

- 状态：已采纳（2026-12-19）
- 范围：`ticket-agent-service`

## 背景

AI 助手从“回答问题”扩展到“调用工具创建订单”后，模型调用不再是无副作用的读操作：会话跨轮、进程多实例、
Streaming 连接、工具循环、第三方模型数据出境都会影响订单正确性与用户隐私。原有实现只有单模型熔断、
工具审计和日志脱敏，仍存在四类风险：

1. 幂等键只在单次请求的工具实例内缓存，跨轮重试或追问可能重复下单；
2. 所有模型共用一个熔断器，单个供应商故障会连带所有模型降级；
3. 没有工具调用轮次上限，异常循环不可控；写工具直接执行，缺少用户确认；
4. 用户输入、历史消息和工具结果中的 PII 会发往第三方模型。

## 决策

1. **跨轮下单幂等（Redis + 确定性兜底）**
   - 键：`ticket:agent:order-token:{userId}:{chatId}:{sha256(购票参数指纹)}`，TTL 30 分钟（可配）；
   - 同会话同参数复用 token；工具参数新增 `newOrder`，只有用户明确要求再买一单时传 `true` 轮换；
   - 明确失败释放 token 允许重试；结果未知（超时/可重试错误）保留 token，并自动查询一次最新订单，
     工具文案明确提示“不要重复下单”；
   - Redis 故障时普通下单退化为 `userId+chatId+购票参数` 的确定性哈希 token；`newOrder` 无法安全轮换，
     fail-closed 拒绝并提示稍后重试。

2. **按模型熔断与 fallback**
   - `ModelCircuitBreakerRegistry` 为每个模型 id 维护独立的三态熔断器（连续失败 3 次/冷却 30 秒/半开单探测）；
   - 请求模型优先，失败按 `ticket.ai.models` 配置顺序尝试其他可用模型；
   - 只有首包前、未执行任何工具、且异常属于超时/连接/429/5xx 等可重试类型时才切换；
     4xx 请求错误、内容策略拒绝不切换也不计熔断；流式输出开始后或工具已执行后不再切换；
   - 指标：`ticket.ai.circuit{model}`、`ticket.ai.model.fallback{from,to,result}`；`d_ai_trace.model` 记录最终实际模型。

3. **工具轮次预算**
   - 最多 `ticket.ai.tool-calling.max-rounds`（默认 5）轮工具调用；实现为
     `AiToolRoundAdvisor`（order = `ToolCallingAdvisor.DEFAULT_ORDER + 1`，位于工具循环内层）；
   - 达到上限后下一次模型调用的请求剥离全部工具定义，强制模型基于已有结果收尾；
   - `TracingToolCallingManager` 装饰默认工具管理器，保留工具执行与 Spring AI 的确认元数据策略；
     每轮模型/工具耗时、token 写 `d_operation_log`（logger=`AiRound`），不新增表、不迁移 `d_ai_trace`。

4. **写操作两步确认**
   - `createOrder` 使用 `@Tool(requiresConfirmation = true)`；模型发出调用时 Spring AI 暂停而不是执行；
   - 服务端先做只读预校验（购票人/票档/数量/节目/预估金额），生成 Redis 确认单：
     5 分钟 TTL、一次性消费（`GETDEL`）、绑定 userId/chatId/工具/参数指纹；
   - 流式聊天推送 `confirmation` SSE 事件，前端聊天流内展示确认卡片；
     `POST /agent/chat/confirmations/{id}/approve` 返回 SSE 续跑流：重建暂停前消息与工具调用，用
     `ToolCallDecisions` 执行被确认的工具，再让模型基于工具结果生成最终回答；
     `/reject` 只消费确认单并写取消消息；同步聊天接口遇写工具直接拒绝，不执行也不创建确认单；
   - 确认前后消息写入会话历史，确认单本身只在 Redis 短期保存。

5. **模型链路 PII 脱敏（fail-closed）**
   - 脱敏字段：手机号、18 位身份证号、邮箱、16~19 位银行卡号（Luhn 校验，避免把 22/23 位订单号误判）；
   - 占位符格式 `__PII_{TYPE}_{N}__`，同一值在同一上下文稳定映射；映射仅存请求内存或确认单 Redis；
   - 用户消息与历史发给模型前脱敏；工具参数执行前还原；工具结果回传模型前再次脱敏；
     同步回答与流式回答还原（流式支持占位符跨 chunk、以及流式过程中工具新增的占位符）；
   - 任一脱敏/还原异常都拒绝或终止本次模型调用，不把失败链路上的原文发给第三方。

## 后果与限制

- **收益**：跨轮/多实例下单重复风险收敛到 order service 的唯一 token 幂等；单模型故障可自动切换；
  工具循环可控；写操作有人工确认与可审计记录；发往第三方模型的 PII 显著收敛。
- **成本**：确认流程多一次 Redis 读写与一次确认请求；Redis 故障时 `newOrder` 不可用；
  确认单 5 分钟过期后需重新发起；流式回答开头可能因占位符前缀被延迟一个短后缀（通常 <20 字符）。
- **限制**：确认当前只覆盖 AI 助手的 `createOrder`，其他未来写工具通过同一 `requiresConfirmation` 元数据接入；
  流式 fallback 只在首包前且未执行工具时生效；PII 映射不持久化，跨会话不保证同一占位符。
