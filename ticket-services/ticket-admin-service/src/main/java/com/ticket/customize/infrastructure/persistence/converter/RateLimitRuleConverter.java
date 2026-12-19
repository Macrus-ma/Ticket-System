package com.ticket.customize.infrastructure.persistence.converter;

import com.ticket.customize.domain.model.RateLimitRule;
import com.ticket.customize.infrastructure.persistence.po.RateLimitRulePO;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

import java.util.Arrays;
import java.util.List;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface RateLimitRuleConverter {

    int ENABLED_VALUE = 1;

    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    @Mapping(target = "deleted", ignore = true)
    @Mapping(target = "paths", expression = "java(String.join(\"\\n\", rule.paths()))")
    @Mapping(target = "limitCount", source = "limit")
    @Mapping(target = "windowSeconds", expression = "java(Math.toIntExact(rule.windowSeconds()))")
    @Mapping(target = "enabled", expression = "java(rule.enabled() ? ENABLED_VALUE : 0)")
    RateLimitRulePO toPO(RateLimitRule rule);

    @Mapping(target = "paths", expression = "java(splitPaths(po.getPaths()))")
    @Mapping(target = "limit", source = "limitCount", defaultValue = "0")
    @Mapping(target = "windowSeconds", defaultValue = "0L")
    @Mapping(target = "priority", defaultValue = "0")
    @Mapping(target = "enabled", expression = "java(Integer.valueOf(ENABLED_VALUE).equals(po.getEnabled()))")
    RateLimitRule toDomain(RateLimitRulePO po);

    // 兼容种子数据和早期手工录入的逗号分隔格式。
    default List<String> splitPaths(String paths) {
        if (paths == null || paths.isBlank()) {
            return List.of();
        }
        return Arrays.stream(paths.split("[,\\n]")).
                map(String::trim).
                filter(path -> !path.isEmpty()).
                toList();
    }
}
