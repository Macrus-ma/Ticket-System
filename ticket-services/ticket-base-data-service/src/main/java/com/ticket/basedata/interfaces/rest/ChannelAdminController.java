package com.ticket.basedata.interfaces.rest;

import com.ticket.basedata.interfaces.assembler.ChannelAssembler;
import com.ticket.basedata.interfaces.dto.ChannelResponse;
import com.ticket.basedata.interfaces.dto.ChannelSaveRequest;
import com.ticket.basedata.application.ChannelService;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 渠道管理端接口（需要 ADMIN 角色）。
 * <p>
 * 写操作会同步 Redis 验签缓存（见 ChannelService），因此运营在管理端切换渠道状态后
 * 网关立即生效，无需重启。
 * </p>
 */
@Tag(name = "基础数据-渠道管理")
@RestController
// 需求约定路径是 /channel/admin/channels（服务直连 8082 可用）；
// 网关对 /api/base-data/** 只去掉了第一段 api，服务实际收到 /base-data/channel/...，
// 因此这里同时保留带 /base-data 前缀的映射，否则管理端接口经网关访问会 404，而角色头又只能由网关注入。
@RequestMapping({"/channel/admin/channels", "/base-data/channel/admin/channels"})
public class ChannelAdminController {

    private final ChannelService channelService;

    public ChannelAdminController(ChannelService channelService) {
        this.channelService = channelService;
    }

    @Operation(summary = "渠道列表", description = "按编码升序返回全部渠道（含禁用），响应不包含 tokenSecret")
    @GetMapping
    public Result<List<ChannelResponse>> list() {
        UserContext.requireAdmin();
        List<ChannelResponse> channels = channelService.listAll().stream().
                map(ChannelAssembler::toResponse).
                toList();
        return Result.ok(channels);
    }

    @Operation(summary = "新增渠道", description = "编码全局唯一；启用渠道会立即写入网关验签缓存")
    @PostMapping
    public Result<Long> create(
            @Valid
            @RequestBody ChannelSaveRequest request) {
        UserContext.requireAdmin();
        return Result.ok(channelService.create(ChannelAssembler.toCommand(request)));
    }

    @Operation(summary = "更新渠道", description = "支持改编码与启停；禁用渠道会从验签缓存移除")
    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable("id") Long id,
                               @Valid
                               @RequestBody ChannelSaveRequest request) {
        UserContext.requireAdmin();
        channelService.update(id, ChannelAssembler.toCommand(request));
        return Result.ok();
    }

    @Operation(summary = "删除渠道", description = "逻辑删除，同时移除验签缓存")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable("id") Long id) {
        UserContext.requireAdmin();
        channelService.delete(id);
        return Result.ok();
    }

}
