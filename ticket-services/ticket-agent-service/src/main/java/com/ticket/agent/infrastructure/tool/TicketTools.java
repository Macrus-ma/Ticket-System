package com.ticket.agent.infrastructure.tool;

import com.ticket.agent.application.tool.ToolAuditRecorder;
import com.ticket.agent.application.OrderIdempotencyService;
import com.ticket.agent.application.OrderIdempotencyUnavailableException;
import com.ticket.agent.domain.tool.TicketUserSelection;
import com.ticket.api.order.client.OrderClient;
import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.order.dto.OrderDTO;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.ShowTimeDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.api.user.client.UserClient;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import feign.FeignException;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 贴心助手的本地工具（Spring AI {@code @Tool}）。
 * 工具属于 Spring AI 与 Feign 适配层，放在 infrastructure/tool；工具内部不向模型抛异常，统一返回中文可读文本，
 * 这样模型能把失败原因转述给用户，而不是让整轮对话报错。
 * <p>
 * 每个 {@code @Tool} 方法都包了一层 {@link ToolAuditRecorder}：工具是模型能触发的最有副作用的动作
 * （尤其 createOrder），必须能回答“谁、在哪个会话、什么时候调了什么、花多久、成没成”。
 * 注解必须留在这些 public 方法上，Spring AI 才能扫描到；真正的业务逻辑放 private doXxx，
 * 方便审计逻辑统一入口而不侵入业务代码。
 * </p>
 */
public class TicketTools {

    private static final Logger log = LoggerFactory.getLogger(TicketTools.class);

    private static final DateTimeFormatter SHOW_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ProgramClient programClient;

    private final OrderClient orderClient;

    private final UserClient userClient;

    private final Long userId;

    private final String chatId;

    private final ToolAuditRecorder toolAuditRecorder;

    private final OrderIdempotencyService orderIdempotencyService;

    public TicketTools(ProgramClient programClient, OrderClient orderClient, UserClient userClient,
                       Long userId, String chatId, ToolAuditRecorder toolAuditRecorder,
                       OrderIdempotencyService orderIdempotencyService) {
        this.programClient = programClient;
        this.orderClient = orderClient;
        this.userClient = userClient;
        this.userId = userId;
        this.chatId = chatId;
        this.toolAuditRecorder = toolAuditRecorder;
        this.orderIdempotencyService = orderIdempotencyService;
    }

    @Tool(name = "searchPrograms", description = "按城市、关键字或节目类型搜索在售节目，返回最多 5 条精简信息（含 programId）")
    public String searchPrograms(
            @ToolParam(required = false, description = "城市名称，例如：北京") String cityName,
            @ToolParam(required = false, description = "节目关键字，例如：周杰伦、话剧") String keyword,
            @ToolParam(required = false, description = "节目类型，例如：演唱会、音乐会、话剧") String categoryName) {
        return recordAudit("searchPrograms", () -> doSearchPrograms(cityName, keyword, categoryName));
    }

    @Tool(name = "getProgramDetail", description = "查询单个节目的详情（场馆、开演时间、价格区间、状态）")
    public String getProgramDetail(
            @ToolParam(description = "节目 ID，可从 searchPrograms 的返回中获取") Long programId) {
        return recordAudit("getProgramDetail", () -> doGetProgramDetail(programId));
    }

    @Tool(name = "listTicketCategories", description = "查询某个节目的票档列表（价格、总库存、余票、categoryId）")
    public String listTicketCategories(
            @ToolParam(description = "节目 ID") Long programId) {
        return recordAudit("listTicketCategories", () -> doListTicketCategories(programId));
    }

    @Tool(name = "createOrder", requiresConfirmation = true,
            description = "为当前用户创建购票订单；需要节目 ID、票档 ID、数量和购票人姓名。"
                    + "同一会话相同购票参数默认复用同一幂等请求；只有用户明确要求“再买一单”时才传 newOrder=true。"
                    + "返回“结果未知”时不要重复调用本工具，先调用 getLatestOrder 或让用户到订单页核对。")
    public String createOrder(
            @ToolParam(description = "节目 ID") Long programId,
            @ToolParam(description = "票档 ID，可从 listTicketCategories 获取") Long categoryId,
            @ToolParam(description = "购买数量，1~6 张") Integer quantity,
            @ToolParam(required = false, description = "每张票一位实名购票人，多个完整姓名用逗号分隔。仅有一位购票人且买一张时可省略") String ticketUserName,
            @ToolParam(required = false, description = "用户明确要求再下一单时传 true；隔轮追问、重复提交、重试都不要传") Boolean newOrder) {
        return recordAudit("createOrder", () ->
                doCreateOrder(programId, categoryId, quantity, ticketUserName, Boolean.TRUE.equals(newOrder)));
    }

