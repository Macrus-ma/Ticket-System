package com.ticket.basedata.interfaces.rest;

import com.ticket.basedata.application.ChannelApplicationService;
import com.ticket.basedata.interfaces.assembler.ChannelAssembler;
import com.ticket.basedata.interfaces.dto.ChannelPublicResponse;
import com.ticket.common.core.api.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 渠道内部只读接口。
 * <p>
 * 路径以 /channel/internal 开头，由 InternalApiConfig 复用 X-Internal-Token 校验，
 * 与 /internal/** 一样不会被网关暴露给外部；响应只包含 code/name/signPublicKey，不返回 tokenSecret。
 * </p>
 */
@Tag(name = "内部-渠道")
@RestController
@RequestMapping("/channel/internal")
public class ChannelInternalController {

    private final ChannelApplicationService channelApplicationService;

    public ChannelInternalController(ChannelApplicationService channelApplicationService) {
        this.channelApplicationService = channelApplicationService;
    }

    @Operation(summary = "按编码查询渠道（内部）", description = "供网关排障/其他服务核对渠道配置，不含 tokenSecret")
    @GetMapping("/{code}")
    public Result<ChannelPublicResponse> getByCode(@PathVariable("code") String code) {
        return Result.ok(ChannelAssembler.toPublicResponse(channelApplicationService.getByCode(code)));
    }
}
