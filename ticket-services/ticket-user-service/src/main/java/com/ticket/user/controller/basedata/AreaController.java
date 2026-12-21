package com.ticket.user.controller.basedata;

import com.ticket.common.core.api.Result;
import com.ticket.user.converter.basedata.AreaAssembler;
import com.ticket.user.service.basedata.AreaQueryService;
import com.ticket.user.vo.basedata.AreaResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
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
@RequiredArgsConstructor
public class AreaController {

    private final AreaQueryService areaQueryService;

    @Operation(summary = "城市列表", description = "type=2 的城市，按 sort 升序；结果缓存 30 分钟")
    @GetMapping("/tree")
    public Result<List<AreaResponse>> tree() {
        List<AreaResponse> cities = areaQueryService.listCities().stream().
                map(AreaAssembler::toResponse).
                toList();
        return Result.ok(cities);
    }

    @Operation(summary = "热门城市列表")
    @GetMapping("/hot")
    public Result<List<AreaResponse>> hot() {
        List<AreaResponse> hotCities = areaQueryService.listHotCities().stream().
                map(AreaAssembler::toResponse).
                toList();
        return Result.ok(hotCities);
    }

    @Operation(summary = "地区详情")
    @GetMapping("/{id}")
    public Result<AreaResponse> detail(@PathVariable("id") Long id) {
        return Result.ok(AreaAssembler.toResponse(areaQueryService.getById(id)));
    }
}
