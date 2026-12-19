package com.ticket.user;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 用户服务启动类。
 * <p>
 * 扫描范围包含 com.ticket.common：公共组件（全局异常、traceId 过滤器、MyBatis 插件、JWT、BCrypt）以普通 @Configuration/@Component
 * 形式提供，必须显式扫描，否则安全与 MyBatis 相关 Bean 不会注册。
 * <p>
 * 本服务同时承担原基础数据（地区、渠道配置）能力，因此同时扫描 com.ticket.basedata。
 * 本服务不调用其他服务，因此不需要 @EnableFeignClients；也没有定时任务，不需要 @EnableScheduling。
 */
@SpringBootApplication(scanBasePackages = {"com.ticket.user", "com.ticket.basedata", "com.ticket.common"})
@MapperScan({"com.ticket.user.infrastructure.persistence.mapper", "com.ticket.basedata.infrastructure.persistence.mapper"})
public class UserServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(UserServiceApplication.class, args);
    }
}
