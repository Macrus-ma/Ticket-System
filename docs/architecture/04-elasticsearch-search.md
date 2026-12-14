# Elasticsearch 搜索设计

> 节目列表/搜索优先走 Elasticsearch（索引 `ticket_program`，名称可配置），ES 未启用或请求异常时回退 MySQL。
> 客户端由 Spring Boot 4.2.0 BOM 管理（**Elasticsearch Java Client 9.5.6**），实现索引同步与自动降级。

## 1. 技术选型

| 项 | 选择 | 说明 |
|---|---|---|
| 客户端 | `spring-boot-starter-elasticsearch` | 版本由 Boot 4.2 BOM 管理（`elasticsearch-client.version=9.5.6`） |
| 服务端 | `docker.elastic.co/elasticsearch/elasticsearch:9.4.9` | 服务端镜像 9.4.9，单节点、关闭安全认证（仅本地/内网）；客户端版本由 BOM 决定 |
| 连接配置 | `spring.elasticsearch.uris` | 环境变量 `ELASTICSEARCH_URIS`，默认 `http://localhost:9200` |
| 超时 | connection 2s / socket 3s | 故障时快速失败，保证列表接口能及时降级 |

> 如果 Docker Hub 拉取 ES 镜像失败，Compose 直接使用 Elastic 官方仓库镜像地址；
> 启动时确保 `docker.elastic.co` 可访问，或提前 `docker pull` 并 tag 成 compose 中的镜像名。

## 2. 索引设计

索引名默认 `ticket_program`（`ticket.program.es.index-name` 可改），单分片零副本（本地演示）。

| 字段 | 类型 | 说明 |
|---|---|---|
| id | long | 节目 ID |
| title / subtitle / venueName / description | text（`cjk` 分词） | 中文二元组切分，无需安装 IK 插件 |
| title | + keyword 子字段 `title.kw` | 精确匹配/聚合扩展用 |
| cityName | text（cjk）+ keyword 子字段 | 支持城市名搜索 |
| categoryId / areaId | long | 分类/城市过滤（term） |
| categoryName | keyword | 展示用 |
| showTime | date | 排序 |
| showTimeEpoch | long | AI 搜索“未开演”范围过滤 |
| minPrice / maxPrice | double | 价格排序 |
| status | integer | 1 在售 / 2 停售，搜索固定过滤 1 |

查询：`multi_match(title^4, subtitle^2, venueName^2, cityName, description)`，operator=AND；
分类/城市用 filter term；排序 `showTime asc` / `minPrice asc` / `maxPrice desc`；支持分页。

## 3. 索引同步

| 时机 | 行为 |
|---|---|
| 服务启动（ApplicationReadyEvent） | `ensureIndex()`：索引不存在则创建；`reindex-on-startup=true` 或索引文档数为 0 时全量重建（取 DB 全量节目）；ES 未就绪不影响启动 |
| 管理端新增节目 | 写库后同步索引该节目（在服务方法/事务内调用，失败仅记日志） |
| 管理端编辑节目 | 同上 |
| 管理端上下架 | 重新加载节目并更新索引（停售节目仍在索引中，由查询 status=1 过滤） |
| 手动重建 | `POST /api/program/admin/es/reindex`（ADMIN） |

> 索引同步与 MySQL 业务事务不在同一原子边界：写操作内同步调用 ES，事务回滚或索引失败都可能造成短时不一致；索引失败仅记录日志，不阻断主业务。下一次启动、管理端保存或手动 reindex 会修复。生产环境可改为 MQ/CDC（Canal/Debezium）异步同步。

## 4. 接口与降级

### 4.1 查询

```
GET /api/program/programs?cityId=&categoryId=&keyword=&page=&size=&sort=showTime|priceAsc|priceDesc
```

- ES 可用：走 ES 搜索，返回结构不变（`PageResult<ProgramDTO>`），前端无需改造；
- ES 未启用（`ticket.program.es.enabled=false`）或请求异常：自动降级 MySQL `LIKE` 查询并记录 warn 日志；
- AI 工具的内部搜索 `/internal/programs/search` 同样优先 ES，并额外过滤“在售 + 未开演”。

### 4.2 运维接口（ADMIN）

```
GET  /api/program/admin/es/status    # {enabled, available, indexName, documentCount}
POST /api/program/admin/es/reindex   # 全量重建，返回文档数
```

## 5. 验证

- 管理端接口（需 ADMIN）：`GET /api/program/admin/es/status`、`POST /api/program/admin/es/reindex`（经网关）。
- 自动化脚本：`docs/es-smoke-test.ps1`（索引状态与重建、中文关键词、城市/分类过滤、价格排序、分页、新增节目实时索引、上下架过滤、ES 文档数；历史脚本产物与结果不应当作当前版本验收）。
- 手工验证：停止 ES 后同一关键词查询应降级 MySQL 并返回正确结果（日志有 warn），恢复 ES 后无需重启 program-service；写入后同步失败的索引文档需通过管理端保存或 reindex 修复。
