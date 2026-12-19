package com.ticket.notification.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.notification.infrastructure.persistence.po.NotificationAuditPO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface NotificationAuditMapper extends BaseMapper<NotificationAuditPO> {
}
