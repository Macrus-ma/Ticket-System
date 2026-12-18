# RAG 离线评测基线

> 状态：**2026-12-18 实跑**。本页所有数字由 `RagBaselineEvalTest` 产出，可用第 3 节命令重复执行；
> 机器可读结果写在 `ticket-services/ticket-agent-service/target/rag-eval-baseline.json`。

## 1. 为什么要有这一页

README 曾经直接写着「Recall@3=1.0 / MRR≈0.986」，但仓库里没有任何能产生这组数字的东西：
既不能复现，也不能在改坏检索之后发现退化。这类"只存在于文档里的指标"在被追问时是有害的。

现在的做法：把「评测集 → 混合检索 → 指标」固化成一个**不启动 Spring、不连数据库/Redis/模型接口**的单元测试，
数据、代码、命令、输出全部在仓库内。

## 2. 结论（本地哈希 embedding 基线）

| 指标 | k=1 | k=3 | k=5 |
|---|---|---|---|
| Recall@k | **0.9268** | **0.9837** | **1.0000** |
| MRR | 0.9878 | 0.9878 | 0.9878 |
| HitRate@k | 0.9756 | 1.0000 | 1.0000 |
| 未完全召回题数 | 4 | 1 | 0 |

- 评测集：41 题（`src/main/resources/eval/rag-qa.jsonl`），本次同步了按票退票、同价改签、转赠限制与实名核销规则
- 知识库：2 篇规则文档切成 **13 个片段**（`src/main/resources/knowledge/`）
- 解读：top-5 已把全部标注证据项召回；top-1 有 4 题没满分，top-3 有 1 题没满分，是**排序/片段切分**问题
  （证据词落在第 2、3 个片段），不是"知识没被检索到"。明细见第 5 节。

## 3. 复现命令

```powershell
Set-Location <仓库根>
.\tools\use-java21.ps1                       # 从 TICKET_JAVA_HOME 或 JAVA_HOME 选择 JDK 21
$env:MAVEN_OPTS = '-Dmaven.repo.local=E:\maven-user-home\repository'   # 本机离线仓库
mvn -o -B -pl ticket-services/ticket-agent-service -am test `
    "-Dtest=RagBaselineEvalTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

产物：

1. 控制台输出一张 Markdown 表（本页第 2 节即其内容）与 k=1 的失败明细；
2. `ticket-services/ticket-agent-service/target/rag-eval-baseline.json`（机器可读）。

跑通时 surefire 报告在 `target/surefire-reports/`，可用于核对本次数字。

## 4. 口径与指标定义

| 指标 | 定义 | 用途 |
|---|---|---|
| Recall@k | top-k 内出现的期望项 / 期望项总数（按题平均） | 衡量召回是否「全」 |
| MRR | 第一条期望项出现名次的倒数（按题平均） | 衡量正确片段排得「前不前」 |
| HitRate@k | 至少命中一个期望项的题占比 | 衡量「完全检索不到」的比例 |

- **期望项**：每题人工标注的 `expectedKeywords`（证据词）**加上** `sourceHint`（应命中的来源文件），
  两者都算，全部命中才算该题 recall=1。只关键词命中但来源跑偏的题会被判为未满分。
- **检索链路**：关键词 BM25 召回 + 向量余弦召回 → RRF 融合（k=60）→
  「查询词覆盖率 0.55 / 标题命中 0.25 / 向量相似度 0.20」加权重排。
- **embedding**：`LocalHashEmbeddingModel`，512 维，字符 bigram + 英文单词哈希到固定维度后 L2 归一化。
  它是**确定性、零依赖**的，但**没有语义泛化能力**：同义改写、跨领域近义表达都召不回
  （同义扩展只覆盖知识库里预置的票务词表）。

## 5. 未满分的题（诚实记录）

| 问题 | 期望证据词 | 实际 top-3 召回（首条即 top-1） |
|---|---|---|
| 订单超过多久没有支付会被自动关闭 | 10 分钟、自动关闭 | 支付与出票（ticketing-rules.md）、购票流程、退款到账时间 |
| 入场时需要携带什么证件 | 证件原件、与订单一致 | 实名核销与入场（ticketing-rules.md）、电子票转赠、儿童与学生票 |
| 使用纸质票的演出要去哪里换票 | 换取纸质票、指定地点 | 演出取消或延期（refund-rules.md）、支付与出票、退票时间与手续费 |
| 已经开具发票的订单还能不能退票 | 冲红、退票 | 退票时间与手续费（refund-rules.md）、支付与出票、电子票转赠 |

这 4 题在 k=1 未满分；其中「入场时需要携带什么证件」在 k=3 仍未进入 top-3，其余 3 题在 k=3 已召回。
共同原因：知识库按标题/水平线切块后规则片段变多，这些问题的正确片段排在第 2 或第 3 位，被「同类主题但不同条目」挤到前面。
若要继续优化，方向是标题权重/覆盖率权重的调参或调整片段切分粒度，而不是换 embedding（hash 向量对这类近义区分帮助有限）。

## 6. 能说明什么、不能说明什么

**能说明**：

- 同一套题、同一套检索参数下，改动知识库文本、切分方式、RRF/重排参数后重跑，指标变化是可比的；
- 测试内置下限断言，改坏直接失败（见第 7 节），防止"悄悄退化"。

**不能说明**：

- **不能当作"RAG 效果好"的证据**：只有 13 个片段、41 道自拟题，且 embedding 无语义能力；
- 真实用户问法远比评测集发散，生产接真实 embedding（`ticket.ai.embedding.provider=openai`）后
  指标会显著不同，届时需要用同一命令重跑并更新本页，而不是沿用这里的数字。

