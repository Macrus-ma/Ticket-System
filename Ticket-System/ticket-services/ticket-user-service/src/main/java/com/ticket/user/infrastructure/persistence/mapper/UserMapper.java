package com.ticket.user.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.user.infrastructure.persistence.po.UserPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户表 Mapper。显式 @Mapper 而不是全局 @MapperScan 兜底，避免多服务共用包名时误扫。
 */
@Mapper
public interface UserMapper extends BaseMapper<UserPO> {
}
