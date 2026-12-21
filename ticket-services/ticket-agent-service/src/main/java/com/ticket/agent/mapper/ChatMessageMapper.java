package com.ticket.agent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.agent.entity.po.ChatMessagePO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 会话消息 Mapper，查询条件都由 BaseMapper 的 Wrapper 表达。
 */
@Mapper
public interface ChatMessageMapper extends BaseMapper<ChatMessagePO> {
}
