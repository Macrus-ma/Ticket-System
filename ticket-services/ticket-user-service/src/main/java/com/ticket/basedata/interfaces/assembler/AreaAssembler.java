package com.ticket.basedata.interfaces.assembler;

import com.ticket.basedata.interfaces.dto.AreaDTO;
import com.ticket.basedata.domain.model.Area;
import com.ticket.basedata.interfaces.dto.AreaResponse;

/**
 * 地区装配器：领域模型 → 公共响应 / 跨服务 DTO。
 */
public final class AreaAssembler {

    private AreaAssembler() {
    }

    public static AreaResponse toResponse(Area area) {
        return new AreaResponse(area.id(), area.parentId(), area.name(), area.type(),
                area.code(), area.hot(), area.sort());
    }

    /** 内部接口契约固定 5 个字段，不向其他服务暴露 hot/sort 等展示属性 */
    public static AreaDTO toDTO(Area area) {
        return new AreaDTO(area.id(), area.parentId(), area.name(), area.type(), area.code());
    }
}
