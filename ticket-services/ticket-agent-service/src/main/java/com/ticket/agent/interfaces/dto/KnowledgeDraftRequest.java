package com.ticket.agent.interfaces.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 创建知识库草稿请求。documents 为空时从 classpath 导入当前默认知识库作为初版，
 * 否则按上传文档内容切分片段。
 */
public record KnowledgeDraftRequest(
        @Size(max = 500, message = "版本说明不能超过 500 字")
        String description,
        @Valid
        @Size(max = 100, message = "单次上传文档不能超过 100 篇")
        List<DocumentUpload> documents
) {

    public record DocumentUpload(
            @NotBlank(message = "文档标识不能为空")
            @Size(max = 128, message = "文档标识不能超过 128 字")
            String docKey,
            @Size(max = 200, message = "文档标题不能超过 200 字")
            String title,
            @NotBlank(message = "文档内容不能为空")
            @Size(max = 200000, message = "单篇文档不能超过 20 万字")
            String content
    ) {
    }
}
