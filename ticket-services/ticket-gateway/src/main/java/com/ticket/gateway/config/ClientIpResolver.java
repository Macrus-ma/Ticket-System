package com.ticket.gateway.config;

import io.netty.util.NetUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;

import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 客户端 IP 解析：只有请求直接来自可信代理时才采信 X-Forwarded-For，
 * 且仅接受单个 IP，防止攻击者伪造链路头部绕过按 IP 统计的风控与限流。
 */
@Component
public class ClientIpResolver {

    private final Set<String> trustedProxies;

    public ClientIpResolver(@Value("${ticket.gateway.trusted-ip-proxies:}") String configuredProxies) {
        this.trustedProxies = Arrays.stream(configuredProxies.split(",")).
                map(String::trim).
                filter(address -> !address.isEmpty()).
                map(ClientIpResolver::canonicalAddress).
                collect(Collectors.toUnmodifiableSet());
    }

    public String resolve(ServerHttpRequest request) {
        InetSocketAddress remote = request.getRemoteAddress();
        if (remote == null || remote.isUnresolved()) {
            return "unknown";
        }
        String source = remote.getAddress().getHostAddress();
        if (trustedProxies.contains(NetUtil.bytesToIpAddress(remote.getAddress().getAddress()))) {
            var values = request.getHeaders().get("X-Forwarded-For");
            if (values != null && values.size() == 1) {
                byte[] address = NetUtil.createByteArrayFromIpAddressString(values.getFirst().trim());
                if (address != null) {
                    return NetUtil.bytesToIpAddress(address);
                }
            }
        }
        return source;
    }

    private static String canonicalAddress(String configured) {
        byte[] address = NetUtil.createByteArrayFromIpAddressString(configured);
        if (address == null) {
            throw new IllegalArgumentException("可信代理配置只接受 IP 地址");
        }
        return NetUtil.bytesToIpAddress(address);
    }
}
