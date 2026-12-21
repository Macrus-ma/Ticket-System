# 服务重构测试与验收

## 后端

使用 JDK 21、Maven 和 Python 3.9+，在仓库根目录运行。建议从干净的构建目录开始，避免读取过期的 XML 报告。

```sh
mvn -B -ntp -Pcoverage verify
python tools/ci/check_coverage.py
```

Maven 生成各模块的 JaCoCo 报告，Python 脚本执行门槛检查。[固定清单](../tools/ci/coverage-classes.txt)中的每个类都要求行覆盖率至少 90%，分支覆盖率至少 80%。没有分支的类只检查行覆盖率。缺失覆盖率数据或 Surefire 报告中出现跳过项会导致检查失败。使用 `python tools/ci/check_coverage.py --base 51db16a` 可同时检查从本轮基线到 HEAD 新增或修改的 service/impl、rule 和 job 下的类。其他改动可按业务范围加入固定清单。

默认执行离线 AI 回归。真实模型和外部服务测试使用独立分组，环境要求与命令见 [AI 评测](ai-eval.md)。真实 ONNX 测试执行后用 `python tools/ci/check_suites.py reranker` 核对。

## Docker 集成测试

启动 Docker 后执行以下命令。第二步核对九个必测套件的报告，缺失、零用例、跳过、失败或出错均不通过。

```sh
mvn -B -ntp -Pintegration verify
python tools/ci/check_suites.py integration
```

如需专门验证批量库存并发路径，在服务打包后运行以下命令。

```sh
mvn -B -ntp -Pintegration -pl ticket-integration -am verify "-Dit.test=ConcurrencyIT" "-Dticket.test.stockBatchEnabled=true"
```

## 前端与浏览器购票

在 frontend 目录用 Node.js 22 安装开发依赖、运行测试并准备 Chromium。

```sh
npm ci
npm test
npm run test:component
npm run build
npx playwright install chromium --only-shell
```

回到仓库根目录后执行以下命令。保留本地 5173 端口供 Vite 使用。第一步为隔离环境准备当前版本的服务包。

```sh
mvn -B -ntp -DskipTests package
mvn -B -ntp -Pintegration -pl ticket-integration -am verify "-Dit.test=BrowserPurchaseIT"
python tools/ci/check_suites.py browser
```

BrowserPurchaseIT 启动隔离后端和真实网关，准备临时账号并调用 Playwright。浏览器完成登录、选票、下单、模拟渠道支付并等待异步出票，进入票夹核对结果。Java 测试再检查数据库中的购票人证件保护、交易、出票和库存状态。模拟支付渠道不涉及真实扣款。

## 本轮本地验收记录

| 检查 | 结果 |
| --- | --- |
| JDK 21 全量构建 | coverage 与 integration 同时开启，476 个单元测试和 12 个必测集成用例通过 |
| 补测后的后端单元测试 | 按各模块最后一次执行汇总 490 个通过，零跳过。用户和 Agent 模块分别复跑 15 和 210 个 |
| 前端 | 10 个 Node 测试和 11 个 Vue 组件测试通过，生产构建成功 |
| 浏览器 | 开启批量扣减后，真实网关购票和库存并发各 1 个通过 |
| ONNX | 在提交 60f8ddb 的独立副本运行真实重排模型，1 个通过 |
| 未覆盖范围 | 6 个专项压测按开关跳过。外部对话、向量模型、ES 及盲测未执行 |

### 逐类覆盖率

分子为已覆盖数，分母为总数。以下数据来自本轮各模块的 JaCoCo 报告。

| 类 | 行 | 分支 |
| --- | --- | --- |
| `ChatSyncServiceImpl` | 151/153 (98.69%) | 48/52 (92.31%) |
| `ChatConfirmationServiceImpl` | 175/184 (95.11%) | 38/44 (86.36%) |
| `ChatStreamServiceImpl` | 349/378 (92.33%) | 83/98 (84.69%) |
| `ChatAnswerFinalizer` | 61/61 (100.00%) | 38/41 (92.68%) |
| `ChatConfirmationSupport` | 108/109 (99.08%) | 73/78 (93.59%) |
| `ChatContextPreparer` | 111/112 (99.11%) | 70/76 (92.11%) |
| `AgentChatController` | 14/14 (100.00%) | 无分支 |
| `ProgramInternalController` | 12/12 (100.00%) | 无分支 |
| `StockDeductOutcome` | 4/4 (100.00%) | 2/2 (100.00%) |
| `StockBatchDeductionServiceImpl` | 99/99 (100.00%) | 40/40 (100.00%) |
| `TicketStockServiceImpl` | 15/15 (100.00%) | 6/6 (100.00%) |
| `StockDbService` | 112/112 (100.00%) | 54/54 (100.00%) |
| `StockServiceImpl` | 20/21 (95.24%) | 12/12 (100.00%) |
| `TicketStockTransaction` | 89/89 (100.00%) | 63/64 (98.44%) |
| `StockInventory` | 41/41 (100.00%) | 38/38 (100.00%) |
| `StockDeductBatcher` | 99/105 (94.29%) | 33/38 (86.84%) |
| `TicketChangeRepository` | 1/1 (100.00%) | 无分支 |
| `TicketController` | 68/71 (95.77%) | 25/28 (89.29%) |
| `InternalTicketController` | 45/49 (91.84%) | 22/22 (100.00%) |
| `TicketChangeRetryJob` | 12/12 (100.00%) | 无分支 |
| `TicketCodeGenerator` | 13/13 (100.00%) | 4/4 (100.00%) |
| `TicketChangeServiceImpl` | 222/235 (94.47%) | 88/100 (88.00%) |
| `TicketChangePaymentServiceImpl` | 51/51 (100.00%) | 26/28 (92.86%) |
| `TicketChangeRefundServiceImpl` | 123/123 (100.00%) | 58/62 (93.55%) |
| `TicketChangeStockRequests` | 10/10 (100.00%) | 2/2 (100.00%) |
| `TicketChangeRetryPolicy` | 3/3 (100.00%) | 2/2 (100.00%) |
| `TicketChangeRemoteCall` | 6/6 (100.00%) | 2/2 (100.00%) |
| `TicketChangeQueryServiceImpl` | 33/33 (100.00%) | 21/22 (95.45%) |
| `RedisLoginSessionRepository` | 28/28 (100.00%) | 2/2 (100.00%) |
| `TicketUserServiceImpl` | 22/22 (100.00%) | 6/6 (100.00%) |
| `UserAuthServiceImpl` | 114/119 (95.80%) | 71/78 (91.03%) |
