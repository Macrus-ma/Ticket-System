package com.ticket.common.core.api;

/**
 * 全局错误码。分段规则：
 * <ul>
 *     <li>0：成功</li>
 *     <li>400xx：请求/参数错误</li>
 *     <li>401xx：认证失败</li>
 *     <li>403xx：权限不足</li>
 *     <li>404xx：资源不存在</li>
 *     <li>409xx：状态冲突</li>
 *     <li>429xx：限流</li>
 *     <li>500xx：业务失败</li>
 *     <li>503xx：依赖服务不可用</li>
 * </ul>
 */
public enum ResultCode {

    SUCCESS(0, "成功"),

    PARAM_ERROR(40000, "参数错误"),
    PARAM_INVALID(40001, "参数校验不通过"),
    REQUEST_BODY_ERROR(40002, "请求体格式错误"),

    UNAUTHORIZED(40100, "未登录或登录已过期"),
    TOKEN_INVALID(40101, "登录凭证无效"),
    PASSWORD_ERROR(40102, "账号或密码错误"),
    ACCOUNT_DISABLED(40103, "账号已被禁用"),
    CAPTCHA_ERROR(40104, "验证码错误或已过期"),
    LOGIN_LOCKED(40105, "登录失败次数过多，请稍后再试"),

    FORBIDDEN(40300, "无权访问该资源"),
    CHECKER_NOT_AUTHORIZED(40301, "无该场次核销权限"),

    NOT_FOUND(40400, "资源不存在"),
    PROGRAM_NOT_FOUND(40401, "节目不存在"),
    ORDER_NOT_FOUND(40402, "订单不存在"),
    USER_NOT_FOUND(40403, "用户不存在"),
    TICKET_USER_NOT_FOUND(40404, "购票人不存在"),
    TICKET_NOT_FOUND(40405, "电子票不存在"),

    CONFLICT(40900, "请求冲突"),
    REPEAT_SUBMIT(40901, "请勿重复提交"),
    ORDER_STATUS_INVALID(40902, "当前订单状态不支持该操作"),
    STOCK_NOT_ENOUGH(40903, "余票不足"),
    PROGRAM_OFF_SALE(40904, "节目已停售"),
    TICKET_QUOTA_EXCEEDED(40905, "超出限购数量，请调整购票人或数量后重试"),
    TICKET_STATUS_INVALID(40906, "电子票当前状态不支持该操作"),
    TICKET_VERIFY_OUT_OF_WINDOW(40907, "当前不在可核销时间范围内"),
    TICKET_VERIFY_INFO_MISMATCH(40908, "观演人信息与票面不一致"),
    TICKET_ALREADY_USED(40909, "该票已核销"),
    TICKET_CHANGE_NOT_ALLOWED(40910, "当前电子票不支持改签"),
    TICKET_REFUND_NOT_ALLOWED(40911, "当前电子票不支持退票"),
    TICKET_ISSUE_PENDING(40912, "电子票尚未生成，请稍后重试"),

    TOO_MANY_REQUESTS(42900, "请求过于频繁，请稍后再试"),
    TICKET_RISK_CHALLENGE_REQUIRED(42901, "当前操作存在风险，请完成图形验证码后重试"),
    TICKET_RISK_REJECTED(42902, "当前操作存在风险，暂时无法提交"),

    BUSINESS_ERROR(50000, "业务处理失败"),
    INTERNAL_ERROR(50001, "系统繁忙，请稍后重试"),
    PAY_FAILED(50002, "支付处理失败"),
    REFUND_FAILED(50003, "退款处理失败"),
    AI_SERVICE_UNAVAILABLE(50004, "AI 助手暂时不可用，请稍后重试"),
    AI_MODEL_NOT_CONFIGURED(50005, "AI 模型未配置，请设置 AI_API_KEY 后重试"),

    SERVICE_UNAVAILABLE(50300, "依赖服务暂时不可用，请稍后重试");

    private final int code;
    private final String message;

    ResultCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    public int getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }
}