## 7. 测试内置的回归下限

`RagBaselineEvalTest` 断言（留了余量，目的只拦回归，不追求高值）：

| 断言 | 下限 | 当前实测 |
|---|---|---|
| Recall@3 | ≥ 0.85 | 0.9837 |
| Recall@5 | ≥ 0.95 | 1.0000 |
| HitRate@3 | ≥ 0.95 | 1.0000 |
| MRR | ≥ 0.80 | 0.9878 |

## 独立评测（2026-12-12 首跑）

独立评测集含 5 道未参与基线调参的口语规则题（`src/test/resources/eval/rag-holdout.jsonl`）、3 道知识库无答案题
（`src/main/resources/eval/rag-no-answer.txt`），以及 `TicketToolEvalTest` 的三项结构化工具测试：
同名票档不同场次、依赖不可用、同一轮对话内重复下单复用幂等键。
本地哈希向量的独立题集 Recall@3 为 **1.0000**，引用命中 **5/5**。无答案题 **3/3 仍召回片段**，
这反映检索存在无关召回，尚未评估真实模型的拒答率。三项工具测试均通过。

## 真实 embedding 基线（text-embedding-v3）

本地哈希向量没有语义泛化能力，只适合做「用词重合」的基线。接真实 embedding 后，用同一套题、同一套检索参数重跑，
指标变化才可比：

```powershell
# 前置：设置 OpenAI 兼容 embedding 端点（如阿里百炼 text-embedding-v3）
$env:TICKET_AI_EMBEDDING_API_KEY = '<key>'
$env:TICKET_AI_EMBEDDING_BASE_URL = '<base-url>'      # 不设置用默认 OpenAI 端点
# $env:TICKET_AI_EMBEDDING_MODEL = 'text-embedding-v3'  # 默认已是 text-embedding-v3

mvn -o -B -pl ticket-services/ticket-agent-service -am test `
    "-Dtest=RagEmbeddingEvalTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

未设置 Key 时该用例自动跳过（JUnit assumption），不破坏离线 CI。结果写到
`target/rag-eval-openai.json`，与本地哈希基线的 `target/rag-eval-baseline.json` 同口径对比。

> 注意：`TICKET_AI_EMBEDDING_*` 是评测专用变量。服务运行时的 embedding 由 `ticket.ai.embedding.*` 读取
> `EMBEDDING_PROVIDER`（默认 `local`）、`EMBEDDING_DIMENSIONS`、`EMBEDDING_BASE_URL`、`EMBEDDING_API_KEY`、
> `EMBEDDING_MODEL`，两组变量互不影响。

## 拒答率 / 幻觉率

规则助手提示词约定「片段没有覆盖的内容必须明确说明规则库未收录」，据此把一次回答做确定性三分类
（`AnswerQualityClassifier`，纯函数、可单测）：

| 分类 | 判定 | 计入 |
|---|---|---|
| 拒答 | 回答含「规则库未收录 / 无法回答 / 未找到」等字样，或为空 | 无答案题的正确拒答 |
| 有据 | 命中任一标注证据词 | 可答题的正确回答 |
| 幻觉 | 既不拒答也不命中证据词，属于无据发挥 | 可答题的幻觉 |

两个主指标：

| 指标 | 定义 | 目标 |
|---|---|---|
| 拒答率 | 无答案题中被正确拒答的比例 | 越高越好（→ 1） |
| 幻觉率 | 可答题中无据发挥的比例 | 越低越好（→ 0） |

评测入口 `AnswerQualityEvaluator`（`POST /agent/admin/rag/answer-quality`，ADMIN 角色）：无模型时回答走
降级原文，得到**检索层贡献**；配置模型后用同一 RULE 系统提示词真实调用模型，得到端到端数值。

**离线基线（检索层，无模型）**：拒答率 **0/3 = 0.0**、幻觉率 **0/41 = 0.0**。
解读：离线原文天然带证据词，所以可答题幻觉为 0；但 3 道无答案题都召回了无关片段，降级原文无法区分「无答案」，
拒答率为 0——这量化了上文「无关召回」的问题。真实模型的拒答率应显著更高（提示词要求其说明未收录），
需配模型后跑 admin 端点确认。

## 8. 变更记录

- **2026-12-09**：首次实跑并落盘。原 README 中的 `Recall@3=1.0 / MRR≈0.986` 被证实（MRR 精确值 0.9857），
  同时补上 k=1 口径（0.9143）与失败明细；README 改为指向本页。
- **2026-12-12**：接真实 embedding 评测（`RagEmbeddingEvalTest`，Key 门控）与拒答率/幻觉率三分类评测
  （`AnswerQualityClassifier` + `AnswerQualityEvaluator` + admin 端点），离线基线拒答率 0.0 / 幻觉率 0.0。
- **2026-12-14**：同步当前测试集：`TicketToolEvalTest` 已含同轮重复下单复用幂等键用例（现为三项），
  补充 `TICKET_AI_EMBEDDING_*` 与运行时 `EMBEDDING_*` 的区分；合并重复的变更记录。
- **2026-12-18**：同步票务闭环规则：按票退票（不再整单退票）、同价改签（同节目/同票档名/同价格、每票一次）、
  当前不支持自助转赠、实名核销窗口与信息核验；评测集 35→41 题，知识库 11→13 个片段。
  本地哈希基线更新为 Recall@3=0.9837 / MRR=0.9878（k=1 Recall=0.9268），独立题集 Recall@3=1.0000。
