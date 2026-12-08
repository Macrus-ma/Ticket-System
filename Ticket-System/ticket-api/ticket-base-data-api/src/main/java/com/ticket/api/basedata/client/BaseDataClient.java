package com.ticket.api.basedata.client;

import com.ticket.api.basedata.dto.AreaDTO;
import com.ticket.common.core.api.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * 基础数据服务内部接口。
 */
@FeignClient(name = "ticket-base-data-service")
public interface BaseDataClient {

    @GetMapping("/internal/areas/{id}")
    Result<AreaDTO> getArea(@PathVariable("id") Long id);

    @GetMapping("/internal/areas")
    Result<List<AreaDTO>> listAreas(@RequestParam("parentId") Long parentId);

    @GetMapping("/internal/areas/hot-cities")
    Result<List<AreaDTO>> listHotCities();
}