    /** 兼容直接调用方（评估测试/旧代码），等价于 newOrder=false。 */
    public String createOrder(Long programId, Long categoryId, Integer quantity, String ticketUserName) {
        return createOrder(programId, categoryId, quantity, ticketUserName, false);
    }

    /**
     * 写操作确认前的只读预校验：复用与真实下单完全相同的购票人/票档解析，只额外查询节目标题用于展示。
     * 不创建订单、不占用库存、不写审计；失败原因返回给确认流程由用户转述或结束本次流程。
     */
    public OrderPreview previewCreateOrder(Long programId, Long categoryId, Integer quantity, String ticketUserName) {
        try {
            PreparedBooking booking = prepareBooking(programId, categoryId, quantity, ticketUserName);
            int count = quantity == null ? 1 : quantity;
            BigDecimal price = Objects.requireNonNullElse(booking.category().price(), BigDecimal.ZERO);
            return new OrderPreview(null, programTitle(programId), booking.category().name(), count,
                    booking.buyerNames(), price, price.multiply(BigDecimal.valueOf(count)));
        } catch (BusinessException e) {
            return OrderPreview.failed(e.getMessage());
        } catch (FeignException e) {
            return OrderPreview.failed("节目/购票人服务暂时不可用，请稍后重试。");
        }
    }

    @Tool(name = "getLatestOrder", description = "查询当前用户最近一笔订单的状态与金额")
    public String getLatestOrder() {
        return recordAudit("getLatestOrder", this::doGetLatestOrder);
    }

    /**
     * 工具调用的统一审计入口：无论成功、业务失败还是异常都记一条，且审计异常不影响返回值。
     * 工具约定不抛异常，所以这里只兜底框架层的 RuntimeException。
     */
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

    private String doSearchPrograms(String cityName, String keyword, String categoryName) {
        try {
            // ticket-api 的 searchPrograms 需要 cityId，但 agent 未依赖 base-data-api，
            // 因此把城市名并入关键字交给节目服务做模糊匹配，必要时由模型再让用户补充城市。
            String searchKeyword = keyword == null || keyword.isBlank()
                    ? (cityName == null ? "" : cityName.trim())
                    : keyword.trim();
            List<ProgramDTO> programs = Optional.ofNullable(
                            RemoteResults.requireSuccess(programClient.searchPrograms(null, searchKeyword, 1, 5))).
                    orElse(List.of());
            if (categoryName != null && !categoryName.isBlank()) {
                String expected = categoryName.trim();
                programs = programs.stream().
                        filter(program -> program.categoryName() != null && program.categoryName().contains(expected)).
                        toList();
            }
            return formatProgramList(programs);
        } catch (BusinessException e) {
            // 节目服务返回业务失败码：翻译成模型可转述的中文，不让整轮对话中断
            return "节目查询失败：" + e.getMessage();
        } catch (FeignException e) {
            // Feign 传输层异常（服务不可达/超时/5xx）：工具约定不向模型抛异常，降级为中文提示
            return "节目查询失败：节目服务暂时不可用，请稍后重试。";
        }
    }

    private String doGetProgramDetail(Long programId) {
        if (programId == null) {
            return "查询节目详情失败：缺少节目 ID。";
        }
        try {
            return Optional.ofNullable(RemoteResults.requireSuccess(programClient.getProgram(programId))).
                    map(this::formatProgramDetail).
                    orElse("查询节目详情失败：节目服务返回数据为空。");
        } catch (BusinessException e) {
            return "查询节目详情失败：" + e.getMessage();
        } catch (FeignException e) {
            return "查询节目详情失败：节目服务暂时不可用，请稍后重试。";
        }
    }

    private String doListTicketCategories(Long programId) {
        if (programId == null) {
            return "查询票档失败：缺少节目 ID。";
        }
        try {
            List<TicketCategoryDTO> categories = Optional.ofNullable(
                            RemoteResults.requireSuccess(programClient.listCategories(programId))).
                    orElse(List.of());
            if (categories.isEmpty()) {
                return "该节目暂无可用票档。";
            }
            // 场次只是票档行的展示增强：查询失败时降级为「待定」，不让整个票档查询失败
            Map<Long, LocalDateTime> openShows = Optional.ofNullable(programClient.listShowTimes(programId)).
                    filter(Result::isSuccess).
                    map(Result::data).
                    filter(Objects::nonNull).
                    map(times -> times.stream().collect(Collectors.toMap(ShowTimeDTO::id, ShowTimeDTO::showTime))).
                    orElse(Map.of());
            StringBuilder builder = new StringBuilder("票档信息：\n");
            for (TicketCategoryDTO category : categories) {
                builder.append("● ").append(category.name()).
                        append("，场次 ").append(formatTime(openShows.get(category.showTimeId()))).
                        append("，票价 ").append(formatAmount(category.price())).append(" 元").
                        append("，余票 ").append(Objects.requireNonNullElse(category.remainStock(), 0)).
                        append("，showTimeId=").append(category.showTimeId()).
                        append("，categoryId=").append(category.id()).append("\n");
            }
            return builder.toString().trim();
        } catch (BusinessException e) {
            return "查询票档失败：" + e.getMessage();
        } catch (FeignException e) {
            return "查询票档失败：节目服务暂时不可用，请稍后重试。";
        }
    }

