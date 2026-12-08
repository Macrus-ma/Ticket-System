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

/**
 * {@link DistributedLock} 切面。锁 key 支持 SpEL，例如：
 * <pre>{@code @DistributedLock(key = "'order:cancel:' + #orderNumber")}</pre>
 */
@Aspect
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 100)
public class DistributedLockAspect {

    private final RedisLock redisLock;
    private final ExpressionParser parser = new SpelExpressionParser();
    private final DefaultParameterNameDiscoverer parameterNameDiscoverer = new DefaultParameterNameDiscoverer();

    public DistributedLockAspect(RedisLock redisLock) {
        this.redisLock = redisLock;
    }

    @Around("@annotation(lock)")
    public Object around(ProceedingJoinPoint joinPoint, DistributedLock lock) throws Throwable {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        EvaluationContext context = new MethodBasedEvaluationContext(
                joinPoint.getTarget(), method, joinPoint.getArgs(), parameterNameDiscoverer);
        String expressionValue = parser.parseExpression(lock.key()).getValue(context, String.class);
        String key = CommonConstants.REDIS_KEY_PREFIX + "lock:" + expressionValue;

        String token = redisLock.tryLock(key, Duration.ofMillis(lock.leaseMillis()), Duration.ofMillis(lock.waitMillis()));
        if (token == null) {
            throw new BusinessException(ResultCode.REPEAT_SUBMIT, "操作正在处理中，请勿重复提交");
        }
        try {
            return joinPoint.proceed();
        } finally {
            redisLock.unlock(key, token);
        }
    }
}
