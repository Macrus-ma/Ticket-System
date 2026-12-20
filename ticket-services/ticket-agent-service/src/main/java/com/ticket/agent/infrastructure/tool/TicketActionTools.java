package com.ticket.agent.infrastructure.tool;

import com.ticket.agent.application.tool.ToolAuditRecorder;
import com.ticket.api.ticket.client.TicketClient;
import com.ticket.api.ticket.dto.TicketChangeCommandDTO;
import com.ticket.api.ticket.dto.TicketChangeOptionDTO;
import com.ticket.api.ticket.dto.TicketChangeResultDTO;
import com.ticket.api.ticket.dto.TicketInfoDTO;
import com.ticket.api.ticket.dto.TicketRefundQuoteDTO;
import com.ticket.api.ticket.dto.TicketRefundResultDTO;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.exception.BusinessException;
import feign.FeignException;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

/**
 * 统一 AGENT 的写工具（改签、退票）。两个工具都标注 requiresConfirmation，由 Spring AI 确认机制暂停；
 * previewXxx 供确认卡片生成摘要并做只读预校验，真正执行仍在用户批准后由工具管理器调用。
 */
public class TicketActionTools {

    private static final DateTimeFormatter SHOW_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final TicketClient ticketClient;

    private final Long userId;

    private final String chatId;

    private final ToolAuditRecorder toolAuditRecorder;

    public TicketActionTools(TicketClient ticketClient, Long userId, String chatId,
                             ToolAuditRecorder toolAuditRecorder) {
        this.ticketClient = ticketClient;
        this.userId = userId;
        this.chatId = chatId;
        this.toolAuditRecorder = toolAuditRecorder;
    }

    @Tool(name = "changeTicket", requiresConfirmation = true,
            description = "将当前用户的一张电子票改签到同节目的其他场次/票档；每票仅可改签一次，改签前必须向用户确认。"
                    + "可先调用 getChangeOptions 获取目标场次和票档；目标票档可改签时若未传场次，会按票档匹配唯一场次。")
    public String changeTicket(
            @ToolParam(description = "要改签的电子票码") String ticketCode,
            @ToolParam(description = "目标票档 ID，可从 getChangeOptions 获取") Long toCategoryId,
            @ToolParam(required = false, description = "目标场次 ID，可从 getChangeOptions 获取；不传时按票档匹配") Long toShowTimeId,
            @ToolParam(required = false, description = "目标座位号，多个用逗号分隔；不传沿用当前座位") String toSeatNos,
            @ToolParam(required = false, description = "补款渠道，可省略") String channel) {
        return recordAudit("changeTicket", () ->
                doChangeTicket(ticketCode, toCategoryId, toShowTimeId, toSeatNos, channel));
    }

    @Tool(name = "refundTicket", requiresConfirmation = true,
            description = "为当前用户退掉一张电子票；退票前必须向用户确认，不能跳过确认。")
    public String refundTicket(
            @ToolParam(description = "要退票的电子票码") String ticketCode) {
        return recordAudit("refundTicket", () -> doRefundTicket(ticketCode));
    }

    public ActionPreview previewChangeTicket(String ticketCode, Long toCategoryId, Long toShowTimeId) {
        try {
            TicketInfoDTO ticket = requireTicket(ticketCode);
            TicketChangeOptionDTO option = resolveOption(ticketCode, toCategoryId, toShowTimeId);
            return new ActionPreview(ticket.programTitle(), option.categoryName(), 1,
                    List.of(text(ticket.holderName())), option.price(), option.priceDiff(), null);
        } catch (BusinessException e) {
            return ActionPreview.failed(e.getMessage());
        } catch (FeignException e) {
            return ActionPreview.failed("票务服务暂时不可用，请稍后重试。");
        }
    }

    public ActionPreview previewRefundTicket(String ticketCode) {
        try {
            TicketInfoDTO ticket = requireTicket(ticketCode);
            TicketRefundQuoteDTO quote = RemoteResults.requireSuccess(ticketClient.refundQuote(
                    ticketCode.trim(), userId));
            return new ActionPreview(ticket.programTitle(), ticket.categoryName(), 1,
                    List.of(text(ticket.holderName())), ticket.price(), quote.refundAmount(), null);
        } catch (BusinessException e) {
            return ActionPreview.failed(e.getMessage());
        } catch (FeignException e) {
            return ActionPreview.failed("票务服务暂时不可用，请稍后重试。");
        }
    }