    private String doCreateOrder(Long programId, Long categoryId, Integer quantity, String ticketUserName,
                                 boolean newOrder) {
        try {
            PreparedBooking booking = prepareBooking(programId, categoryId, quantity, ticketUserName);
            int count = quantity == null ? 1 : quantity;
            String fingerprint = orderIdempotencyService.fingerprint(programId, categoryId, booking.selectedUserIds());
            OrderIdempotencyService.ResolvedToken resolved;
            try {
                resolved = orderIdempotencyService.resolve(userId, chatId, fingerprint, newOrder);
            } catch (OrderIdempotencyUnavailableException e) {
                return "下单失败：" + e.getMessage();
            }
            OrderDTO order;
            try {
                order = RemoteResults.requireSuccess(orderClient.createOrder(new OrderCreateCommand(userId, programId,
                        categoryId, count, booking.selectedUserIds(), resolved.token(), List.of(), "NONE",
                        booking.category().showTimeId())));
            } catch (BusinessException e) {
                if (isRetryableOrderError(e.getCode())) {
                    return unknownOrderMessage();
                }
                orderIdempotencyService.clear(userId, chatId, fingerprint);
                return "下单失败：" + e.getMessage();
            } catch (FeignException e) {
                if (e.status() >= 400 && e.status() < 500) {
                    orderIdempotencyService.clear(userId, chatId, fingerprint);
                    return "下单失败：订单请求被拒绝，请检查购票信息后重试。";
                }
                return unknownOrderMessage();
            } catch (RuntimeException e) {
                // 传输层超时/中断：请求可能已到达订单服务，保留 token 并把“不可自动重试”的语义告诉模型
                log.warn("下单结果未知，保留幂等键等待查询 conversationId={}", chatId, e);
                return unknownOrderMessage();
            }
            if (order == null) {
                return unknownOrderMessage();
            }
            if (order.failureReason() != null) {
                orderIdempotencyService.clear(userId, chatId, fingerprint);
                return "下单失败：" + order.failureReason();
            }
            if (order.pending()) {
                return (resolved.reused() ? "该购票请求此前已受理，未重复下单" : "购票请求已受理")
                        + "，订单号：" + order.orderNumber() + "，请在「我的订单」查看处理结果。";
            }
            String prefix = resolved.reused() ? "订单已确认（复用此前同一幂等请求，未重复下单）" : "下单成功";
            return prefix + "！订单号：" + order.orderNumber()
                    + "，节目：" + order.programTitle()
                    + "，金额：" + formatAmount(order.totalAmount()) + " 元"
                    + "，状态：" + (order.statusDesc() == null ? order.status() : order.statusDesc())
                    + (order.expireAt() == null ? "，请在「我的订单」查看支付期限。" : "，支付截止时间为 " + formatTime(order.expireAt()) + "。");
        } catch (BusinessException e) {
            // 下单依赖的业务失败（远端失败码/购票人缺失/票档不存在等）翻译成中文文本，由模型转述给用户
            return "下单失败：" + e.getMessage();
        } catch (FeignException e) {
            // 订单/用户/节目服务的传输层不可用：工具约定不向模型抛异常，降级为中文提示
            return "下单失败：订单服务暂时不可用，请稍后重试。";
        }
    }

