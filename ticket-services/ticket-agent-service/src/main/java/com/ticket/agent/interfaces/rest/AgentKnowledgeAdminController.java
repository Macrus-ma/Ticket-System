package com.ticket.agent.interfaces.rest;

import com.ticket.agent.application.KnowledgeAdminService;
import com.ticket.agent.interfaces.dto.KnowledgeDraftRequest;
import com.ticket.agent.interfaces.dto.KnowledgeIndexResponse;
import com.ticket.agent.interfaces.dto.KnowledgeStatusResponse;
import com.ticket.agent.interfaces.dto.KnowledgeVersionResponse;
import com.ticket.common.core.api.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 知识库管理接口（ADMIN）：版本列表/草稿/发布/回滚/重建索引。
 * 版本切换由各实例短轮询 active 版本自动生效，不需要重启服务。
 */
@Tag(name = "AI 助手-知识库管理", description = "知识库不可变版本、发布/回滚、ES/Redis 索引重建（需要 ADMIN 角色）")
@RestController
@RequestMapping("/agent/admin/knowledge")
@RequiredArgsConstructor
public class AgentKnowledgeAdminController {

    private final KnowledgeAdminService knowledgeAdminService;

    @Operation(summary = "[管理端] 知识库运行状态", description = "当前 active 版本、版本总数与 ES 配置")
    @GetMapping("/status")
    public Result<KnowledgeStatusResponse> status() {
        return Result.ok(knowledgeAdminService.status());
    }

    @Operation(summary = "[管理端] 知识库版本列表", description = "按版本号倒序返回全部版本与 active 标记")
    @GetMapping("/versions")
    public Result<List<KnowledgeVersionResponse>> listVersions() {
        return Result.ok(knowledgeAdminService.listVersions());
    }

    @Operation(summary = "[管理端] 创建知识库草稿",
            description = "documents 为空时从 classpath 默认知识库导入初版，否则上传文档内容并按标题/水平线切分片段")
    @PostMapping("/versions")
    public Result<KnowledgeVersionResponse> createDraft(
            @Valid @RequestBody(required = false) KnowledgeDraftRequest request) {
        return Result.ok(knowledgeAdminService.createDraft(request));
    }

    @Operation(summary = "[管理端] 发布知识库版本",
            description = "计算向量并写入 ES/Redis 索引后，事务内原子切换 active 版本；失败时返回降级警告")
    @PostMapping("/versions/{versionId}/publish")
    public Result<KnowledgeIndexResponse> publish(@PathVariable("versionId") Long versionId) {
        return Result.ok(knowledgeAdminService.publish(versionId));
    }

    @Operation(summary = "[管理端] 回滚知识库版本",
            description = "复用已持久化向量与已存在 ES 索引，切回历史版本并刷新 Redis 快照")
    @PostMapping("/versions/{versionId}/rollback")
    public Result<KnowledgeIndexResponse> rollback(@PathVariable("versionId") Long versionId) {
        return Result.ok(knowledgeAdminService.rollback(versionId));
    }

    @Operation(summary = "[管理端] 重建知识库索引",
            description = "按重建请求重新写入 ES 索引与 Redis 快照；reembed=true 时重新调用 embedding，否则复用 MySQL 已存向量")
    @PostMapping("/versions/{versionId}/reindex")
    public Result<KnowledgeIndexResponse> reindex(@PathVariable("versionId") Long versionId,
                                                   @RequestParam(value = "reembed", defaultValue = "false")
                                                   boolean reembed) {
        return Result.ok(knowledgeAdminService.reindex(versionId, reembed));
    }
}
