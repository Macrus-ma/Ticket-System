package com.ticket.agent.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

/**
 * 知识片段表映射。embedding 以逗号分隔浮点数存 LONGTEXT，与版本元数据一起支持回滚复用。
 */
@Getter
@Setter
@TableName("d_knowledge_chunk")
public class KnowledgeChunkPO extends BasePO {

    private Long versionId;

    private Long documentId;

    private Integer chunkIndex;

    private String title;

    private String content;

    private String keywords;

    private String source;

    private String contentHash;

    private String embedding;
}
