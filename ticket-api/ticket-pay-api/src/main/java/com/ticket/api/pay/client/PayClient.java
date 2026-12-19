package com.ticket.api.pay.client;

import com.ticket.api.pay.dto.PayBillDTO;
import com.ticket.api.pay.dto.PayCreateCommand;
import com.ticket.api.pay.dto.ChangePayCreateCommand;
import com.ticket.api.pay.dto.RefundBillDTO;
import com.ticket.api.pay.dto.RefundCommand;
import com.ticket.common.core.api.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * 支付服务内部接口。订单服务只负责“下单/查单/退款”，不接触支付渠道细节。
 */
@FeignClient(name = "ticket-pay-service")
public interface PayClient {

    /** 创建（或复用）支付单，返回支付渠道跳转参数 */
    @PostMapping("/internal/payments")
    Result<PayBillDTO> createPayment(@RequestBody PayCreateCommand command);

    /** 按订单号查询支付单 */
    @GetMapping("/internal/payments/orders/{orderNumber}")
    Result<PayBillDTO> getByOrderNumber(@PathVariable("orderNumber") String orderNumber);

    /** 创建（或复用）改签差价支付单，返回渠道收银台地址 */
    @PostMapping("/internal/payments/change")
    Result<PayBillDTO> createChangePayment(@RequestBody ChangePayCreateCommand command);

    /** 按支付单业务号查询支付单（含渠道收银台地址）；没有记录时 data 为 null */
    @GetMapping("/internal/payments/out-orders/{outOrderNo}")
    Result<PayBillDTO> getByOutOrderNo(@PathVariable("outOrderNo") String outOrderNo);

    /** 发起退款，返回退款单 */
    @PostMapping("/internal/refunds")
    Result<RefundBillDTO> refund(@RequestBody RefundCommand command);

    /** 按退款请求号查询票级退款单状态；没有记录时 data 为 null */
    @GetMapping("/internal/refunds/requests/{refundRequestNo}")
    Result<RefundBillDTO> getRefundByRequestNo(@PathVariable("refundRequestNo") String refundRequestNo);

    /**
     * 按订单号查询支付单（对账专用）。支付单可能还没创建，此时 data 为 null，
     * 调用方必须区分「查询成功但没有支付单」与「查询失败」，所以这里不返回 404 异常。
     */
    @GetMapping("/internal/bills/{orderNumber}")
    Result<PayBillDTO> getBillByOrderNumber(@PathVariable("orderNumber") String orderNumber);

    /**
     * 按订单号查询退款单（对账专用）。没有退款单时 data 为 null；
     * 已退款订单需要退款单/支付单退款状态作为证据，缺少证据由对账侧标记 UNKNOWN。
     */
    @GetMapping("/internal/refunds/orders/{orderNumber}")
    Result<RefundBillDTO> getRefundBillByOrderNumber(@PathVariable("orderNumber") String orderNumber);
}
