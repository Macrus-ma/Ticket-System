package com.ticket.trade.repository.order;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.trade.dto.order.OrderPage;
import com.ticket.trade.entity.order.Order;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 订单仓储。状态更新方法全部是 CAS 语义（返回是否命中期望状态），
 * 这样并发取消/支付回调不需要分布式锁也不会互相覆盖。
 * 单条查询用 {@link Optional} 表达“查不到”，不用 null 当错误。
 */
public interface OrderRepository extends IService<Order> {

    /** 聚合保存订单主表 + 明细 + 购票人快照，必须在同一事务内；订单主表 id 为空时生成并回写。 */
    @Override
    boolean save(Order order);

    Optional<Order> findByOrderNumber(String orderNumber);

    /** 只读轮询投影，仅含归属和状态字段，不能用于订单变更。 */
    Optional<Order> findStatusByOrderNumber(String orderNumber);

    /**
     * 按幂等键查订单。
     * <p>必须带 userId：client_token 不是分片键，只按它查会广播到全部 8 个物理分片；
     * 带上 user_id 后可以直接路由到唯一分片。</p>
     */
    Optional<Order> findByClientToken(Long userId, String clientToken);

    Optional<Order> findLatestByUserId(Long userId);

    OrderPage pageByUserId(Long userId, Integer status, int page, int size);

    /**
     * 分页扫描时间窗口内的订单（对账专用）。
     * <p>
     * 必须带时间范围与 LIMIT：d_order 按 user_id/order_number 分片，不带上分片列的查询会广播到全部物理分片，
     * 无界扫描会把 8 个库一起拖慢。这里用 create_time + order_number 的游标（keyset）翻页，
     * 避免 OFFSET 在广播查询下越来越慢，也不会因为扫描期间新订单插入而重复/漏单。
     * </p>
     *
     * @param from               创建时间下界（包含）
     * @param to                 创建时间上界（不包含）
     * @param cursorCreateTime   上一页最后一条的创建时间；null 表示第一页
     * @param cursorOrderNumber  上一页最后一条的订单号；与 cursorCreateTime 组成严格递增游标
     * @param limit              本页最大条数
     */
    List<Order> findCreatedBetween(LocalDateTime from, LocalDateTime to,
                                   LocalDateTime cursorCreateTime, String cursorOrderNumber, int limit);

    /**
     * 按支付时间 keyset 游标查询已支付订单（票务补票/出票超时检查）。
     * 不带分片列，会广播到全部分片；调用方必须限制时间窗口与条数。
     */
    List<Order> findPaidAfter(LocalDateTime fromPayTime, LocalDateTime afterPayTime,
                              String afterOrderNumber, int limit);

    List<Order> scanPaid(LocalDateTime fromPayTime, LocalDateTime afterPayTime,
                         String afterOrderNumber, int limit);

    List<Order> loadPaidOrders(List<String> orderNumbers);

    List<String> findExpired(LocalDateTime now, int limit);

    boolean cancelExpired(String orderNumber, LocalDateTime now);

    /** CAS 待支付 → 已取消 */
    boolean cancel(String orderNumber, LocalDateTime cancelTime);

    /** CAS 待支付 → 已支付 */
    boolean markPaid(String orderNumber, LocalDateTime payTime);

    /** CAS 已支付 → 已退款 */
    boolean markRefunded(String orderNumber);

    /** 对订单行加锁后查询，退款台账汇总等需要事务串行化的场景使用 */
    Optional<Order> lockByOrderNumber(String orderNumber);

    /** CAS 累加退款金额与张数并更新订单状态，返回是否成功 */
    boolean applyRefund(String orderNumber, int expectedStatus, int newStatus,
                        java.math.BigDecimal amount, int ticketCount);

    /** 累加改签补款成功金额（不改变订单状态与退票张数） */
    boolean applyChangeSupplement(String orderNumber, java.math.BigDecimal amount);

    /** 累加改签退差成功金额（不改变订单状态与退票张数，且净实付不能低于已退票金额） */
    boolean applyChangeRefund(String orderNumber, java.math.BigDecimal amount);
}
