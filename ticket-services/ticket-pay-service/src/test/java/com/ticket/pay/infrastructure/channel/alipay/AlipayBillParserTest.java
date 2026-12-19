package com.ticket.pay.infrastructure.channel.alipay;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.ticket.pay.domain.channel.ChannelBillRecord;
import com.ticket.pay.domain.channel.ChannelBillUnavailableException;
import com.ticket.pay.infrastructure.config.AlipayProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.security.KeyPairGenerator;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AlipayBillParserTest {

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("解析 GBK 业务明细账单：跳过注释与汇总文件，按表头识别支付和退款行")
    void parsesGbkTradeBill() throws Exception {
        String csv = String.join("\n",
                "#支付宝业务明细查询",
                "#账号:[test@example.test]",
                "#起始日期:[2026-12-19 00:00:00] 终止日期:[2026-12-19 23:59:59]",
                "#----业务明细列表----",
                "商户订单号,支付宝交易号,业务类型,商品名称,完成时间,订单金额（元）,退款批次号/请求号,备注",
                "P1001,202612190001,交易,票务订单,2026-12-19 10:00:00,100.00,,正常支付",
                "P1001,202612190001,退款,票务订单,2026-12-19 12:00:00,-30.50,R1001,部分退款",
                "P1002,202612190002,交易,票务订单,2026-12-19 13:00:00,\"1,000.00\",,含逗号金额",
                "#业务明细列表结束",
                "#交易合计：2笔");
        byte[] zip = zip("20261219_业务明细.csv", csv, "#汇总\n");

        List<ChannelBillRecord> records = AlipayBillParser.parse(zip);

        assertThat(records).hasSize(3);
        assertThat(records.get(0).type()).isEqualTo(ChannelBillRecord.Type.PAYMENT);
        assertThat(records.get(0).outTradeNo()).isEqualTo("P1001");
        assertThat(records.get(0).tradeNo()).isEqualTo("202612190001");
        assertThat(records.get(0).amount()).isEqualByComparingTo("100.00");
        assertThat(records.get(0).tradeTime()).isEqualTo("2026-12-19T10:00:00");
        assertThat(records.get(1).type()).isEqualTo(ChannelBillRecord.Type.REFUND);
        assertThat(records.get(1).amount()).isEqualByComparingTo("30.50");
        assertThat(records.get(1).refundRequestNo()).isEqualTo("R1001");
        assertThat(records.get(2).amount()).isEqualByComparingTo("1000.00");
    }

    @Test
    @DisplayName("表头列顺序变化时仍能解析，缺少必要列时拒绝账单")
    void parsesReorderedHeaderAndRejectsMissingHeader() {
        String reordered = "交易时间,支付宝交易号,业务类型,商户订单号,订单金额（元）\n"
                + "2026-12-19 10:00:00,T1,交易,P2001,20.00\n";
        List<ChannelBillRecord> records = AlipayBillParser.parseCsv(
                "\n" + reordered);
        assertThat(records).hasSize(1);
        assertThat(records.getFirst().outTradeNo()).isEqualTo("P2001");

        assertThatThrownBy(() -> AlipayBillParser.parseCsv("商户订单号,备注\nP1,x\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("必要表头");
    }

    @Test
    @DisplayName("账单提供者解析压缩包；无明细或下载异常时抛出不可用异常")
    void providerReportsUnavailableWhenNoRecords() throws Exception {
        byte[] zip = zip("20261219_业务明细.csv",
                "商户订单号,支付宝交易号,业务类型,订单金额（元）\nP1,T1,交易,10.00\n", "");
        AlipayBillProvider provider = new AlipayBillProvider(stubClient(zip));
        assertThat(provider.fetch(LocalDate.of(2026, 12, 19)))
                .extracting(ChannelBillRecord::outTradeNo).containsExactly("P1");

        byte[] empty = zip("20261219_业务明细.csv", "商户订单号,支付宝交易号,业务类型,订单金额（元）\n", "");
        AlipayBillProvider emptyProvider = new AlipayBillProvider(stubClient(empty));
        assertThatThrownBy(() -> emptyProvider.fetch(LocalDate.of(2026, 12, 19)))
                .isInstanceOf(ChannelBillUnavailableException.class)
                .hasMessageContaining("没有业务明细");
    }

    @Test
    @DisplayName("账单下载超过配置上限时拒绝读取")
    void rejectsOversizedBillDownload() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/bill.zip", exchange -> {
            byte[] content = "0123456789".getBytes(Charset.defaultCharset());
            exchange.sendResponseHeaders(200, content.length);
            exchange.getResponseBody().write(content);
            exchange.close();
        });
        server.start();
        AlipayProperties properties = testProperties();
        properties.setBillMaxBytes(5);
        AlipayClient client = new AlipayClient(properties, new ObjectMapper());
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/bill.zip";

        assertThatThrownBy(() -> client.downloadBill(url))
                .hasMessageContaining("超过大小限制");
    }

    private AlipayClient stubClient(byte[] zip) throws Exception {
        return new AlipayClient(testProperties(), new ObjectMapper()) {
            @Override
            public String queryBillDownloadUrl(String billDate) {
                return "https://example.test/bill.zip";
            }

            @Override
            public byte[] downloadBill(String downloadUrl) {
                return zip;
            }
        };
    }

    private AlipayProperties testProperties() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var keyPair = generator.generateKeyPair();
        AlipayProperties properties = new AlipayProperties();
        properties.setEnabled(true);
        properties.setAppId("2026121900000001");
        properties.setPrivateKey(Base64.getEncoder().encodeToString(keyPair.getPrivate().getEncoded()));
        properties.setAlipayPublicKey(Base64.getEncoder().encodeToString(keyPair.getPublic().getEncoded()));
        properties.setGatewayUrl("https://example.test/gateway.do");
        properties.setNotifyUrl("https://example.test/notify");
        properties.setReturnUrl("https://example.test/return");
        return properties;
    }

    private byte[] zip(String detailName, String detailCsv, String summaryCsv) throws IOException {
        Charset gbk = Charset.forName("GBK");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes, gbk)) {
            zip.putNextEntry(new ZipEntry("20261219_" + detailName));
            zip.write(detailCsv.getBytes(gbk));
            zip.closeEntry();
            if (!summaryCsv.isBlank()) {
                zip.putNextEntry(new ZipEntry("20261219_业务明细(汇总).csv"));
                zip.write(summaryCsv.getBytes(gbk));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
