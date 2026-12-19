package com.ticket.pay.infrastructure.channel.alipay;

import com.ticket.pay.domain.channel.ChannelBillProvider;
import com.ticket.pay.domain.channel.ChannelBillRecord;
import com.ticket.pay.domain.channel.ChannelBillUnavailableException;
import com.ticket.pay.infrastructure.channel.AlipayPaymentChannel;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 支付宝交易账单提供者：查询下载地址、立即下载、解析业务明细。
 * 沙箱/无账单/下载或解析失败统一抛不可用异常，由对账服务降级为逐笔查单。
 */
@Component
@ConditionalOnProperty(prefix = "ticket.pay.alipay", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class AlipayBillProvider implements ChannelBillProvider {

    private static final DateTimeFormatter BILL_DATE = DateTimeFormatter.ISO_LOCAL_DATE;

    private final AlipayClient client;

    @Override
    public String channelCode() {
        return AlipayPaymentChannel.CHANNEL_CODE;
    }

    @Override
    public List<ChannelBillRecord> fetch(LocalDate billDate) {
        try {
            String url = client.queryBillDownloadUrl(BILL_DATE.format(billDate));
            byte[] zip = client.downloadBill(url);
            List<ChannelBillRecord> records = AlipayBillParser.parse(zip);
            if (records.isEmpty()) {
                throw new ChannelBillUnavailableException("支付宝账单没有业务明细");
            }
            return records;
        } catch (ChannelBillUnavailableException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ChannelBillUnavailableException("支付宝账单不可用：" + e.getMessage(), e);
        }
    }
}
