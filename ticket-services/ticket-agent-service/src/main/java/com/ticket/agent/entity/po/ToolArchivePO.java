package com.ticket.agent.entity.po;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** 工具结果长期归档表；原始未脱敏内容为 AES-GCM 密文。 */
@Getter
@Setter
@TableName("d_agent_tool_archive")
public class ToolArchivePO extends BasePO {

    private String handle;

    private Long userId;

    private String chatId;

    private String traceId;

    private String assistantType;

    private String toolName;

    private String status;

    private String summary;

    private String maskedPayload;

    private String encryptedRawPayload;

    private LocalDateTime expiresAt;
}
