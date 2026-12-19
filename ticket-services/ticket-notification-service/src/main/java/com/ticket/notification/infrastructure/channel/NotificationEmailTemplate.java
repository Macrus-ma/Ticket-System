package com.ticket.notification.infrastructure.channel;

import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/**
 * 邮件模板：主题使用通知标题，正文同时提供纯文本与带品牌样式的 HTML。
 * 所有动态内容做 HTML 转义，避免通知内容注入邮件标记。
 */
@Component
public class NotificationEmailTemplate {

    public String plainText(String title, String content) {
        String safeTitle = title == null ? "" : title;
        String safeContent = content == null ? "" : content;
        return safeTitle + "\n\n" + safeContent + "\n\n此邮件由 Ticket System 自动发送，请勿直接回复。";
    }

    public String html(String title, String content) {
        String safeTitle = escape(title == null ? "" : title);
        String safeContent = escape(content == null ? "" : content)
                .replace("\r\n", "\n")
                .replace("\n", "<br>");
        return """
                <!DOCTYPE html>
                <html lang="zh-CN">
                <head>
                  <meta charset="UTF-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1.0">
                  <title>%s</title>
                </head>
                <body style="margin:0;padding:0;background:#f7f8fc;font-family:Arial,'Microsoft YaHei','PingFang SC',sans-serif;color:#161724;">
                  <table role="presentation" width="100%%" cellspacing="0" cellpadding="0" style="background:#f7f8fc;padding:24px 12px;">
                    <tr>
                      <td align="center">
                        <table role="presentation" width="100%%" cellspacing="0" cellpadding="0" style="max-width:560px;background:#ffffff;border:1px solid #e6e7ef;border-radius:14px;overflow:hidden;">
                          <tr>
                            <td style="padding:22px 26px 10px;font-size:13px;font-weight:bold;color:#6738ee;letter-spacing:0.5px;">
                              Ticket System · 票务通知
                            </td>
                          </tr>
                          <tr>
                            <td style="padding:0 26px 8px;">
                              <h1 style="margin:0;font-size:20px;line-height:1.4;color:#161724;">%s</h1>
                            </td>
                          </tr>
                          <tr>
                            <td style="padding:8px 26px 26px;font-size:14px;line-height:1.8;color:#393b4c;">%s</td>
                          </tr>
                        </table>
                        <div style="margin-top:16px;font-size:12px;line-height:1.6;color:#606477;text-align:center;">
                          此邮件由 Ticket System 自动发送，请勿直接回复。
                        </div>
                      </td>
                    </tr>
                  </table>
                </body>
                </html>
                """.formatted(safeTitle, safeTitle, safeContent);
    }

    private String escape(String value) {
        return HtmlUtils.htmlEscape(value, "UTF-8");
    }
}
