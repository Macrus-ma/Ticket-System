package com.ticket.order.application;

/**
 * 下单准入的风控上下文。验证码、设备、IP 不进入幂等命令和指纹，
 * 这样风控挑战后可以用同一 clientToken 携带验证码重试，而不会被当成“参数变化”。
 */
public record OrderAdmissionContext(
        String captchaId,
        String captchaCode,
        String deviceId,
        String clientIp
) {

    public static OrderAdmissionContext empty() {
        return new OrderAdmissionContext(null, null, null, null);
    }
}
