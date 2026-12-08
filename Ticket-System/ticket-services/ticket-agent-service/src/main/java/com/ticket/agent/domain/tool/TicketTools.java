package com.ticket.agent.domain.tool;

import com.ticket.api.order.client.OrderClient;
import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.api.user.client.UserClient;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.Result;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 贴心助手的本地工具（Spring AI {@code @Tool}）。
 * 按规格放在 domain/tool 下；工具内部不向模型抛异常，统一返回中文可读文本，
 * 这样模型能把失败原因转述给用户，而不是让整轮对话报错。
 */
public class TicketTools {

    private static final DateTimeFormatter SHOW_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ProgramClient programClient;

    private final OrderClient orderClient;

    private final UserClient userClient;

    private final Long userId;

    private final String chatId;

    public TicketTools(ProgramClient programClient, OrderClient orderClient, UserClient userClient,
                       Long userId, String chatId) {
        this.programClient = programClient;
        this.orderClient = orderClient;
        this.userClient = userClient;
        this.userId = userId;
        this.chatId = chatId;
    }

    @Tool(name = "searchPrograms", description = "按城市、关键字或节目类型搜索在售节目，返回最多 5 条精简信息（含 programId）")
    public String searchPrograms(
            @ToolParam(required = false, description = "城市名称，例如：北京") String cityName,
            @ToolParam(required = false, description = "节目关键字，例如：周杰伦、话剧") String keyword,
            @ToolParam(required = false, description = "节目类型，例如：演唱会、音乐会、话剧") String categoryName) {
        try {
            // ticket-api 的 searchPrograms 需要 cityId，但 agent 未依赖 base-data-api，
            // 因此把城市名并入关键字交给节目服务做模糊匹配，必要时由模型再让用户补充城市。
            String searchKeyword = keyword == null || keyword.isBlank()
                    ? (cityName == null ? "" : cityName.trim())
                    : keyword.trim();
            Result<List<ProgramDTO>> result = programClient.searchPrograms(null, searchKeyword, 1, 5);
            if (result == null || !result.isSuccess()) {
                return "节目查询失败：" + (result == null ? "节目服务无响应" : result.message());
            }
            List<ProgramDTO> programs = result.data() == null ? List.of() : result.data();
            if (categoryName != null && !categoryName.isBlank()) {
                String expected = categoryName.trim();
                programs = programs.stream()
                        .filter(program -> program.categoryName() != null && program.categoryName().contains(expected))
                        .toList();
            }
            return formatProgramList(programs);
        } catch (Exception e) {
            return "节目查询失败：节目服务暂时不可用，请稍后重试。";
        }
    }

    @Tool(name = "getProgramDetail", description = "查询单个节目的详情（场馆、开演时间、价格区间、状态）")
    public String getProgramDetail(
            @ToolParam(description = "节目 ID，可从 searchPrograms 的返回中获取") Long programId) {
        if (programId == null) {
            return "查询节目详情失败：缺少节目 ID。";
        }
        try {
            Result<ProgramDTO> result = programClient.getProgram(programId);
            if (result == null || !result.isSuccess() || result.data() == null) {
                return "查询节目详情失败：" + (result == null ? "节目服务无响应" : result.message());
            }
            return formatProgramDetail(result.data());
        } catch (Exception e) {
            return "查询节目详情失败：节目服务暂时不可用，请稍后重试。";
        }
    }

    @Tool(name = "listTicketCategories", description = "查询某个节目的票档列表（价格、总库存、余票、categoryId）")
    public String listTicketCategories(
            @ToolParam(description = "节目 ID") Long programId) {
        if (programId == null) {
            return "查询票档失败：缺少节目 ID。";
        }
        try {
            Result<List<TicketCategoryDTO>> result = programClient.listCategories(programId);
            if (result == null || !result.isSuccess()) {
                return "查询票档失败：" + (result == null ? "节目服务无响应" : result.message());
            }
            List<TicketCategoryDTO> categories = result.data() == null ? List.of() : result.data();
            if (categories.isEmpty()) {
                return "该节目暂无可用票档。";
            }
            StringBuilder builder = new StringBuilder("票档信息：\n");
            for (TicketCategoryDTO category : categories) {
                builder.append("● ").append(category.name())
                        .append("，票价 ").append(formatAmount(category.price())).append(" 元")
                        .append("，余票 ").append(category.remainStock() == null ? 0 : category.remainStock())
                        .append("，categoryId=").append(category.id()).append("\n");
            }
            return builder.toString().trim();
        } catch (Exception e) {
            return "查询票档失败：节目服务暂时不可用，请稍后重试。";
        }
    }