    /**
     * 购票人、票档与数量的统一解析；下单与确认前预校验共用，避免确认页和真实执行校验口径不一致。
     */
    private PreparedBooking prepareBooking(Long programId, Long categoryId, Integer quantity, String ticketUserName) {
        if (programId == null || categoryId == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "缺少节目 ID 或票档 ID");
        }
        int count = quantity == null ? 1 : quantity;
        if (count < 1 || count > 6) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "单笔订单数量需在 1~6 张之间");
        }
        List<TicketUserDTO> ticketUsers = Optional.ofNullable(
                        RemoteResults.requireSuccess(userClient.listTicketUsers(userId))).
                orElse(List.of());
        if (ticketUsers.isEmpty()) {
            throw new BusinessException(ResultCode.TICKET_USER_NOT_FOUND,
                    "您还没有购票人信息，请先在「我的购票人」中添加实名信息");
        }
        List<Long> selected = TicketUserSelection.resolve(ticketUsers, ticketUserName, count);
        List<TicketCategoryDTO> categories = RemoteResults.requireSuccess(programClient.listCategories(programId));
        if (categories == null) {
            throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, "无法确认该票档所属场次");
        }
        TicketCategoryDTO category = categories.stream().
                filter(item -> item.id().equals(categoryId)).
                findFirst().
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "该节目没有这个票档"));
        List<String> buyerNames = selected.stream().
                map(id -> ticketUsers.stream().filter(user -> user.id().equals(id)).
                        map(TicketUserDTO::name).findFirst().orElse("")).
                toList();
        return new PreparedBooking(selected, buyerNames, category);
    }

    private String programTitle(Long programId) {
        try {
            ProgramDTO program = RemoteResults.requireSuccess(programClient.getProgram(programId));
            return program == null || program.title() == null ? "节目 " + programId : program.title();
        } catch (RuntimeException e) {
            // 标题只用于确认页展示，查询失败不能阻断下单信息的核对
            return "节目 " + programId;
        }
    }

    /** 与订单服务保持一致的“可重试”判断：这类错误不释放 token，避免误判后重复下单。 */
    private boolean isRetryableOrderError(int code) {
        return code >= ResultCode.BUSINESS_ERROR.getCode()
                || code == ResultCode.TOO_MANY_REQUESTS.getCode()
                || code == ResultCode.REPEAT_SUBMIT.getCode();
    }

    private String unknownOrderMessage() {
        String latest;
        try {
            latest = doGetLatestOrder();
        } catch (RuntimeException e) {
            latest = "查询最新订单失败，请直接到「我的订单」核对。";
        }
        return "下单结果未知：请求可能已提交，请先在「我的订单」确认，不要重复调用下单工具。\n" + latest;
    }

    private record PreparedBooking(List<Long> selectedUserIds, List<String> buyerNames,
                                   TicketCategoryDTO category) {
    }

    /** 确认前的只读订单摘要；error 非空表示不能发起确认。 */
    public record OrderPreview(String error, String programTitle, String categoryName, Integer quantity,
                               List<String> buyerNames, BigDecimal unitPrice, BigDecimal totalAmount) {

        public static OrderPreview failed(String error) {
            return new OrderPreview(error, null, null, 0, List.of(), null, null);
        }

        public boolean ok() {
            return error == null;
        }
    }

    private String doGetLatestOrder() {
        try {
            OrderDTO order = RemoteResults.requireSuccess(orderClient.getLatestOrder(userId));
            if (order == null) {
                return "查询订单失败：订单服务无响应。";
            }
            StringBuilder builder = new StringBuilder("最近一笔订单：\n").
                    append("● 订单号：").append(order.orderNumber()).append("\n").
                    append("● 节目：").append(order.programTitle()).append("\n").
                    append("● 金额：").append(formatAmount(order.totalAmount())).append(" 元\n").
                    append("● 状态：").append(order.statusDesc() == null ? order.status() : order.statusDesc()).
                    append("\n").
                    append("● 下单时间：").append(formatTime(order.createTime()));
            return builder.toString();
        } catch (BusinessException e) {
            return "查询订单失败：" + e.getMessage();
        } catch (FeignException e) {
            return "查询订单失败：订单服务暂时不可用，请稍后重试。";
        }
    }

    private String formatProgramList(List<ProgramDTO> programs) {
        if (programs.isEmpty()) {
            return "未找到符合条件的在售节目，可以换个城市或关键字再试。";
        }
        StringBuilder builder = new StringBuilder("为您找到以下节目：\n");
        for (ProgramDTO program : programs) {
            builder.append("● ").append(program.title()).
                    append("（").append(program.cityName() == null ? "未知城市" : program.cityName()).
                    append(" ").append(program.venueName() == null ? "" : program.venueName()).append("）").
                    append("，开演时间 ").append(formatTime(program.showTime())).
                    append("，票价 ").append(formatAmount(program.minPrice())).append("~").
                    append(formatAmount(program.maxPrice())).append(" 元").
                    append("，programId=").append(program.id()).append("\n");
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
        return Objects.requireNonNullElse(amount, BigDecimal.ZERO).stripTrailingZeros().toPlainString();
    }

    private String formatTime(LocalDateTime time) {
        return time == null ? "待定" : time.format(SHOW_TIME_FORMATTER);
    }
}
