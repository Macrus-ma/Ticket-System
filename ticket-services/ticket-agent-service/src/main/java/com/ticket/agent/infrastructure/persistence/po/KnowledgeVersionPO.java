package com.ticket.agent.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 知识库版本表映射。status 存 DRAFT/ACTIVE/RETIRED，ACTIVE 全局唯一由事务保证。
 */
@Getter
@Setter
@TableName("d_knowledge_version")
public class KnowledgeVersionPO extends BasePO {

    private Integer versionNo;

    private String status;

    private String description;

    private Integer chunkCount;

    private String embeddingProvider;

    private String embeddingModel;

    private Integer embeddingDimensions;

    private Long createdBy;

    private LocalDateTime publishedAt;
}
