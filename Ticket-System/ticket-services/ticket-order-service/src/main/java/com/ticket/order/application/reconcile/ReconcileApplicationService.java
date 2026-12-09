package com.ticket.order.application.reconcile;

import com.ticket.api.order.enums.OrderStatus;
import com.ticket.api.pay.client.PayClient;
import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.StockLogDTO;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.order.domain.model.Order;
import com.ticket.order.domain.model.ReconcileRecord;
import com.ticket.order.domain.reconcile.ReconcileClassifier;
import com.ticket.order.domain.reconcile.ReconcileFinding;
import com.ticket.order.domain.reconcile.ReconcileSnapshot;
import com.ticket.order.domain.repository.OrderRepository;
import com.ticket.order.domain.repository.ReconcileRecordRepository;
import com.ticket.order.infrastructure.metrics.OrderMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 三方对账编排（订单侧）。
 * <p>
 * 流程：按创建时间窗口 + keyset 游标分页扫描 d_order（必须带时间范围与 LIMIT，否则会广播全分片扫库）
 * → 逐单调库存流水与支付/退款单 → 交给纯逻辑 ReconcileClassifier 判定
 * → 统计 + 累加指标 + 可选落库。
 * </p>
 * <p>
 * 关键设计：对账只报告不自动改数据。库存/订单/支付的自愈动作（补扣、补释放、补退款）一旦判断错
 * 会造成二次超卖或重复退款，风险远大于晚一点人工处理；因此本轮只落库 + 告警，修复留给人工或后续独立任务。
 * </p>
 * <p>
 * 跨服务调用失败一律降级为「证据不可用」交给分类器输出 UNKNOWN，不允许异常冒泡导致整轮扫描失败：
 * 对账任务的价值在于“尽可能扫完并暴露问题”，单个依赖抖动不该让整轮结果丢失。
 * </p>
 */
@Service
public class ReconcileApplicationService {

    private static final Logger log = LoggerFactory.getLogger(ReconcileApplicationService.class);

    /** 管理端明细最多返回 200 条，避免窗口内问题多时响应体爆炸；完整历史看落库记录 */
    private static final int MAX_DETAIL_FINDINGS = 200;
    /** 单轮扫描硬上限：防止误传超大 limit 把 8 个分片一起拖垮 */
    private static final int HARD_MAX_SCAN = 2000;
    /** 单页硬上限：广播查询每页不宜过大，否则归并排序内存压力大 */
    private static final int MAX_PAGE_SIZE = 200;

    private final OrderRepository orderRepository;
    private final ProgramClient programClient;
    private final PayClient payClient;
    private final ReconcileRecordRepository reconcileRecordRepository;
    private final OrderMetrics orderMetrics;
    private final int defaultMaxScan;
    private final int defaultPageSize;
    private final ReconcileClassifier classifier = new ReconcileClassifier();

    public ReconcileApplicationService(OrderRepository orderRepository,
                                       ProgramClient programClient,
                                       PayClient payClient,
                                       ReconcileRecordRepository reconcileRecordRepository,
                                       OrderMetrics orderMetrics,
                                       @Value("${ticket.reconcile.max-scan:500}") int defaultMaxScan,
                                       @Value("${ticket.reconcile.page-size:100}") int defaultPageSize) {
        this.orderRepository = orderRepository;
        this.programClient = programClient;
        this.payClient = payClient;
        this.reconcileRecordRepository = reconcileRecordRepository;
        this.orderMetrics = orderMetrics;
        this.defaultMaxScan = defaultMaxScan;
        this.defaultPageSize = defaultPageSize;
    }

