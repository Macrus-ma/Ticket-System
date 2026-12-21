package com.ticket.trade.service.impl.ticket;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.ticket.trade.rule.ticket.TicketQrSigner;
import com.ticket.trade.service.ticket.TicketQrCodeService;
import javax.imageio.ImageIO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务端生成电子票二维码：内容带 HMAC 签名，PNG 以 Base64 返回，客户端只展示不解析。
 */
@Service
@RequiredArgsConstructor
public class TicketQrCodeServiceImpl implements TicketQrCodeService {

    private static final int QR_SIZE = 320;
    private static final int MAX_CACHED_PNG = 4096;

    private final TicketQrSigner signer;
    // 签名和二维码内容只由票码决定，按内容缓存图片避免重复 ZXing 编码与 Base64；有界避免长期占用内存。
    private final ConcurrentHashMap<String, String> pngCache = new ConcurrentHashMap<>();

    @Override
    public String content(String ticketCode) {
        return signer.sign(ticketCode);
    }

    @Override
    public String pngBase64(String content) {
        String cached = pngCache.get(content);
        if (cached != null) {
            return cached;
        }
        String encoded = generatePngBase64(content);
        if (pngCache.size() < MAX_CACHED_PNG) {
            pngCache.putIfAbsent(content, encoded);
        }
        return encoded;
    }

    private String generatePngBase64(String content) {
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.MARGIN, 1);
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
            BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, QR_SIZE, QR_SIZE, hints);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            ImageIO.write(MatrixToImageWriter.toBufferedImage(matrix), "PNG", output);
            return Base64.getEncoder().encodeToString(output.toByteArray());
        } catch (Exception e) {
            throw new IllegalStateException("生成电子票二维码失败", e);
        }
    }
}
