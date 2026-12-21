package com.ticket.user.service.basedata;

import com.ticket.user.entity.basedata.Area;

import java.util.List;

public interface AreaQueryService {

    List<Area> listCities();

    List<Area> listHotCities();

    Area getById(Long id);

    List<Area> listByParentId(Long parentId);
}
