package com.ticket.user.domain.service;

/**
 * 验证码生成端口。应用层只依赖该接口，具体 Java2D 渲染由 infrastructure 实现，
 * 保证领域/应用层不依赖 AWT 等基础设施细节。
 */
public interface CaptchaGenerator {

    String randomCode(int length);

    /** 渲染 PNG 并返回 Base64（不含 data: 前缀） */
    String renderBase64(String code);
}
