package com.ticket.program.domain.service;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 库存领域规则：单次购票数量限制、余票 hash 的存活时间。
 * 纯 Java 实现（不依赖 Spring），便于单元测试；事务与缓存编排放在应用层。
 */
public class StockDomainService {

    /** 单笔订单最多 6 张：业务限购，同时限制单次扣减对库存 hash 的冲击 */
    public static final int MAX_QUANTITY_PER_ORDER = 6;

    /** 余票 hash 至少保留 1 小时：临近开演或已过期节目仍要能完成退款回补 */
    private static final Duration MIN_STOCK_TTL = Duration.ofHours(1);

    /** 最长 30 天：防止异常开演时间导致 key 永不过期、长期占用内存 */
    private static final Duration MAX_STOCK_TTL = Duration.ofDays(30);

    public void validateDeduct(Long programId, Long categoryId, Integer quantity, String orderNumber) {
        if (programId == null || categoryId == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "节目ID和票档ID不能为空");
        }
        validateQuantity(quantity);
        validateOrderNumber(orderNumber);
    }

    public void validateRelease(Long programId, Long categoryId, Integer quantity, String orderNumber) {
        validateDeduct(programId, categoryId, quantity, orderNumber);
    }

    /**
     * 余票 hash 的 TTL：到开演时间为止，并夹在 [1 小时, 30 天] 之间。
     */
    public Duration stockTtl(LocalDateTime showTime) {
        if (showTime == null) {
            return MIN_STOCK_TTL;
        }
        Duration ttl = Duration.between(LocalDateTime.now(), showTime);
        if (ttl.compareTo(MIN_STOCK_TTL) < 0) {
            return MIN_STOCK_TTL;
        }
        if (ttl.compareTo(MAX_STOCK_TTL) > 0) {
            return MAX_STOCK_TTL;
        }
        return ttl;
    }

    public BigDecimal totalAmount(BigDecimal unitPrice, int quantity) {
        return unitPrice.multiply(BigDecimal.valueOf(quantity));
    }

    private void validateQuantity(Integer quantity) {
        if (quantity == null || quantity < 1 || quantity > MAX_QUANTITY_PER_ORDER) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "单次购票数量必须在 1~" + MAX_QUANTITY_PER_ORDER + " 之间");
        }
    }

    private void validateOrderNumber(String orderNumber) {
        if (orderNumber == null || orderNumber.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "订单号不能为空");
        }
    }
}
