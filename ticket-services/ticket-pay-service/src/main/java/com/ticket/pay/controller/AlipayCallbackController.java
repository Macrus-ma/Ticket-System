package com.ticket.pay.controller;

import com.ticket.pay.service.PaymentCallbackService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 支付宝异步通知入口。支付宝要求 HTTP 200 且响应体为 success 才停止重试，失败返回 failure；
 * 不在本控制器抛异常给全局处理器，避免返回 JSON 导致支付宝持续重投。
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "ticket.pay.alipay", name = "enabled", havingValue = "true")
public class AlipayCallbackController {

    private static final Logger log = LoggerFactory.getLogger(AlipayCallbackController.class);

    private final PaymentCallbackService paymentCallbackService;

    @PostMapping(value = "/pay/callback/alipay",
            consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.TEXT_PLAIN_VALUE)
    public String callback(@RequestParam Map<String, String> params) {
        try {
            paymentCallbackService.handleChannelCallback("ALIPAY", params);
            return "success";
        } catch (RuntimeException e) {
            log.warn("支付宝回调处理失败，返回 failure 等待重投 out_trade_no={}", params.get("out_trade_no"), e);
            return "failure";
        }
    }
}
