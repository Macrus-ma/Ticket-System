package com.ticket.customize;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 定制化/规则服务：管理网关限流规则（普通规则 + 时段规则），写库后同步到 Redis 供网关动态读取。
 * 与业务服务隔离成独立服务，规则变更不需要重启网关。
 */
@SpringBootApplication(scanBasePackages = {"com.ticket.customize", "com.ticket.common"})
@MapperScan("com.ticket.customize.infrastructure.persistence.mapper")
public class CustomizeServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(CustomizeServiceApplication.class, args);
    }
}
