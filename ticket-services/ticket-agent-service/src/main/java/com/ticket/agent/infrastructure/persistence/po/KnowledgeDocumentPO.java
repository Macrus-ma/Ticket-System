package com.ticket.agent.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

/**
 * 知识库文档表映射。doc_key 是文档在版本内的业务键（如文件名或上传标识）。
 */
@Getter
@Setter
@TableName("d_knowledge_document")
public class KnowledgeDocumentPO extends BasePO {

    private Long versionId;

    private String docKey;

    private String title;

    private String content;
}