    /**
     * 执行一次对账扫描。
     *
     * @return 扫描数、发现项统计、最多 200 条明细
     */
    public ReconcileReport reconcile(ReconcileCommand command) {
        if (command == null || command.from() == null || command.to() == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "对账时间范围不能为空");
        }
        LocalDateTime from = command.from();
        LocalDateTime to = command.to();
        if (!from.isBefore(to)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "对账开始时间必须早于结束时间");
        }
        int pageSize = normalise(command.pageSize(), 1, MAX_PAGE_SIZE, defaultPageSize);
        int maxScanned = normalise(command.maxScanned(), 1, HARD_MAX_SCAN, defaultMaxScan);
        LocalDateTime checkedAt = LocalDateTime.now().withNano(0);

        long scanned = 0;
        int findingCount = 0;
        int persisted = 0;
        boolean persistBroken = false;
        boolean persistRequested = command.persist();
        Map<String, Integer> countByType = new LinkedHashMap<>();
        Map<String, Integer> countBySeverity = new LinkedHashMap<>();
        List<ReconcileFindingView> details = new ArrayList<>(Math.min(maxScanned, MAX_DETAIL_FINDINGS));

        LocalDateTime cursorCreateTime = null;
        String cursorOrderNumber = null;
        while (scanned < maxScanned) {
            int batchSize = (int) Math.min(pageSize, maxScanned - scanned);
            List<Order> orders = orderRepository.findCreatedBetween(
                    from, to, cursorCreateTime, cursorOrderNumber, batchSize);
            if (orders.isEmpty()) {
                break;
            }
            for (Order order : orders) {
                scanned++;
                List<ReconcileFinding> findings = checkOrder(order);
                for (ReconcileFinding finding : findings) {
                    findingCount++;
                    orderMetrics.countReconcileFinding(finding.type(), finding.severity());
                    countByType.merge(finding.type().name(), 1, Integer::sum);
                    countBySeverity.merge(finding.severity().name(), 1, Integer::sum);
                    if (details.size() < MAX_DETAIL_FINDINGS) {
                        details.add(new ReconcileFindingView(order.getOrderNumber(), finding.type().name(),
                                finding.severity().name(), finding.detail()));
                    }
                    if (persistRequested && !persistBroken) {
                        Boolean saved = persistFinding(order.getOrderNumber(), finding, checkedAt);
                        if (saved == null) {
                            // 存储不可用：本轮剩余发现项不再尝试落库，但扫描继续，报告照常返回
                            persistBroken = true;
                        } else if (saved) {
                            persisted++;
                        }
                    }
                }
            }
            Order last = orders.get(orders.size() - 1);
            if (last.getCreateTime() == null || last.getOrderNumber() == null) {
                log.warn("对账扫描游标缺失创建时间或订单号，提前结束本轮 from={} to={} scanned={}", from, to, scanned);
                break;
            }
            cursorCreateTime = last.getCreateTime();
            cursorOrderNumber = last.getOrderNumber();
            if (orders.size() < batchSize) {
                break;
            }
        }

        if (persistBroken) {
            log.error("对账结果落库中断（表不可用或数据异常），本轮已扫描 {} 单，仅输出报告不重试", scanned);
        }

        // TODO（需求 ⑤ 反向丢单）：目前只从订单侧向外核对“有订单无流水/无支付单”。
        //  “有扣减流水但订单不存在”需要按 orderNumber 反查订单并扫描库存流水表（节目库），
        //  数据源与分片边界都不同，风险独立，留到后续任务实现；本轮不猜测、不覆盖。
        log.info("对账扫描完成 from={} to={} scanned={} findings={} persisted={}",
                from, to, scanned, findingCount, persisted);
        return new ReconcileReport(from, to, checkedAt, scanned, findingCount, persistRequested, persisted,
                countByType, countBySeverity, details);
    }

    /** 最近落库的对账记录，供管理端快速回看 */
    public List<ReconcileRecord> listRecentRecords(int limit) {
        return reconcileRecordRepository.findRecent(limit);
    }

    /**
     * 构造单笔订单的三方快照。跨服务失败只记录 WARN 并把 available 置为 false，
     * 让分类器输出 UNKNOWN，而不是把“查不到”误判成“缺失”。
     */
    private List<ReconcileFinding> checkOrder(Order order) {
        String orderNumber = order.getOrderNumber();
        List<StockLogDTO> stockLogs = null;
        boolean stockLogsAvailable = false;
        try {
            Result<List<StockLogDTO>> result = programClient.listStockLogs(orderNumber);
            if (result != null && result.isSuccess()) {
                stockLogsAvailable = true;
                stockLogs = result.data() == null ? List.of() : result.data();
            } else {
                log.warn("对账查询库存流水失败，按 UNKNOWN 处理 orderNumber={} code={} message={}",
                        orderNumber, result == null ? null : result.code(),
                        result == null ? "依赖服务无响应" : result.message());
            }
        } catch (RuntimeException e) {
            log.warn("对账查询库存流水异常，按 UNKNOWN 处理 orderNumber={}", orderNumber, e);
        }

        PayBillDTO payBill = null;
        boolean payBillAvailable = false;
        try {
            Result<PayBillDTO> result = payClient.getBillByOrderNumber(orderNumber);
            if (result != null && result.isSuccess()) {
                payBillAvailable = true;
                payBill = result.data();
            } else {
                log.warn("对账查询支付单失败，按 UNKNOWN 处理 orderNumber={} code={} message={}",
                        orderNumber, result == null ? null : result.code(),
                        result == null ? "依赖服务无响应" : result.message());
            }
        } catch (RuntimeException e) {
            log.warn("对账查询支付单异常，按 UNKNOWN 处理 orderNumber={}", orderNumber, e);
        }

        // 退款单只在已退款订单上查询，避免对账给支付服务制造无意义的额外流量
        RefundBillDTO refundBill = null;
        boolean refundBillAvailable = false;
        if (order.getStatus() == OrderStatus.REFUNDED) {
            try {
                Result<RefundBillDTO> result = payClient.getRefundBillByOrderNumber(orderNumber);
                if (result != null && result.isSuccess()) {
                    refundBillAvailable = true;
                    refundBill = result.data();
                } else {
                    log.warn("对账查询退款单失败，退款证据按 UNKNOWN 处理 orderNumber={} code={} message={}",
                            orderNumber, result == null ? null : result.code(),
                            result == null ? "依赖服务无响应" : result.message());
                }
            } catch (RuntimeException e) {
                log.warn("对账查询退款单异常，退款证据按 UNKNOWN 处理 orderNumber={}", orderNumber, e);
            }
        }

        ReconcileSnapshot snapshot = new ReconcileSnapshot(
                orderNumber,
                order.getStatus() == null ? null : order.getStatus().getCode(),
                order.getTotalAmount(),
                stockLogs,
                stockLogsAvailable,
                payBill,
                payBillAvailable,
                refundBill,
                refundBillAvailable);
        return classifier.classify(snapshot);
    }

    /**
     * 落库一条发现项。
     *
     * @return TRUE 表示本批次确实新增了一条记录；FALSE 表示重复写入（幂等成功）；
     * null 表示存储已不可用，调用方应停止后续落库但继续扫描
     */
    private Boolean persistFinding(String orderNumber, ReconcileFinding finding, LocalDateTime checkedAt) {
        ReconcileRecord record = new ReconcileRecord();
        record.setOrderNumber(orderNumber);
        record.setType(finding.type());
        record.setSeverity(finding.severity());
        record.setDetail(finding.detail());
        record.setCheckedAt(checkedAt);
        try {
            reconcileRecordRepository.save(record);
            return record.getId() != null;
        } catch (RuntimeException e) {
            // 落库失败不中断整轮扫描：先把报告返回给调用方，由告警与日志暴露存储问题
            log.error("对账结果落库失败 orderNumber={} type={}，后续发现项不再落库",
                    orderNumber, finding.type(), e);
            return null;
        }
    }

    private int normalise(Integer value, int min, int max, int defaultValue) {
        if (value == null || value < min) {
            return Math.min(Math.max(defaultValue, min), max);
        }
        return Math.min(value, max);
    }
}
