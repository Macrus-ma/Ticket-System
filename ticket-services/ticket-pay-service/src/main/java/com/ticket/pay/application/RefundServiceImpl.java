package com.ticket.pay.application;

import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.pay.application.support.PaymentChannelRegistry;
import com.ticket.pay.domain.channel.PaymentChannel;
import com.ticket.pay.domain.channel.RefundResult;
import com.ticket.pay.domain.model.PayBill;
import com.ticket.pay.domain.model.RefundBill;
import com.ticket.pay.domain.repository.PayBillRepository;
import com.ticket.pay.domain.repository.RefundBillRepository;
import com.ticket.pay.infrastructure.persistence.mapper.RefundBillMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class RefundServiceImpl implements RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundServiceImpl.class);
    private final PayBillRepository payments;
    private final RefundBillRepository refunds;
    private final RefundBillMapper retry;
    private final RefundPersistenceService persistence;
    private final PaymentChannelRegistry channels;

    /** 发起退款：订单号非空已由入口 @Valid 保证，金额与支付单的关系是业务规则、在这里校验 */
    @Override
    public RefundBill refund(RefundCommand command) {
        return refundInternal(command, null);
    }

    @Override
    public RefundBill refundOwned(RefundCommand command) {
        return refundInternal(command, UserContext.requireUserId());
    }

    private RefundBill refundInternal(RefundCommand command, Long ownerUserId) {
        String number = command.orderNumber();
        if (hasText(command.refundRequestNo())) {
            if (ownerUserId != null) {
                PayBill owned = payments.findByOrderNumber(number).
                        or(() -> payments.findPaidByOrderNumber(number).stream().findFirst()).
                        orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "支付单不存在"));
                if (!ownerUserId.equals(owned.getUserId())) {
                    throw new BusinessException(ResultCode.FORBIDDEN, "无权退还他人的订单");
                }
            }
            String normalized = command.refundRequestNo().trim();
            validateRefundRequestNo(number, normalized);
            if (command.amount() == null || command.amount().signum() <= 0) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "票级退款金额必须大于 0");
            }
            String bizType = hasText(command.bizType()) ? command.bizType().trim() : RefundBill.BIZ_TICKET_REFUND;
            String bizNo = hasText(command.bizNo()) ? command.bizNo().trim() : normalized;
            RefundBill summary = persistence.createRefundRequest(number, normalized, command.amount(),
                    command.reason(), bizType, bizNo);
            if (summary.isAggregate()) {
                processAggregate(summary);
            } else {
                PayBill payment = payments.findById(summary.getPayBillId()).
                        orElseThrow(() -> new BusinessException(ResultCode.REFUND_FAILED, "退款单找不到对应支付单"));
                process(summary, payment);
            }
            RefundBill latest = refunds.findByOutOrderNo(normalized).orElse(summary);
            return decorateSummary(latest);
        }
        PayBill payment = payments.findByOrderNumber(number).
                orElseThrow(() -> new BusinessException(ResultCode.REFUND_FAILED, "支付单不存在，无法退款"));
        if (ownerUserId != null && !ownerUserId.equals(payment.getUserId())) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权退还他人的订单");
        }
        // 旧整单退款：金额必须等于实付，且一个订单只允许一笔
        BigDecimal paid = payment.getAmount();
        if (paid.signum() <= 0 || (command.amount() != null && paid.compareTo(command.amount()) != 0)) {
            throw new BusinessException(ResultCode.REFUND_FAILED, "仅支持整单全额退款");
        }
        String outOrderNo = "R" + number;
        RefundBill refund = persistence.createRefund(payment, outOrderNo, number, paid, command.reason(),
                RefundBill.SCENE_LEGACY);
        if (refund.getAmount().compareTo(paid) != 0) {
            throw new BusinessException(ResultCode.CONFLICT, "同一退款单不能更换金额");
        }
        process(refund, payment);
        // 重查返回最新状态：process 可能已把退款单推进到成功/失败
        return decorateSummary(refunds.findByOutOrderNo(outOrderNo).
                orElseThrow(() -> new IllegalStateException("退款单落库后查询不到 orderNumber=" + number)));
    }

    /** 票务退款请求号末尾必须携带订单分片基因，否则按业务号查询/更新可能路由到错误分片 */
    private void validateRefundRequestNo(String orderNumber, String refundRequestNo) {
        if (refundRequestNo.length() > 64) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "退款请求号长度不能超过 64");
        }
        String gene = orderNumber.length() <= 4 ? orderNumber
                : orderNumber.substring(orderNumber.length() - 4);
        if (!refundRequestNo.endsWith(gene)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "退款请求号必须以订单号后 4 位分片基因结尾");
        }
    }

    @Override
    public Optional<RefundBill> findByOrderNumber(String orderNumber) {
        if (orderNumber == null || orderNumber.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "订单号不能为空");
        }
        return refunds.findByOrderNumber(orderNumber).map(this::decorateSummary);
    }

    @Override
    public Optional<RefundBill> findByRefundRequestNo(String refundRequestNo) {
        if (refundRequestNo == null || refundRequestNo.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "退款请求号不能为空");
        }
        return refunds.findByOutOrderNo(refundRequestNo.trim()).map(this::decorateSummary);
    }

    @Scheduled(fixedDelayString = "${ticket.pay.refund-retry-interval-ms:1000}")
    public void retryRefunds() {
        for (String outOrderNo : retry.findDue(LocalDateTime.now())) {
            try {
                retryRefund(outOrderNo);
            } catch (RuntimeException e) {
                log.warn("本次退款重试失败 outOrderNo={}", outOrderNo, e);
            }
        }
    }

    private void retryRefund(String outOrderNo) {
        Optional<RefundBill> refund = refunds.findByOutOrderNo(outOrderNo);
        if (refund.isEmpty()) {
            log.warn("退款重试找不到退款单，跳过本轮 outOrderNo={}", outOrderNo);
            return;
        }
        Optional<PayBill> payment = refund.get().getPayBillId() == null
                ? Optional.empty()
                : payments.findById(refund.get().getPayBillId());
        if (payment.isEmpty()) {
            refunds.markFailed(outOrderNo, "退款单缺少对应支付单");
            refreshParentIfNeeded(refund.get());
            log.error("退款重试数据不完整，已标记失败等待人工处理 outOrderNo={} orderNumber={}",
                    outOrderNo, refund.get().getOrderNumber());
            return;
        }
        process(refund.get(), payment.get());
    }

    private void process(RefundBill refund, PayBill payment) {
        LocalDateTime now = LocalDateTime.now();
        String outOrderNo = refund.getOutOrderNo();
        String orderNumber = refund.getOrderNumber();
        if (refund.getStatus() != RefundBill.STATUS_PROCESSING
                || retry.claim(outOrderNo, now, now.plusSeconds(15)) == 0) {
            return;
        }
        try {
            boolean legacyScene = refund.getRefundScene() == null
                    || refund.getRefundScene() == RefundBill.SCENE_LEGACY;
            if (legacyScene && payment.getAmount().compareTo(refund.getAmount()) != 0) {
                log.error("历史退款金额与实付金额不符，暂停自动处理，请人工核对 orderNumber={}", orderNumber);
                return;
            }
            if (refund.getAmount() == null || refund.getAmount().signum() <= 0
                    || refund.getAmount().compareTo(payment.getAmount()) > 0) {
                refunds.markFailed(outOrderNo, "退款金额不合法");
                return;
            }
            PaymentChannel channel = channels.resolve(payment.getChannel());
            // 每次发起前先按原退款号查单。上一次调用即使超时，成功结果仍可恢复。
            PaymentChannel.RefundQueryStatus status = channel.queryRefund(payment, refund.getOutOrderNo());
            if (status == PaymentChannel.RefundQueryStatus.PENDING) {
                return;
            }
            if (status == PaymentChannel.RefundQueryStatus.NOT_FOUND) {
                RefundResult result = channel.refund(payment, refund.getOutOrderNo(), refund.getAmount());
                if (!result.success()) {
                    refunds.markFailed(outOrderNo, result.message());
                    return;
                }
            }
            persistence.confirmChannel(payment, refund, LocalDateTime.now());
        } catch (RuntimeException e) {
            log.warn("退款结果待确认 orderNumber={} refundNumber={}", orderNumber, refund.getOutOrderNo(), e);
        } finally {
            refreshParentIfNeeded(refund);
        }
    }

    private void processAggregate(RefundBill parent) {
        List<RefundBill> children = refunds.listByOrderNumber(parent.getOrderNumber()).stream().
                filter(child -> parent.getOutOrderNo().equals(child.getParentRefundRequestNo())).
                toList();
        for (RefundBill child : children) {
            if (!Integer.valueOf(RefundBill.STATUS_PROCESSING).equals(child.getStatus())) {
                continue;
            }
            Optional<PayBill> payment = child.getPayBillId() == null
                    ? Optional.empty()
                    : payments.findById(child.getPayBillId());
            if (payment.isEmpty()) {
                refunds.markFailed(child.getOutOrderNo(), "子退款单缺少对应支付单");
                refreshParentIfNeeded(child);
                continue;
            }
            process(child, payment.get());
        }
        refreshParent(parent.getOrderNumber(), parent.getOutOrderNo());
    }

    private void refreshParentIfNeeded(RefundBill refund) {
        if (refund.getParentRefundRequestNo() != null && !refund.getParentRefundRequestNo().isBlank()) {
            refreshParent(refund.getOrderNumber(), refund.getParentRefundRequestNo());
        }
    }

    /**
     * 父请求状态只做汇总：任一子单明确失败 → 失败（告警线索写入 fail_reason）；
     * 全部子单成功 → 成功；其余保持处理中。已成功子单不再重发，失败后不自动重复退款。
     */
    private void refreshParent(String orderNumber, String parentRequestNo) {
        Optional<RefundBill> found = refunds.findByOutOrderNo(parentRequestNo);
        if (found.isEmpty() || !found.get().isAggregate()
                || !Integer.valueOf(RefundBill.STATUS_PROCESSING).equals(found.get().getStatus())) {
            return;
        }
        RefundBill parent = found.get();
        List<RefundBill> children = refunds.listByOrderNumber(orderNumber).stream().
                filter(child -> parentRequestNo.equals(child.getParentRefundRequestNo())).
                toList();
        Optional<RefundBill> failed = children.stream().
                filter(child -> Integer.valueOf(RefundBill.STATUS_FAILED).equals(child.getStatus())).
                findFirst();
        if (failed.isPresent()) {
            String failReason = truncate("子退款单 " + failed.get().getOutOrderNo() + " 失败："
                    + nullToEmpty(failed.get().getFailReason()));
            if (refunds.markFailed(parentRequestNo, failReason)) {
                log.error("聚合退款存在失败子单，已标记父请求失败，需人工核对 orderNumber={} refundRequestNo={} reason={}",
                        orderNumber, parentRequestNo, failReason);
            }
            return;
        }
        boolean allSuccess = !children.isEmpty() && children.stream().
                allMatch(child -> Integer.valueOf(RefundBill.STATUS_SUCCESS).equals(child.getStatus()));
        if (allSuccess) {
            LocalDateTime refundTime = children.stream().
                    map(RefundBill::getRefundTime).
                    filter(time -> time != null).
                    max(LocalDateTime::compareTo).
                    orElse(LocalDateTime.now());
            if (refunds.markSuccess(parentRequestNo, refundTime)) {
                log.info("聚合退款全部子单成功 orderNumber={} refundRequestNo={}", orderNumber, parentRequestNo);
            }
        }
    }

    private RefundBill decorateSummary(RefundBill refund) {
        if (refund == null) {
            return null;
        }
        if (!refund.isAggregate()) {
            refund.setSuccessAmount(Integer.valueOf(RefundBill.STATUS_SUCCESS).equals(refund.getStatus())
                    ? refund.getAmount() : BigDecimal.ZERO);
            return refund;
        }
        List<RefundBill> children = refunds.listByOrderNumber(refund.getOrderNumber()).stream().
                filter(child -> refund.getOutOrderNo().equals(child.getParentRefundRequestNo())).
                toList();
        BigDecimal successAmount = children.stream().
                filter(child -> Integer.valueOf(RefundBill.STATUS_SUCCESS).equals(child.getStatus())).
                map(RefundBill::getAmount).
                reduce(BigDecimal.ZERO, BigDecimal::add);
        refund.setSuccessAmount(successAmount);
        Optional<RefundBill> failed = children.stream().
                filter(child -> Integer.valueOf(RefundBill.STATUS_FAILED).equals(child.getStatus())).
                findFirst();
        boolean allSuccess = !children.isEmpty() && children.stream().
                allMatch(child -> Integer.valueOf(RefundBill.STATUS_SUCCESS).equals(child.getStatus()));
        if (failed.isPresent()) {
            refund.setStatus(RefundBill.STATUS_FAILED);
            if (refund.getFailReason() == null || refund.getFailReason().isBlank()) {
                refund.setFailReason(truncate("子退款单 " + failed.get().getOutOrderNo() + " 失败："
                        + nullToEmpty(failed.get().getFailReason())));
            }
        } else if (allSuccess) {
            refund.setStatus(RefundBill.STATUS_SUCCESS);
            if (refund.getRefundTime() == null) {
                refund.setRefundTime(children.stream().
                        map(RefundBill::getRefundTime).
                        filter(time -> time != null).
                        max(LocalDateTime::compareTo).
                        orElse(LocalDateTime.now()));
            }
        }
        return refund;
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private String truncate(String value) {
        return value == null ? "" : (value.length() > 255 ? value.substring(0, 255) : value);
    }
}
