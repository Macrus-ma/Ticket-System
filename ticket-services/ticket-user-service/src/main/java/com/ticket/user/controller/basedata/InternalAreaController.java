package com.ticket.user.controller.basedata;

import com.ticket.common.core.api.Result;
import com.ticket.user.converter.basedata.AreaAssembler;
import com.ticket.user.dto.basedata.AreaDTO;
import com.ticket.user.service.basedata.AreaQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 服务间内部接口。路径必须与 ticket-api 的 BaseDataClient 完全一致，否则 Feign 调用 404。
 * 网关会屏蔽 /internal/**，服务端校验调用方的短期服务身份。
 */
@Tag(name = "内部-基础数据")
@RestController
@RequestMapping("/internal")
@RequiredArgsConstructor
public class InternalAreaController {

    private final AreaQueryService areaQueryService;

    @Operation(summary = "地区详情（内部）")
    @GetMapping("/areas/{id}")
    public Result<AreaDTO> getArea(@PathVariable("id") Long id) {
        return Result.ok(AreaAssembler.toDTO(areaQueryService.getById(id)));
    }

    @Operation(summary = "按父级查询地区（内部）")
    @GetMapping("/areas")
    public Result<List<AreaDTO>> listAreas(@RequestParam("parentId") Long parentId) {
        List<AreaDTO> areas = areaQueryService.listByParentId(parentId).stream().
                map(AreaAssembler::toDTO).
                toList();
        return Result.ok(areas);
    }

    @Operation(summary = "热门城市（内部）")
    @GetMapping("/areas/hot-cities")
    public Result<List<AreaDTO>> listHotCities() {
        List<AreaDTO> hotCities = areaQueryService.listHotCities().stream().
                map(AreaAssembler::toDTO).
                toList();
        return Result.ok(hotCities);
    }
}
