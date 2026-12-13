package com.ticket.user.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.user.infrastructure.persistence.po.UserPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 用户表 Mapper。显式 @Mapper 而不是全局 @MapperScan 兜底，避免多服务共用包名时误扫。
 */
@Mapper
public interface UserMapper extends BaseMapper<UserPO> {

    @Select("SELECT id, mobile, password, nick_name, avatar, email, role, status FROM d_user WHERE id = #{id} AND deleted = 0 FOR UPDATE")
    UserPO lockById(@Param("id") Long id);
}
