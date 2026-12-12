package com.ticket.common.redis.lock;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.exception.BusinessException;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * {@link DistributedLock} 切面：本地锁（L1）→ Redis 分布式锁（L2）两级加锁。
 * <p>
 * 锁 key 支持 SpEL，例如：
 * <pre>{@code @DistributedLock(key = "'order:create:' + #command.userId() + ':' + #command.programId()")}</pre>
 * 本地锁只在本 JVM 内互斥，先拿到本地锁再去抢 Redis，减少 Redis 的无效竞争；
 * 释放顺序与加锁相反，且 Redis 解锁必须校验持有者 token（在 {@link RedisLock#unlock} 内用 Lua 完成）。
 */
@Aspect
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 100)
public class DistributedLockAspect {

    private final RedisLock redisLock;
    private final LocalLockRegistry localLockRegistry;
    private final ExpressionParser parser = new SpelExpressionParser();
    private final DefaultParameterNameDiscoverer parameterNameDiscoverer = new DefaultParameterNameDiscoverer();

    public DistributedLockAspect(RedisLock redisLock, LocalLockRegistry localLockRegistry) {
        this.redisLock = redisLock;
        this.localLockRegistry = localLockRegistry;
    }

    @Around("@annotation(lock)")
    public Object around(ProceedingJoinPoint joinPoint, DistributedLock lock) throws Throwable {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        EvaluationContext context = new MethodBasedEvaluationContext(
                joinPoint.getTarget(), method, joinPoint.getArgs(), parameterNameDiscoverer);
        String expressionValue = parser.parseExpression(lock.key()).getValue(context, String.class);
        String key = CommonConstants.REDIS_KEY_PREFIX + "lock:" + expressionValue;

        ReentrantLock localLock = localLockRegistry.of(key);
        boolean localAcquired;
        try {
            // 本地锁只等一半时间，把剩余时间留给 Redis 锁，避免同一请求两段都等满
            localAcquired = localLock.tryLock(Math.max(lock.waitMillis() / 2, 1), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ResultCode.REPEAT_SUBMIT, "操作正在处理中，请勿重复提交");
        }
        if (!localAcquired) {
            throw new BusinessException(ResultCode.REPEAT_SUBMIT, "操作正在处理中，请勿重复提交");
        }
        Optional<String> token = Optional.empty();
        try {
            token = redisLock.tryLock(key, Duration.ofMillis(lock.leaseMillis()),
                    Duration.ofMillis(Math.max(lock.waitMillis() / 2, 1)));
            if (token.isEmpty()) {
                throw new BusinessException(ResultCode.REPEAT_SUBMIT, "操作正在处理中，请勿重复提交");
            }
            return joinPoint.proceed();
        } finally {
            token.ifPresent(held -> redisLock.unlock(key, held));
            localLock.unlock();
        }
    }
}