    private String doChangeTicket(String ticketCode, Long toCategoryId, Long toShowTimeId,
                                  String toSeatNos, String channel) {
        if (ticketCode == null || ticketCode.isBlank()) {
            return "改签失败：缺少票码。";
        }
        try {
            TicketChangeOptionDTO option = resolveOption(ticketCode, toCategoryId, toShowTimeId);
            TicketChangeResultDTO result = RemoteResults.requireSuccess(ticketClient.changeTicket(
                    ticketCode.trim(), userId, new TicketChangeCommandDTO(option.showTimeId(),
                            option.categoryId(), parseSeats(toSeatNos),
                            channel == null || channel.isBlank() ? "AGENT" : channel.trim())));
            if (result == null) {
                return "改签失败：票务服务返回数据为空。";
            }
            StringBuilder text = new StringBuilder("改签申请已提交：\n")
                    .append("改签单号：").append(text(result.changeNo())).append("\n")
                    .append("票码：").append(text(result.ticketCode())).append("\n")
                    .append("状态：").append(text(result.statusDescription())).append("\n")
                    .append("原场次：").append(formatTime(result.fromShowTime())).append("\n")
                    .append("目标场次：").append(formatTime(result.toShowTime())).append("\n")
                    .append("原票档：").append(text(result.fromCategoryName())).append("\n")
                    .append("目标票档：").append(text(result.toCategoryName())).append("\n")
                    .append("价差：").append(formatAmount(result.priceDiff())).append(" 元");
            if (result.payUrl() != null && !result.payUrl().isBlank()) {
                text.append("\n请在 ").append(formatTime(result.payExpireAt()))
                        .append(" 前完成补款，支付链接：").append(result.payUrl());
            }
            return text.toString();
        } catch (BusinessException e) {
            return "改签失败：" + e.getMessage();
        } catch (FeignException e) {
            return "改签失败：票务服务暂时不可用，请稍后重试。";
        }
    }

    private String doRefundTicket(String ticketCode) {
        if (ticketCode == null || ticketCode.isBlank()) {
            return "退票失败：缺少票码。";
        }
        try {
            TicketRefundResultDTO result = RemoteResults.requireSuccess(
                    ticketClient.refundTicket(ticketCode.trim(), userId));
            if (result == null) {
                return "退票失败：票务服务返回数据为空。";
            }
            return "退票申请已提交：\n退票单号：" + text(result.refundNo())
                    + "\n票码：" + text(result.ticketCode())
                    + "\n状态：" + text(result.statusDescription())
                    + "\n手续费：" + formatAmount(result.feeAmount()) + " 元"
                    + "\n预计退款：" + formatAmount(result.refundAmount()) + " 元";
        } catch (BusinessException e) {
            return "退票失败：" + e.getMessage();
        } catch (FeignException e) {
            return "退票失败：票务服务暂时不可用，请稍后重试。";
        }
    }

    private TicketInfoDTO requireTicket(String ticketCode) {
        if (ticketCode == null || ticketCode.isBlank()) {
            throw new BusinessException(com.ticket.common.core.api.ResultCode.PARAM_INVALID, "缺少票码");
        }
        TicketInfoDTO ticket = RemoteResults.requireSuccess(ticketClient.getOwnedTicket(ticketCode.trim(), userId));
        if (ticket == null) {
            throw new BusinessException(com.ticket.common.core.api.ResultCode.NOT_FOUND, "票务服务返回数据为空");
        }
        return ticket;
    }

    private TicketChangeOptionDTO resolveOption(String ticketCode, Long toCategoryId, Long toShowTimeId) {
        List<TicketChangeOptionDTO> options = RemoteResults.requireSuccess(
                ticketClient.changeOptions(ticketCode.trim(), userId));
        if (options == null || options.isEmpty()) {
            throw new BusinessException(com.ticket.common.core.api.ResultCode.PARAM_ERROR, "该票当前没有可改签的场次或票档");
        }
        List<TicketChangeOptionDTO> matched = options.stream().
                filter(option -> (toShowTimeId == null || toShowTimeId.equals(option.showTimeId()))
                        && (toCategoryId == null || toCategoryId.equals(option.categoryId()))).
                toList();
        if (matched.isEmpty()) {
            throw new BusinessException(com.ticket.common.core.api.ResultCode.PARAM_ERROR, "没有匹配的改签场次或票档");
        }
        if (matched.size() > 1) {
            throw new BusinessException(com.ticket.common.core.api.ResultCode.PARAM_ERROR,
                    "存在多个可改签场次，请补充目标场次 ID");
        }
        return matched.get(0);
    }

    private List<String> parseSeats(String seats) {
        if (seats == null || seats.isBlank()) {
            return null;
        }
        return Arrays.stream(seats.split("[,，]")).map(String::trim).filter(s -> !s.isEmpty()).toList();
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

    private String formatTime(LocalDateTime time) {
        return time == null ? "待定" : SHOW_TIME_FORMATTER.format(time);
    }

    private String formatAmount(BigDecimal amount) {
        return amount == null ? "未知" : amount.stripTrailingZeros().toPlainString();
    }

    private String text(String value) {
        return value == null || value.isBlank() ? "未知" : value;
    }

    /**
     * 确认卡片摘要所需的只读预校验结果；error 非空表示不允许发起确认。
     */
    public record ActionPreview(String programTitle, String categoryName, Integer quantity, List<String> buyerNames,
                                BigDecimal unitPrice, BigDecimal totalAmount, String error) {

        public boolean ok() {
            return error == null || error.isBlank();
        }

        public static ActionPreview failed(String error) {
            return new ActionPreview(null, null, null, List.of(), null, null, error);
        }
    }
}
