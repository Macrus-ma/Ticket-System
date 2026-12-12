# Ticket-System

**演出票务后端 + AI Agent。409 笔并发下单实测零超卖，附可复现的故障演练与 35 题 RAG 评测基线。**

[快速开始](Ticket-System/README.md#快速开始) · [压测实测](Ticket-System/docs/performance.md) · [故障演练](Ticket-System/docs/chaos.md) · [AI 评测基线](Ticket-System/docs/ai-eval.md) · [CI 检查](https://github.com/Macrus-ma/Ticket-System/actions/workflows/ci.yml)

## 架构概览

```mermaid
flowchart LR
    UI["Vue 3 前端"] --> Gateway["统一网关"]

    Gateway --> Order["订单服务"]
    Gateway --> Pay["支付服务"]
    Order -->|"预占与回补"| Program["节目与场次库存"]
    Program --> MySQL[("MySQL")]
    Order --> MySQL
    Program --> Redis[("Redis 缓存")]
    Order -->|"发件箱投递"| Kafka[("Kafka")]
    Kafka -->|"异步建单"| Order
    Pay -->|"支付与退款回写"| Order

    Gateway --> Agent["AI Agent"]
    Agent -->|"查票"| Program
    Agent -->|"购票与查单"| Order
    Agent -->|"规则检索"| RAG["RAG 知识库"]
    Agent -->|"日志与指标"| MCP["MCP 工具"]
```

项目源码、部署命令和完整设计位于 [Ticket-System/](Ticket-System/README.md)。
