package com.ticket.agent.infrastructure.tool;

import com.ticket.agent.application.tool.ToolAuditRecorder;
import com.ticket.api.order.client.OrderClient;
import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.order.dto.OrderItemDTO;
import com.ticket.api.order.dto.OrderTicketDTO;
import com.ticket.api.ticket.client.TicketClient;
import com.ticket.api.ticket.dto.TicketChangeOptionDTO;
import com.ticket.api.ticket.dto.TicketInfoDTO;
import com.ticket.api.ticket.dto.TicketRefundQuoteDTO;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.exception.BusinessException;
import feign.FeignException;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 统一 AGENT 使用的票务只读工具。所有查询都绑定当前 userId，远程服务负责校验票/订单归属；
 * 工具内部不向模型抛异常，失败统一返回中文可转述文本，并记录工具审计。
 */
public class TicketReadTools {

    private static final DateTimeFormatter SHOW_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final TicketClient ticketClient;

    private final OrderClient orderClient;

    private final Long userId;

    private final String chatId;

    private final ToolAuditRecorder toolAuditRecorder;

    public TicketReadTools(TicketClient ticketClient, OrderClient orderClient, Long userId, String chatId,
                           ToolAuditRecorder toolAuditRecorder) {
        this.ticketClient = ticketClient;
        this.orderClient = orderClient;
        this.userId = userId;
        this.chatId = chatId;
        this.toolAuditRecorder = toolAuditRecorder;
    }

    @Tool(name = "getMyTickets", description = "查询当前用户名下的电子票列表（票码、节目、场次、票档、座位、价格、状态）")
    public String getMyTickets() {
        return recordAudit("getMyTickets", this::doGetMyTickets);
    }

    @Tool(name = "getTicketDetail", description = "按票码查询当前用户的一张电子票详情；只能查询自己的票")
    public String getTicketDetail(
            @ToolParam(description = "电子票码，可从 getMyTickets 的返回中获取") String ticketCode) {
        return recordAudit("getTicketDetail", () -> doGetTicketDetail(ticketCode));
    }

    @Tool(name = "getOrderDetail", description = "按订单号查询当前用户的订单详情（节目、金额、状态、票档与购票人）")
    public String getOrderDetail(
            @ToolParam(description = "订单号，例如 ORD-9001-001") String orderNumber) {
        return recordAudit("getOrderDetail", () -> doGetOrderDetail(orderNumber));
    }

    @Tool(name = "getChangeOptions", description = "查询当前用户的某张票还能改签到哪些场次/票档及票价差")
    public String getChangeOptions(
            @ToolParam(description = "电子票码，可从 getMyTickets 的返回中获取") String ticketCode) {
        return recordAudit("getChangeOptions", () -> doGetChangeOptions(ticketCode));
    }

    @Tool(name = "getRefundQuote", description = "计算当前用户的某张票现在退票的手续费率、手续费和预计退款金额；用户询问具体票的手续费/退款金额/到账规则时必须先调用；不执行退票")
    public String getRefundQuote(
            @ToolParam(description = "电子票码，可从 getMyTickets 的返回中获取") String ticketCode) {
        return recordAudit("getRefundQuote", () -> doGetRefundQuote(ticketCode));
    }

    private String recordAudit(String toolName, Supplier<String> action) {
        long start = System.currentTimeMillis();
        try {
            String result = action.get();
            toolAuditRecorder.record(toolName, userId, chatId, System.currentTimeMillis() - start, result, null);
            return result;
        } catch (RuntimeException e) {
            toolAuditRecorder.record(toolName, userId, chatId, System.currentTimeMillis() - start, null, e);
            throw e;
        }
    }

    private String doGetMyTickets() {
        try {
            List<TicketInfoDTO> tickets = Optional.ofNullable(
                            RemoteResults.requireSuccess(ticketClient.listTickets(userId, null, 1, 20))).
                    orElse(List.of());
            if (tickets.isEmpty()) {
                return "当前用户名下暂无电子票。";
            }
            StringBuilder text = new StringBuilder("当前用户名下有 ").append(tickets.size()).append(" 张电子票：");
            for (TicketInfoDTO ticket : tickets) {
                text.append("\n- 票码 ").append(text(ticket.ticketCode()))
                        .append("，").append(text(ticket.programTitle()))
                        .append("，").append(text(ticket.categoryName()))
                        .append("，场次 ").append(formatTime(ticket.showTime()))
                        .append("，座位 ").append(text(ticket.seatInfo()))
                        .append("，票价 ").append(formatAmount(ticket.price())).append(" 元")
                        .append("，状态 ").append(statusDescription(ticket));
            }
            return text.toString();
        } catch (BusinessException e) {
            return "查询电子票失败：" + e.getMessage();
        } catch (FeignException e) {
            return "查询电子票失败：票务服务暂时不可用，请稍后重试。";
        }
    }

    private String doGetTicketDetail(String ticketCode) {
        if (ticketCode == null || ticketCode.isBlank()) {
            return "查询票面详情失败：缺少票码。";
        }
        try {
            TicketInfoDTO ticket = RemoteResults.requireSuccess(
                    ticketClient.getOwnedTicket(ticketCode.trim(), userId));
            if (ticket == null) {
                return "查询票面详情失败：票务服务返回数据为空。";
            }
            return "票面详情：\n" + formatTicket(ticket);
        } catch (BusinessException e) {
            return "查询票面详情失败：" + e.getMessage();
        } catch (FeignException e) {
            return "查询票面详情失败：票务服务暂时不可用，请稍后重试。";
        }
    }

