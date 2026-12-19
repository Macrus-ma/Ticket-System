package com.ticket.agent.application;

import com.ticket.agent.interfaces.dto.KnowledgeDraftRequest;
import com.ticket.agent.interfaces.dto.KnowledgeIndexResponse;
import com.ticket.agent.interfaces.dto.KnowledgeStatusResponse;
import com.ticket.agent.interfaces.dto.KnowledgeVersionResponse;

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
