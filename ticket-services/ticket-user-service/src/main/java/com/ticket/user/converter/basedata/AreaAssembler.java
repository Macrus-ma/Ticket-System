package com.ticket.user.converter.basedata;

import com.ticket.user.dto.basedata.AreaDTO;
import com.ticket.user.entity.basedata.Area;
import com.ticket.user.vo.basedata.AreaResponse;

/**
 * 地区装配器：领域模型 → 公共响应 / 跨服务 DTO。
 */
public final class AreaAssembler {

    private AreaAssembler() {
    }

    public static AreaResponse toResponse(Area area) {
        return new AreaResponse(area.getId(), area.getParentId(), area.getName(), area.getType(),
                area.getCode(), area.getHot(), area.getSort());
    }

    /** 内部接口契约固定 5 个字段，不向其他服务暴露 hot/sort 等展示属性 */
    public static AreaDTO toDTO(Area area) {
        return new AreaDTO(area.getId(), area.getParentId(), area.getName(), area.getType(), area.getCode());
    }
}
