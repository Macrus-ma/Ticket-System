package com.ticket.basedata.interfaces.rest;

import com.ticket.api.basedata.dto.AreaDTO;
import com.ticket.basedata.application.AreaQueryApplicationService;
import com.ticket.basedata.interfaces.assembler.AreaAssembler;
import com.ticket.common.core.api.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 服务间内部接口。路径必须与 ticket-api 的 BaseDataClient 完全一致，否则 Feign 调用 404。
 * 网关会屏蔽 /internal/**，服务端由 InternalTokenInterceptor 校验 X-Internal-Token。
 */
@Tag(name = "内部-基础数据")
@RestController
@RequestMapping("/internal")
public class InternalAreaController {

    private final AreaQueryApplicationService areaQueryApplicationService;

    public InternalAreaController(AreaQueryApplicationService areaQueryApplicationService) {
        this.areaQueryApplicationService = areaQueryApplicationService;
    }

    @Operation(summary = "地区详情（内部）")
    @GetMapping("/areas/{id}")
    public Result<AreaDTO> getArea(@PathVariable("id") Long id) {
        return Result.ok(AreaAssembler.toDTO(areaQueryApplicationService.getById(id)));
    }

    @Operation(summary = "按父级查询地区（内部）")
    @GetMapping("/areas")
    public Result<List<AreaDTO>> listAreas(@RequestParam("parentId") Long parentId) {
        List<AreaDTO> areas = areaQueryApplicationService.listByParentId(parentId).stream()
                .map(AreaAssembler::toDTO)
                .toList();
        return Result.ok(areas);
    }

    @Operation(summary = "热门城市（内部）")
    @GetMapping("/areas/hot-cities")
    public Result<List<AreaDTO>> listHotCities() {
        List<AreaDTO> hotCities = areaQueryApplicationService.listHotCities().stream()
                .map(AreaAssembler::toDTO)
                .toList();
        return Result.ok(hotCities);
    }
}
