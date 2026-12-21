package com.ticket.agent.service;

import com.ticket.agent.dto.KnowledgeDraftRequest;
import com.ticket.agent.vo.KnowledgeIndexResponse;
import com.ticket.agent.vo.KnowledgeStatusResponse;
import com.ticket.agent.vo.KnowledgeVersionResponse;

import java.util.List;

/**
 * 知识库管理用例：不可变版本、发布/回滚、索引重建。全部要求 ADMIN 角色。
 */
public interface KnowledgeAdminService {

    List<KnowledgeVersionResponse> listVersions();

    KnowledgeStatusResponse status();

    KnowledgeVersionResponse createDraft(KnowledgeDraftRequest request);

    KnowledgeIndexResponse publish(Long versionId);

    KnowledgeIndexResponse rollback(Long versionId);

    KnowledgeIndexResponse reindex(Long versionId, boolean reembed);
}
