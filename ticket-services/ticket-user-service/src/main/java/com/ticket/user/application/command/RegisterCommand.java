package com.ticket.user.application.command;

/**
 * 注册命令。应用层入参独立于 HTTP DTO，避免应用层反向依赖接口层。
 * <p>
 * mobile 与 email 至少填一个：手机号注册沿用图形验证码流程；邮箱注册当前不强制图形验证码。
 * 字段值已由接口层归一化（trim、空白转 null、邮箱小写），格式校验由 Bean Validation 完成，
 * 应用层只处理 null 或有效值。
 * </p>
 */
public record RegisterCommand(
        String mobile,
        String email,
        String password,
        String nickName,
        String captchaId,
        String captchaCode
) {
}