    private String doGetOrderDetail(String orderNumber) {
        if (orderNumber == null || orderNumber.isBlank()) {
            return "查询订单详情失败：缺少订单号。";
        }
        try {
            OrderDTO order = RemoteResults.requireSuccess(orderClient.getOrder(orderNumber.trim()));
            if (order == null) {
                return "查询订单详情失败：订单服务返回数据为空。";
            }
            if (!userId.equals(order.userId())) {
                return "查询订单详情失败：该订单不存在或无权查看。";
            }
            StringBuilder text = new StringBuilder("订单详情：\n")
                    .append("订单号：").append(text(order.orderNumber())).append("\n")
                    .append("节目：").append(text(order.programTitle())).append("\n")
                    .append("场馆：").append(text(order.venueName())).append("\n")
                    .append("场次：").append(formatTime(order.showTime())).append("\n")
                    .append("总金额：").append(formatAmount(order.totalAmount())).append(" 元\n")
                    .append("状态：").append(order.statusDesc() == null
                            ? (order.status() == null ? "未知" : String.valueOf(order.status())) : order.statusDesc());
            if (order.items() != null && !order.items().isEmpty()) {
                text.append("\n票档：");
                for (OrderItemDTO item : order.items()) {
                    text.append("\n- ").append(text(item.categoryName()))
                            .append("，").append(formatAmount(item.price())).append(" 元 × ")
                            .append(item.quantity() == null ? 0 : item.quantity()).append(" 张");
                }
            }
            if (order.tickets() != null && !order.tickets().isEmpty()) {
                text.append("\n购票人：");
                for (OrderTicketDTO ticket : order.tickets()) {
                    text.append("\n- ").append(text(ticket.name()))
                            .append("，座位 ").append(text(ticket.seatInfo()));
                }
            }
            return text.toString();
        } catch (BusinessException e) {
            return "查询订单详情失败：" + e.getMessage();
        } catch (FeignException e) {
            return "查询订单详情失败：订单服务暂时不可用，请稍后重试。";
        }
    }

    private String doGetChangeOptions(String ticketCode) {
        if (ticketCode == null || ticketCode.isBlank()) {
            return "查询改签选项失败：缺少票码。";
        }
        try {
            List<TicketChangeOptionDTO> options = Optional.ofNullable(
                            RemoteResults.requireSuccess(ticketClient.changeOptions(ticketCode.trim(), userId))).
                    orElse(List.of());
            if (options.isEmpty()) {
                return "该票当前没有可改签的场次或票档。";
            }
            StringBuilder text = new StringBuilder("可改签选项：");
            for (TicketChangeOptionDTO option : options) {
                text.append("\n- 场次 ").append(formatTime(option.showTime()))
                        .append("，票档 ").append(text(option.categoryName()))
                        .append("（categoryId=").append(option.categoryId())
                        .append("），票价 ").append(formatAmount(option.price())).append(" 元")
                        .append("，价差 ").append(formatAmount(option.priceDiff())).append(" 元");
            }
            return text.toString();
        } catch (BusinessException e) {
            return "查询改签选项失败：" + e.getMessage();
        } catch (FeignException e) {
            return "查询改签选项失败：票务服务暂时不可用，请稍后重试。";
        }
    }

    private String doGetRefundQuote(String ticketCode) {
        if (ticketCode == null || ticketCode.isBlank()) {
            return "查询退票试算失败：缺少票码。";
        }
        try {
            TicketRefundQuoteDTO quote = RemoteResults.requireSuccess(
                    ticketClient.refundQuote(ticketCode.trim(), userId));
            if (quote == null) {
                return "查询退票试算失败：票务服务返回数据为空。";
            }
            return "退票试算：\n- 手续费率：" + formatRate(quote.feeRate())
                    + "\n- 手续费：" + formatAmount(quote.feeAmount()) + " 元"
                    + "\n- 预计退款：" + formatAmount(quote.refundAmount()) + " 元";
        } catch (BusinessException e) {
            return "查询退票试算失败：" + e.getMessage();
        } catch (FeignException e) {
            return "查询退票试算失败：票务服务暂时不可用，请稍后重试。";
        }
    }

    private String formatTicket(TicketInfoDTO ticket) {
        return "票码：" + text(ticket.ticketCode()) + "\n"
                + "订单号：" + text(ticket.orderNumber()) + "\n"
                + "节目：" + text(ticket.programTitle()) + "\n"
                + "场馆：" + text(ticket.venueName()) + "\n"
                + "场次：" + formatTime(ticket.showTime()) + "\n"
                + "票档：" + text(ticket.categoryName()) + "（categoryId=" + ticket.categoryId() + "）\n"
                + "座位：" + text(ticket.seatInfo()) + "\n"
                + "票价：" + formatAmount(ticket.price()) + " 元\n"
                + "状态：" + statusDescription(ticket) + "\n"
                + "改签次数：" + (ticket.changeCount() == null ? 0 : ticket.changeCount());
    }

    private String statusDescription(TicketInfoDTO ticket) {
        return ticket.statusDescription() == null
                ? (ticket.status() == null ? "未知" : String.valueOf(ticket.status()))
                : ticket.statusDescription();
    }

    private String formatTime(LocalDateTime time) {
        return time == null ? "待定" : SHOW_TIME_FORMATTER.format(time);
    }

    private String formatAmount(BigDecimal amount) {
        return amount == null ? "未知" : amount.stripTrailingZeros().toPlainString();
    }

    private String formatRate(BigDecimal rate) {
        if (rate == null) {
            return "未知";
        }
        return rate.multiply(BigDecimal.valueOf(100)).stripTrailingZeros().toPlainString() + "%";
    }

    private String text(String value) {
        return value == null || value.isBlank() ? "未知" : value;
    }
}
