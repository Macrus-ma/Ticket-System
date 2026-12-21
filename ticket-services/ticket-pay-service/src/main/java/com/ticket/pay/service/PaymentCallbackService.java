package com.ticket.pay.service;

import com.ticket.pay.dto.MockCallbackCommand;

import java.util.Map;

public interface PaymentCallbackService {

    void handleMockCallback(MockCallbackCommand request);

    /** 处理支付宝等外部渠道的表单回调（原始参数验签、金额/渠道校验、幂等确认与通知）。 */
    void handleChannelCallback(String channelCode, Map<String, String> rawParams);
}
