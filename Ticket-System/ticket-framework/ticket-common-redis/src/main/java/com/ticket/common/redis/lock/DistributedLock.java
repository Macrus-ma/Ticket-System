package com.ticket.common.redis.lock;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明式分布式锁。key 支持 SpEL，例如 {@code @DistributedLock(key = "'order:create:' + #userId")}。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface DistributedLock {

    /** 锁 key，支持 SpEL */
    String key();

    /** 锁租约，默认 10 秒，防止进程崩溃后死锁 */
    long leaseMillis() default 10_000;

    /** 等待锁的最长时间，默认 3 秒；超时抛业务异常 */
    long waitMillis() default 3_000;
}
