package com.ticket.pay.application.support;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.pay.domain.channel.PaymentChannel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 支付渠道注册表。
 * 通过构造注入收集所有 PaymentChannel 实现，新增渠道只需加一个 @Component，
 * 不需要改应用服务的 switch/if 分支。
 */
@Component
public class PaymentChannelRegistry {

    private final Map<String, PaymentChannel> channels;
    private final String defaultChannelCode;

    public PaymentChannelRegistry(List<PaymentChannel> paymentChannels,
                                  @Value("${ticket.pay.default-channel:MOCK}") String defaultChannelCode) {
        this.channels = paymentChannels.stream()
                .collect(Collectors.toUnmodifiableMap(channel -> normalize(channel.code()), Function.identity()));
        this.defaultChannelCode = normalize(defaultChannelCode);
    }

    public PaymentChannel resolve(String channelCode) {
        String target = channelCode == null || channelCode.isBlank() ? defaultChannelCode : normalize(channelCode);
        PaymentChannel channel = channels.get(target);
        if (channel == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的支付渠道：" + channelCode);
        }
        return channel;
    }

    private String normalize(String channelCode) {
        return channelCode.trim().toUpperCase(Locale.ROOT);
    }
}
