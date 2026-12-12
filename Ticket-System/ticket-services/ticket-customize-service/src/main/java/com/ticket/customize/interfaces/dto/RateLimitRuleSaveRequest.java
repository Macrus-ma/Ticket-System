package com.ticket.customize.interfaces.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 管理端新增/编辑限流规则入参。
 * <p>
 * paths 用数组而不是换行字符串：前端是多行输入框逐行提交，数组语义更清晰；
 * 落库时由仓储实现拼成换行分隔的 VARCHAR，读取时再拆开。
 * </p>
 * <p>
 * enabled 允许不传：新增默认启用，编辑默认沿用原状态，启停另有独立接口。
 * </p>
 */
public record RateLimitRuleSaveRequest(

        @NotBlank(message = "规则名不能为空")
        @Size(max = 64, message = "规则名不能超过 64 个字符")
        String name,

        @NotEmpty(message = "Ant 路径不能为空")
        @Size(max = 50, message = "单条规则最多配置 50 个 Ant 路径")
        List<@NotBlank(message = "Ant 路径不能为空") String> paths,

        @NotBlank(message = "限流维度不能为空")
        String dimension,

        @NotNull(message = "窗口内允许请求数不能为空")
        @Min(value = 1, message = "窗口内允许请求数必须大于 0")
        Integer limit,

        @NotNull(message = "窗口长度不能为空")
        @Min(value = 1, message = "窗口长度必须大于 0")
        @Max(value = Integer.MAX_VALUE, message = "窗口长度不能超过 2147483647 秒")
        Long windowSeconds,

        @Min(value = 0, message = "优先级不能小于 0")
        Integer priority,

        @Min(value = 0, message = "启用状态只支持 0 或 1")
        @Max(value = 1, message = "启用状态只支持 0 或 1")
        Integer enabled
) {
}
