package com.ticket.pay.infrastructure.channel.alipay;

import com.ticket.pay.domain.channel.ChannelBillRecord;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 支付宝交易账单解析：zip 内为 GBK 编码的“业务明细.csv”，前几行和结尾是 # 注释，
 * 表头列顺序可能变化，因此按表头名称定位字段，不依赖固定行号/列号。
 */
final class AlipayBillParser {

    private static final DateTimeFormatter TRADE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private AlipayBillParser() {
    }

    static List<ChannelBillRecord> parse(byte[] zipBytes) {
        try {
            List<String> csvFiles = readDetailCsvFiles(zipBytes, Charset.forName("GBK"));
            if (csvFiles.isEmpty()) {
                csvFiles = readDetailCsvFiles(zipBytes, StandardCharsets.UTF_8);
            }
            if (csvFiles.isEmpty()) {
                throw new IllegalArgumentException("支付宝账单压缩包中没有业务明细文件");
            }
            List<ChannelBillRecord> records = new ArrayList<>();
            for (String csv : csvFiles) {
                records.addAll(parseCsv(csv));
            }
            return records;
        } catch (IOException e) {
            throw new IllegalArgumentException("支付宝账单解压失败：" + e.getMessage(), e);
        }
    }

    static List<ChannelBillRecord> parseCsv(String csv) {
        List<List<String>> rows = splitCsv(csv);
        int headerRowIndex = -1;
        int outTradeNoColumn = -1;
        int tradeNoColumn = -1;
        int bizTypeColumn = -1;
        int amountColumn = -1;
        int refundRequestColumn = -1;
        int tradeTimeColumn = -1;
        for (int i = 0; i < rows.size(); i++) {
            List<String> row = rows.get(i);
            if (row.isEmpty() || row.getFirst().trim().startsWith("#")) {
                continue;
            }
            int candidate = indexOfHeader(row, "商户订单号", "商家订单号");
            if (candidate >= 0) {
                headerRowIndex = i;
                outTradeNoColumn = candidate;
                tradeNoColumn = indexOfHeader(row, "支付宝交易号");
                bizTypeColumn = indexOfHeader(row, "业务类型");
                amountColumn = indexOfHeader(row, "订单金额", "金额（元）", "金额(元)");
                refundRequestColumn = indexOfHeader(row, "退款批次号", "请求号");
                tradeTimeColumn = indexOfHeader(row, "完成时间", "创建时间");
                break;
            }
        }
        if (headerRowIndex < 0 || outTradeNoColumn < 0 || bizTypeColumn < 0 || amountColumn < 0) {
            throw new IllegalArgumentException("支付宝账单缺少必要表头列");
        }
        List<ChannelBillRecord> records = new ArrayList<>();
        for (int i = headerRowIndex + 1; i < rows.size(); i++) {
            List<String> row = rows.get(i);
            if (row.isEmpty() || row.getFirst().trim().isBlank() || row.getFirst().trim().startsWith("#")) {
                continue;
            }
            String bizType = value(row, bizTypeColumn);
            ChannelBillRecord.Type type = resolveType(bizType);
            if (type == null) {
                continue;
            }
            String outTradeNo = value(row, outTradeNoColumn);
            String amountText = value(row, amountColumn);
            if (outTradeNo.isBlank() || amountText.isBlank()) {
                throw new IllegalArgumentException("支付宝账单明细缺少商户订单号或金额");
            }
            BigDecimal amount;
            try {
                amount = new BigDecimal(amountText.replace(",", "").replace("￥", "").trim()).abs();
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("支付宝账单金额格式错误：" + amountText, e);
            }
            records.add(new ChannelBillRecord(
                    type,
                    outTradeNo,
                    blankToNull(value(row, tradeNoColumn)),
                    amount,
                    type == ChannelBillRecord.Type.REFUND
                            ? blankToNull(value(row, refundRequestColumn)) : null,
                    parseTime(blankToNull(value(row, tradeTimeColumn)))));
        }
        return records;
    }

    private static List<String> readDetailCsvFiles(byte[] zipBytes, Charset charset) throws IOException {
        List<String> csvFiles = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes), charset)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if (!name.contains("业务明细") || name.contains("汇总")) {
                    continue;
                }
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                zip.transferTo(bytes);
                csvFiles.add(decodeText(bytes.toByteArray()));
            }
        }
        return csvFiles;
    }

    private static String decodeText(byte[] bytes) {
        String utf8 = decodeStrict(bytes, StandardCharsets.UTF_8);
        return utf8 != null ? utf8 : new String(bytes, Charset.forName("GBK"));
    }

    private static String decodeStrict(byte[] bytes, Charset charset) {
        try {
            return charset.newDecoder().
                    onMalformedInput(CodingErrorAction.REPORT).
                    onUnmappableCharacter(CodingErrorAction.REPORT).
                    decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static List<List<String>> splitCsv(String csv) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < csv.length(); i++) {
            char current = csv.charAt(i);
            if (quoted) {
                if (current == '"') {
                    if (i + 1 < csv.length() && csv.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    field.append(current);
                }
            } else if (current == '"') {
                quoted = true;
            } else if (current == ',') {
                row.add(field.toString());
                field.setLength(0);
            } else if (current == '\n') {
                row.add(field.toString());
                field.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
            } else if (current != '\r') {
                field.append(current);
            }
        }
        if (!field.isEmpty() || !row.isEmpty()) {
            row.add(field.toString());
            rows.add(row);
        }
        return rows;
    }

    private static int indexOfHeader(List<String> row, String... candidates) {
        for (int i = 0; i < row.size(); i++) {
            String header = row.get(i).trim();
            for (String candidate : candidates) {
                if (header.equals(candidate) || header.contains(candidate)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static ChannelBillRecord.Type resolveType(String bizType) {
        if (bizType == null) {
            return null;
        }
        if (bizType.contains("退款")) {
            return ChannelBillRecord.Type.REFUND;
        }
        if (bizType.contains("交易") || bizType.contains("支付")) {
            return ChannelBillRecord.Type.PAYMENT;
        }
        return null;
    }

    private static String value(List<String> row, int column) {
        if (column < 0 || column >= row.size()) {
            return "";
        }
        String value = row.get(column);
        return value == null ? "" : value.trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static LocalDateTime parseTime(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(text.trim(), TRADE_TIME);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
