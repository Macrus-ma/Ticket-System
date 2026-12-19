package com.ticket.pay.domain.channel;

import java.time.LocalDate;
import java.util.List;

/**
 * 渠道日账单提供者。按自然日返回交易/退款流水；没有可用账单时抛
 * {@link ChannelBillUnavailableException} 由对账任务降级。
 */
public interface ChannelBillProvider {

    String channelCode();

    List<ChannelBillRecord> fetch(LocalDate billDate);
}
