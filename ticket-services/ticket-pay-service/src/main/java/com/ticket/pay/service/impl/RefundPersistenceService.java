package com.ticket.pay.service.impl;

import com.ticket.api.pay.enums.PayStatus;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.web.tracing.TaskTracing;
import com.ticket.pay.entity.PayBill;
import com.ticket.pay.entity.RefundBill;
import com.ticket.pay.mapper.PayOrderNotificationMapper;
import com.ticket.pay.mapper.RefundBillMapper;
import com.ticket.pay.repository.PayBillRepository;
import com.ticket.pay.repository.RefundBillRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class RefundPersistenceService {

    private final PayBillRepository payBillRepository;
    private final RefundBillRepository refundBillRepository;
    private final PayOrderNotificationMapper payOrderNotificationMapper;
    private final RefundBillMapper refundBillMapper;
    private final TaskTracing tracing;

    /**
     * 创建退款单。对支付单加行锁后检查幂等与累计金额，保证并发下同一请求号只建一张、
     * 多笔部分退款的累计处理中+成功金额不超过实付；旧的整单退款仍要求金额等于实付且无其他退款。
     */
    @Transactional
    public RefundBill createRefund(PayBill payment, String outOrderNo, String orderNumber, BigDecimal amount,
                                   String reason, int scene) {
        PayBill locked = payBillRepository.lockByOutOrderNo(payment.getOutOrderNo()).
                orElseThrow(() -> new BusinessException(ResultCode.REFUND_FAILED, "支付单不存在，无法退款"));
        Optional<RefundBill> existing = refundBillRepository.findByOutOrderNo(outOrderNo);
        if (existing.isPresent()) {
            return existing.get();
        }
        if (locked.getStatus() != PayStatus.PAID) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "只有已支付的订单可以退款");
        }
        BigDecimal paid = locked.getAmount();
        if (scene == RefundBill.SCENE_LEGACY) {
            List<RefundBill> existingForOrder = refundBillRepository.listByOrderNumber(orderNumber);
            if (!existingForOrder.isEmpty()) {
                throw new BusinessException(ResultCode.REFUND_FAILED, "该订单已有退款记录，不能再次整单退款");
            }
            if (paid.signum() <= 0 || amount == null || paid.compareTo(amount) != 0) {
                throw new BusinessException(ResultCode.REFUND_FAILED, "仅支持整单全额退款");
            }
        } else if (scene == RefundBill.SCENE_TICKET) {
            if (amount == null || amount.signum() <= 0) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "票级退款金额必须大于 0");
            }
            BigDecimal active = refundBillRepository.sumActiveAmountByOrderNumber(orderNumber);
            if (active.add(amount).compareTo(paid) > 0) {
                throw new BusinessException(ResultCode.REFUND_FAILED, "累计退款金额不能超过实付金额");
            }
        } else {
            throw new IllegalArgumentException("未知退款场景 " + scene);
        }
        RefundBill refund = new RefundBill();
        refund.setOutOrderNo(outOrderNo);
        refund.setPayBillId(locked.getId());
        refund.setOrderNumber(orderNumber);
        refund.setBizType(scene == RefundBill.SCENE_LEGACY
                ? RefundBill.BIZ_ORDER_REFUND : RefundBill.BIZ_TICKET_REFUND);
        refund.setBizNo(outOrderNo);
        refund.setAggregateFlag(0);
        refund.setChannel(locked.getChannel());
        refund.setRefundScene(scene);
        refund.setAmount(amount);
        refund.setStatus(RefundBill.STATUS_PROCESSING);
        refund.setReason(reason == null ? "" : reason);
        refund.setFailReason("");
        try {
            refundBillRepository.save(refund);
            return refund;
        } catch (DuplicateKeyException e) {
            return refundBillRepository.findByOutOrderNo(outOrderNo).orElseThrow(() -> e);
        }
    }

    /**
     * 创建按退款请求号的聚合退款：按订单聚合已支付支付单和已占用退款额度。
     * 单张支付单可覆盖时保持旧行为（唯一退款单 out_order_no=refundRequestNo）；
     * 需要跨多张支付单时才创建聚合父行 + 绑定各自支付单的子退款单，父行不参与渠道处理。
     */
    @Transactional
    public RefundBill createRefundRequest(String orderNumber, String refundRequestNo, BigDecimal amount,
                                          String reason, String bizType, String bizNo) {
        // 以原订单支付单作为同一订单退款创建的串行化锁，避免并发拆分重复占用可退余额
        PayBill orderBill = payBillRepository.lockByOutOrderNo("P" + orderNumber).
                orElseThrow(() -> new BusinessException(ResultCode.REFUND_FAILED, "支付单不存在，无法退款"));
        Optional<RefundBill> existing = refundBillRepository.findByOutOrderNo(refundRequestNo);
        if (existing.isPresent()) {
            verifyExisting(existing.get(), orderNumber, amount);
            return existing.get();
        }
        if (amount == null || amount.signum() <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "票级退款金额必须大于 0");
        }
        List<PayBill> paidBills = payBillRepository.findPaidByOrderNumber(orderNumber);
        if (paidBills.isEmpty()) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "只有已支付的订单可以退款");
        }
        BigDecimal totalPaid = paidBills.stream().
                map(PayBill::getAmount).
                reduce(BigDecimal.ZERO, BigDecimal::add);
        List<RefundBill> orderRefunds = refundBillRepository.listByOrderNumber(orderNumber);
        BigDecimal activeAmount = orderRefunds.stream().
                filter(refund -> !refund.isAggregate()).
                filter(this::isActiveRefund).
                map(RefundBill::getAmount).
                reduce(BigDecimal.ZERO, BigDecimal::add);
        if (activeAmount.add(amount).compareTo(totalPaid) > 0) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "累计退款金额不能超过实付金额");
        }
        Map<Long, BigDecimal> allocatedByBill = orderRefunds.stream().
                filter(refund -> !refund.isAggregate()).
                filter(this::isActiveRefund).
                filter(refund -> refund.getPayBillId() != null).
                collect(Collectors.groupingBy(RefundBill::getPayBillId,
                        Collectors.reducing(BigDecimal.ZERO, RefundBill::getAmount, BigDecimal::add)));
        List<BillCapacity> capacities = paidBills.stream().
                sorted(Comparator.comparing((PayBill bill) -> !PayBill.BIZ_ORDER.equals(bill.getBizType())).
                        thenComparing(PayBill::getId, Comparator.nullsLast(Comparator.naturalOrder()))).
                map(bill -> new BillCapacity(bill,
                        bill.getAmount().subtract(allocatedByBill.getOrDefault(bill.getId(), BigDecimal.ZERO)))).
                filter(capacity -> capacity.remaining().signum() > 0).
                toList();
        BigDecimal totalCapacity = capacities.stream().
                map(BillCapacity::remaining).
                reduce(BigDecimal.ZERO, BigDecimal::add);
        if (totalCapacity.compareTo(amount) < 0) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "可退余额不足");
        }
        Optional<BillCapacity> single = capacities.stream().
                filter(capacity -> capacity.remaining().compareTo(amount) >= 0).
                findFirst();
        if (single.isPresent()) {
            // 只有一张支付单就能覆盖：保持单退款单行为，out_order_no 仍是调用方退款请求号
            return saveNormalRefund(single.get().bill(), refundRequestNo, orderNumber, amount, reason,
                    bizType, bizNo, orderBill);
        }
        RefundBill parent = new RefundBill();
        parent.setOutOrderNo(refundRequestNo);
        parent.setPayBillId(null);
        parent.setOrderNumber(orderNumber);
        parent.setBizType(bizType);
        parent.setBizNo(bizNo == null ? "" : bizNo);
        parent.setParentRefundRequestNo(null);
        parent.setAggregateFlag(1);
        parent.setChannel("");
        parent.setRefundScene(RefundBill.SCENE_TICKET);
        parent.setAmount(amount);
        parent.setStatus(RefundBill.STATUS_PROCESSING);
        parent.setReason(reason == null ? "" : reason);
        parent.setFailReason("");
        try {
            refundBillRepository.save(parent);
        } catch (DuplicateKeyException e) {
            RefundBill existingParent = refundBillRepository.findByOutOrderNo(refundRequestNo).orElseThrow(() -> e);
            verifyExisting(existingParent, orderNumber, amount);
            return existingParent;
        }
        BigDecimal remaining = amount;
        for (BillCapacity capacity : capacities) {
            if (remaining.signum() <= 0) {
                break;
            }
            BigDecimal part = capacity.remaining().min(remaining);
            RefundBill child = new RefundBill();
            child.setOutOrderNo(childRefundNo(refundRequestNo, capacity.bill().getId(), orderNumber));
            child.setPayBillId(capacity.bill().getId());
            child.setOrderNumber(orderNumber);
            child.setBizType(bizType);
            child.setBizNo(bizNo == null ? "" : bizNo);
            child.setParentRefundRequestNo(refundRequestNo);
            child.setAggregateFlag(0);
            child.setChannel(capacity.bill().getChannel());
            child.setRefundScene(RefundBill.SCENE_TICKET);
            child.setAmount(part);
            child.setStatus(RefundBill.STATUS_PROCESSING);
            child.setReason(reason == null ? "" : reason);
            child.setFailReason("");
            refundBillRepository.save(child);
            remaining = remaining.subtract(part);
        }
        return parent;
    }

    private RefundBill saveNormalRefund(PayBill bill, String refundRequestNo, String orderNumber,
                                        BigDecimal amount, String reason, String bizType, String bizNo,
                                        PayBill lockedOrderBill) {
        if (lockedOrderBill == null) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "支付单不存在，无法退款");
        }
        RefundBill refund = new RefundBill();
        refund.setOutOrderNo(refundRequestNo);
        refund.setPayBillId(bill.getId());
        refund.setOrderNumber(orderNumber);
        refund.setBizType(bizType);
        refund.setBizNo(bizNo == null ? "" : bizNo);
        refund.setParentRefundRequestNo(null);
        refund.setAggregateFlag(0);
        refund.setChannel(bill.getChannel());
        refund.setRefundScene(RefundBill.SCENE_TICKET);
        refund.setAmount(amount);
        refund.setStatus(RefundBill.STATUS_PROCESSING);
        refund.setReason(reason == null ? "" : reason);
        refund.setFailReason("");
        try {
            refundBillRepository.save(refund);
            return refund;
        } catch (DuplicateKeyException e) {
            RefundBill existing = refundBillRepository.findByOutOrderNo(refundRequestNo).orElseThrow(() -> e);
            verifyExisting(existing, orderNumber, amount);
            return existing;
        }
    }

    private void verifyExisting(RefundBill existing, String orderNumber, BigDecimal amount) {
        if (!orderNumber.equals(existing.getOrderNumber())
                || existing.getAmount() == null
                || existing.getAmount().compareTo(amount) != 0) {
            throw new BusinessException(ResultCode.CONFLICT, "同一退款请求号不能更换订单或金额");
        }
    }

    private boolean isActiveRefund(RefundBill refund) {
        return Integer.valueOf(RefundBill.STATUS_PROCESSING).equals(refund.getStatus())
                || Integer.valueOf(RefundBill.STATUS_SUCCESS).equals(refund.getStatus());
    }

    private String childRefundNo(String refundRequestNo, Long payBillId, String orderNumber) {
        String gene = orderNumber.length() <= 4 ? orderNumber
                : orderNumber.substring(orderNumber.length() - 4);
        String digest = sha256Hex(refundRequestNo + "#" + payBillId);
        return "CR" + digest.substring(0, 16).toUpperCase(Locale.ROOT) + "-" + gene;
    }

    private String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前运行环境缺少 SHA-256 算法", e);
        }
    }

    @Transactional
    public void confirmChannel(PayBill bill, RefundBill refund, LocalDateTime now) {
        if (!refundBillRepository.markSuccess(refund.getOutOrderNo(), now)) {
            return;
        }
        // 票级退款只回写支付退款单；旧整单退款才把支付单置为已退款并触发订单回写与整单库存释放
        if (refund.getRefundScene() == null || refund.getRefundScene() == RefundBill.SCENE_LEGACY) {
            if (bill.getStatus() != PayStatus.REFUNDED && !payBillRepository.markRefunded(bill.getOutOrderNo())) {
                throw new IllegalStateException("无法将支付单标记为已退款");
            }
            payOrderNotificationMapper.enqueue(bill.getOrderNumber(), PayOrderNotificationService.REFUNDED, now, tracing.capture());
        }
    }

    @Transactional
    public void acknowledgeRefund(String orderNumber) {
        refundBillMapper.confirmOrderSync(orderNumber);
        payOrderNotificationMapper.acknowledge(orderNumber, PayOrderNotificationService.REFUNDED);
    }

    @Transactional
    public boolean confirmPayment(PayBill bill, String tradeNumber, LocalDateTime now) {
        if (!payBillRepository.markPaid(bill.getOutOrderNo(), tradeNumber, now)) {
            return false;
        }
        // 改签差价支付单只确认支付，由交易核心轮询；不能触发原订单 PAID 通知/状态回写
        if (bill.isOrderBill()) {
            payOrderNotificationMapper.enqueue(bill.getOrderNumber(), PayOrderNotificationService.PAID, now, tracing.capture());
        }
        return true;
    }

    private record BillCapacity(PayBill bill, BigDecimal remaining) {
    }
}
