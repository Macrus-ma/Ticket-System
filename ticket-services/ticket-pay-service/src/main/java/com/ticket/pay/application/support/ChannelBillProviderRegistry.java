package com.ticket.pay.application.support;

import com.ticket.pay.domain.channel.ChannelBillProvider;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 渠道账单提供者注册表。没有账单能力的渠道（如本地 Mock）返回空，由对账服务走逐笔查询。
 */
@Component
public class ChannelBillProviderRegistry {

    private final Map<String, ChannelBillProvider> providers;

    public ChannelBillProviderRegistry(List<ChannelBillProvider> billProviders) {
        this.providers = billProviders.stream().
                collect(Collectors.toUnmodifiableMap(provider -> normalize(provider.channelCode()),
                        Function.identity()));
    }

    public Optional<ChannelBillProvider> find(String channelCode) {
        return Optional.ofNullable(providers.get(normalize(channelCode)));
    }

    private String normalize(String channelCode) {
        return channelCode == null ? "" : channelCode.trim().toUpperCase(Locale.ROOT);
    }
}
