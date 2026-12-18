package com.ticket.basedata.application;

import com.ticket.basedata.domain.model.Area;
import com.ticket.basedata.domain.repository.AreaCacheRepository;
import com.ticket.basedata.domain.repository.AreaRepository;
import com.ticket.basedata.application.AreaQueryService;
import com.ticket.common.core.exception.NotFoundException;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 地区查询用例编排：Cache-Aside（先查缓存，未命中回源数据库后写缓存）。
 * <p>
 * 基础数据没有更新接口，因此不存在缓存一致性写入路径；未来增加 admin 更新后，
 * 保存数据库后调用 AreaCacheRepository#evictAreaCaches 删除缓存。
 */
@Service
public class AreaQueryServiceImpl implements AreaQueryService {

    /** d_area.type：2 表示城市 */
    private static final int TYPE_CITY = 2;

    private final AreaRepository areaRepository;
    private final AreaCacheRepository areaCacheRepository;

    public AreaQueryServiceImpl(AreaRepository areaRepository, AreaCacheRepository areaCacheRepository) {
        this.areaRepository = areaRepository;
        this.areaCacheRepository = areaCacheRepository;
    }

    /** 城市列表（type=2，按 sort 升序） */
    @Override
    public List<Area> listCities() {
        return areaCacheRepository.getCityTree().orElseGet(() -> {
            List<Area> cities = areaRepository.listByType(TYPE_CITY);
            areaCacheRepository.putCityTree(cities);
            return cities;
        });
    }

    @Override
    public List<Area> listHotCities() {
        return areaCacheRepository.getHotCities().orElseGet(() -> {
            List<Area> hotCities = areaRepository.listHotCities();
            areaCacheRepository.putHotCities(hotCities);
            return hotCities;
        });
    }

    @Override
    public Area getById(Long id) {
        return areaCacheRepository.getArea(id).orElseGet(() -> {
            Area area = areaRepository.findById(id).
                    orElseThrow(() -> new NotFoundException("地区不存在"));
            areaCacheRepository.putArea(area);
            return area;
        });
    }

    @Override
    public List<Area> listByParentId(Long parentId) {
        return areaCacheRepository.getChildren(parentId).orElseGet(() -> {
            List<Area> children = areaRepository.listByParentId(parentId);
            areaCacheRepository.putChildren(parentId, children);
            return children;
        });
    }
}
