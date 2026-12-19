package com.ticket.agent.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.agent.infrastructure.persistence.po.KnowledgeVersionPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface KnowledgeVersionMapper extends BaseMapper<KnowledgeVersionPO> {

    /** 聚合取号无法用 BaseMapper 的 Wrapper 表达，单独手写；版本号上另有唯一索引兜底并发 */
    @Select("SELECT COALESCE(MAX(version_no), 0) + 1 FROM d_knowledge_version WHERE deleted = 0")
    Integer nextVersionNo();
}
