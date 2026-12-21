package com.ticket.common.mybatis.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.BlockAttackInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 统一配置。
 * <ul>
 *     <li>分页插件：限制单页最大 100 条，防止全表扫描；</li>
 *     <li>乐观锁插件：库存、订单状态更新使用 version 字段；</li>
 *     <li>攻击防护插件：阻止无 where 条件的 update/delete。</li>
 * </ul>
 */
@Configuration
public class MybatisPlusConfig {

    /** 实体主键为空时由 MyBatis-Plus 统一回调项目雪花算法发号。 */
    @Bean
    public IdentifierGenerator identifierGenerator() {
        return entity -> SnowflakeIdGenerator.getInstance().nextId();
    }

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        PaginationInnerInterceptor pagination = new PaginationInnerInterceptor(DbType.MYSQL);
        pagination.setMaxLimit(100L);
        pagination.setOverflow(false);
        interceptor.addInnerInterceptor(pagination);
        interceptor.addInnerInterceptor(new OptimisticLockerInnerInterceptor());
        interceptor.addInnerInterceptor(new BlockAttackInnerInterceptor());
        return interceptor;
    }
}
