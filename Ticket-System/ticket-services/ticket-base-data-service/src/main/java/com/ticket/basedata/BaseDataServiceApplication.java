package com.ticket.basedata;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 基础数据服务启动类。
 * <p>
 * 扫描范围包含 com.ticket.common：全局异常、traceId 过滤器、MyBatis 插件以普通 @Configuration/@Component 提供，必须显式扫描。
 * 本服务不调用其他服务、无定时任务，因此不需要 @EnableFeignClients / @EnableScheduling。
 */
@SpringBootApplication(scanBasePackages = {"com.ticket.basedata", "com.ticket.common"})
@MapperScan("com.ticket.basedata.infrastructure.persistence.mapper")
public class BaseDataServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(BaseDataServiceApplication.class, args);
    }
}