    @Tool(name = "createOrder", description = "为当前用户创建购票订单；需要节目 ID、票档 ID、数量和购票人姓名")
    public String createOrder(
            @ToolParam(description = "节目 ID") Long programId,
            @ToolParam(description = "票档 ID，可从 listTicketCategories 获取") Long categoryId,
            @ToolParam(description = "购买数量，1~6 张") Integer quantity,
            @ToolParam(required = false, description = "购票人姓名；用户只有一个购票人时可省略") String ticketUserName) {
        if (programId == null || categoryId == null) {
            return "下单失败：缺少节目 ID 或票档 ID。";
        }
        int count = quantity == null ? 1 : quantity;
        if (count < 1 || count > 6) {
            return "下单失败：单笔订单数量需在 1~6 张之间。";
        }
        try {
            Result<List<TicketUserDTO>> usersResult = userClient.listTicketUsers(userId);
            if (usersResult == null || !usersResult.isSuccess()) {
                return "下单失败：无法获取购票人信息，请先登录后重试。";
            }
            List<TicketUserDTO> ticketUsers = usersResult.data() == null ? List.of() : usersResult.data();
            if (ticketUsers.isEmpty()) {
                return "下单失败：您还没有购票人信息，请先在「我的购票人」中添加实名信息。";
            }
            TicketUserDTO selected = selectTicketUser(ticketUsers, ticketUserName);
            if (selected == null) {
                return "下单失败：未找到购票人「" + (ticketUserName == null ? "" : ticketUserName)
                        + "」，当前可用购票人：" + ticketUsers.stream().map(TicketUserDTO::name).toList();
            }
            String clientToken = "ai-" + chatId + "-" + System.currentTimeMillis();
            Result<OrderDTO> orderResult = orderClient.createOrder(new OrderCreateCommand(userId, programId, categoryId,
                    count, List.of(selected.id()), clientToken));
            if (orderResult == null || !orderResult.isSuccess() || orderResult.data() == null) {
                return "下单失败：" + (orderResult == null ? "订单服务无响应" : orderResult.message());
            }
            OrderDTO order = orderResult.data();
            return "下单成功！订单号：" + order.orderNumber()
                    + "，节目：" + order.programTitle()
                    + "，金额：" + formatAmount(order.totalAmount()) + " 元"
                    + "，状态：" + (order.statusDesc() == null ? order.status() : order.statusDesc())
                    + "，请在 10 分钟内完成支付。";
        } catch (Exception e) {
            return "下单失败：订单服务暂时不可用，请稍后重试。";
        }
    }

    @Tool(name = "getLatestOrder", description = "查询当前用户最近一笔订单的状态与金额")
    public String getLatestOrder() {
        try {
            Result<OrderDTO> result = orderClient.getLatestOrder(userId);
            if (result == null || !result.isSuccess() || result.data() == null) {
                return "查询订单失败：" + (result == null ? "订单服务无响应" : result.message());
            }
            OrderDTO order = result.data();
            StringBuilder builder = new StringBuilder("最近一笔订单：\n")
                    .append("● 订单号：").append(order.orderNumber()).append("\n")
                    .append("● 节目：").append(order.programTitle()).append("\n")
                    .append("● 金额：").append(formatAmount(order.totalAmount())).append(" 元\n")
                    .append("● 状态：").append(order.statusDesc() == null ? order.status() : order.statusDesc())
                    .append("\n")
                    .append("● 下单时间：").append(formatTime(order.createTime()));
            return builder.toString();
        } catch (Exception e) {
            return "查询订单失败：订单服务暂时不可用，请稍后重试。";
        }
    }

    private TicketUserDTO selectTicketUser(List<TicketUserDTO> ticketUsers, String ticketUserName) {
        if (ticketUserName == null || ticketUserName.isBlank()) {
            return ticketUsers.size() == 1 ? ticketUsers.get(0) : null;
        }
        String expected = ticketUserName.trim();
        return ticketUsers.stream()
                .filter(user -> user.name() != null && user.name().equals(expected))
                .findFirst()
                .orElseGet(() -> ticketUsers.stream()
                        .filter(user -> user.name() != null && user.name().contains(expected))
                        .findFirst()
                        .orElse(null));
    }

    private String formatProgramList(List<ProgramDTO> programs) {
        if (programs.isEmpty()) {
            return "未找到符合条件的在售节目，可以换个城市或关键字再试。";
        }
        StringBuilder builder = new StringBuilder("为您找到以下节目：\n");
        for (ProgramDTO program : programs) {
            builder.append("● ").append(program.title())
                    .append("（").append(program.cityName() == null ? "未知城市" : program.cityName())
                    .append(" ").append(program.venueName() == null ? "" : program.venueName()).append("）")
                    .append("，开演时间 ").append(formatTime(program.showTime()))
                    .append("，票价 ").append(formatAmount(program.minPrice())).append("~")
                    .append(formatAmount(program.maxPrice())).append(" 元")
                    .append("，programId=").append(program.id()).append("\n");
        }
        return builder.toString().trim();
    }

    private String formatProgramDetail(ProgramDTO program) {
        return "节目详情：\n"
                + "● 名称：" + program.title() + "\n"
                + "● 城市/场馆：" + (program.cityName() == null ? "未知" : program.cityName())
                + " " + (program.venueName() == null ? "" : program.venueName()) + "\n"
                + "● 开演时间：" + formatTime(program.showTime()) + "\n"
                + "● 票价区间：" + formatAmount(program.minPrice()) + "~" + formatAmount(program.maxPrice()) + " 元\n"
                + "● 状态：" + (program.status() == null ? "未知" : program.status())
                + "（programId=" + program.id() + "）";
    }

    private String formatAmount(BigDecimal amount) {
        return amount == null ? "0" : amount.stripTrailingZeros().toPlainString();
    }

    private String formatTime(LocalDateTime time) {
        return time == null ? "待定" : time.format(SHOW_TIME_FORMATTER);
    }
}
