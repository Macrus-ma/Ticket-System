package com.ticket.basedata.service;

import com.ticket.basedata.domain.model.Area;

import java.util.List;

public interface AreaQueryService {

    List<Area> listCities();

    List<Area> listHotCities();

    Area getById(Long id);

    List<Area> listByParentId(Long parentId);
}
