package com.ticket.user.infrastructure.captcha;

import com.ticket.user.domain.service.CaptchaGenerator;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 图形验证码生成器（纯 Java2D，无第三方依赖）。
 * <p>
 * 字符集去掉了 0/O、1/I/L 等易混字符，避免用户输入正确却校验失败。
 * 服务端保存的是明文验证码，校验在 Redis 仓储里完成（60 秒一次性）。
 */
@Component
public class CaptchaImageGenerator implements CaptchaGenerator {

    private static final char[] CHARACTERS = "23456789ABCDEFGHJKMNPQRSTUVWXYZ".toCharArray();
    private static final int WIDTH = 120;
    private static final int HEIGHT = 40;

    private final SecureRandom secureRandom = new SecureRandom();

    @Override
    public String randomCode(int length) {
        StringBuilder builder = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            builder.append(CHARACTERS[secureRandom.nextInt(CHARACTERS.length)]);
        }
        return builder.toString();
    }

    /** 渲染 PNG 并返回 Base64（不含 data:image/png;base64, 前缀，由前端按需拼接） */
    @Override
    public String renderBase64(String code) {
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setColor(new Color(245, 247, 250));
            graphics.fillRect(0, 0, WIDTH, HEIGHT);

            // 干扰线：降低 OCR 识别率，但保持人眼可读
            for (int i = 0; i < 6; i++) {
                graphics.setColor(randomColor(150, 220));
                graphics.setStroke(new BasicStroke(1.2f));
                graphics.drawLine(secureRandom.nextInt(WIDTH), secureRandom.nextInt(HEIGHT),
                        secureRandom.nextInt(WIDTH), secureRandom.nextInt(HEIGHT));
            }

            int charWidth = WIDTH / (code.length() + 1);
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 26));
            for (int i = 0; i < code.length(); i++) {
                graphics.setColor(randomColor(20, 110));
                int x = charWidth / 2 + i * charWidth;
                int y = HEIGHT / 2 + 10 + secureRandom.nextInt(6) - 3;
                graphics.drawString(String.valueOf(code.charAt(i)), x, y);
            }
        } finally {
            graphics.dispose();
        }

        try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", outputStream);
            return Base64.getEncoder().encodeToString(outputStream.toByteArray());
        } catch (IOException e) {
            // 图片编码失败属于系统异常，向上抛出让全局异常处理器兜底
            throw new UncheckedIOException("验证码图片生成失败", e);
        }
    }

    private Color randomColor(int min, int max) {
        int bound = max - min;
        return new Color(min + secureRandom.nextInt(bound), min + secureRandom.nextInt(bound), min + secureRandom.nextInt(bound));
    }
}
