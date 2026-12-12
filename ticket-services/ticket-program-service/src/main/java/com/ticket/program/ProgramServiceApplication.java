package com.ticket.program;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 节目服务启动类。
 * 扫描 com.ticket.common 以复用框架的异常处理、traceId、MyBatis-Plus 配置与 Redis 脚本执行器；
 * @EnableScheduling 用于每天 03:00 的库存对账任务。
 */
@SpringBootApplication(scanBasePackages = {"com.ticket.program", "com.ticket.common"})
@MapperScan("com.ticket.program.infrastructure.persistence.mapper")
@EnableScheduling
public class ProgramServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(ProgramServiceApplication.class, args);
    }
}
