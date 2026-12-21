package com.ticket.user.service.impl.basedata;

import com.ticket.common.core.exception.NotFoundException;
import com.ticket.user.entity.basedata.Area;
import com.ticket.user.mapper.basedata.AreaMapper;
import com.ticket.user.repository.basedata.AreaCacheRepository;
import com.ticket.user.service.basedata.AreaQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 地区查询用例编排：Cache-Aside（先查缓存，未命中回源数据库后写缓存）。
 * <p>
 * 基础数据没有更新接口，因此不存在缓存一致性写入路径；未来增加 admin 更新后，
 * 保存数据库后调用 AreaCacheRepository#evictAreaCaches 删除缓存。
 */
@Service
@RequiredArgsConstructor
public class AreaQueryServiceImpl implements AreaQueryService {

    /** d_area.type：2 表示城市 */
    private static final int TYPE_CITY = 2;

    private final AreaMapper areaMapper;
    private final AreaCacheRepository areaCacheRepository;

    /** 城市列表（type=2，按 sort 升序） */
    @Override
    public List<Area> listCities() {
        return areaCacheRepository.getCityTree().orElseGet(() -> {
            List<Area> cities = areaMapper.listByType(TYPE_CITY);
            areaCacheRepository.putCityTree(cities);
            return cities;
        });
    }

    @Override
    public List<Area> listHotCities() {
        return areaCacheRepository.getHotCities().orElseGet(() -> {
            List<Area> hotCities = areaMapper.listHotCities();
            areaCacheRepository.putHotCities(hotCities);
            return hotCities;
        });
    }

    @Override
    public Area getById(Long id) {
        return areaCacheRepository.getArea(id).orElseGet(() -> {
            Area area = areaMapper.findById(id).
                    orElseThrow(() -> new NotFoundException("地区不存在"));
            areaCacheRepository.putArea(area);
            return area;
        });
    }

    @Override
    public List<Area> listByParentId(Long parentId) {
        return areaCacheRepository.getChildren(parentId).orElseGet(() -> {
            List<Area> children = areaMapper.listByParentId(parentId);
            areaCacheRepository.putChildren(parentId, children);
            return children;
        });
    }
}
