package com.ticket.api.basedata.client;

import com.ticket.api.basedata.dto.AreaDTO;
import com.ticket.common.core.api.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * 基础数据服务内部接口：省市区树查询与热门城市。
 */
@FeignClient(name = "ticket-base-data-service")
public interface BaseDataClient {

    /** 按 ID 查询地区节点（1 省、2 市、3 区县） */
    @GetMapping("/internal/areas/{id}")
    Result<AreaDTO> getArea(@PathVariable("id") Long id);

    /** 查询指定节点的下级地区列表 */
    @GetMapping("/internal/areas")
    Result<List<AreaDTO>> listAreas(@RequestParam("parentId") Long parentId);

    /** 查询运营配置的热门城市 */
    @GetMapping("/internal/areas/hot-cities")
    Result<List<AreaDTO>> listHotCities();
}
