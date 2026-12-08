package com.ticket.basedata.interfaces.rest;

import com.ticket.basedata.application.AreaQueryApplicationService;
import com.ticket.basedata.interfaces.assembler.AreaAssembler;
import com.ticket.basedata.interfaces.dto.AreaResponse;
import com.ticket.common.core.api.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 地区公共查询接口（网关白名单，无需登录）。
 */
@Tag(name = "基础数据-地区")
@RestController
@RequestMapping("/base-data/areas")
public class AreaController {

    private final AreaQueryApplicationService areaQueryApplicationService;

    public AreaController(AreaQueryApplicationService areaQueryApplicationService) {
        this.areaQueryApplicationService = areaQueryApplicationService;
    }

    @Operation(summary = "城市列表", description = "type=2 的城市，按 sort 升序；结果缓存 30 分钟")
    @GetMapping("/tree")
    public Result<List<AreaResponse>> tree() {
        List<AreaResponse> cities = areaQueryApplicationService.listCities().stream()
                .map(AreaAssembler::toResponse)
                .toList();
        return Result.ok(cities);
    }

    @Operation(summary = "热门城市列表")
    @GetMapping("/hot")
    public Result<List<AreaResponse>> hot() {
        List<AreaResponse> hotCities = areaQueryApplicationService.listHotCities().stream()
                .map(AreaAssembler::toResponse)
                .toList();
        return Result.ok(hotCities);
    }

    @Operation(summary = "地区详情")
    @GetMapping("/{id}")
    public Result<AreaResponse> detail(@PathVariable("id") Long id) {
        return Result.ok(AreaAssembler.toResponse(areaQueryApplicationService.getById(id)));
    }
}
