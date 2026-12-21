package com.ticket.trade.repository.impl.ticket;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.trade.entity.ticket.RiskBlacklist;
import com.ticket.trade.mapper.ticket.RiskBlacklistMapper;
import com.ticket.trade.repository.ticket.RiskBlacklistRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class RiskBlacklistRepositoryImpl extends ServiceImpl<RiskBlacklistMapper, RiskBlacklist>
        implements RiskBlacklistRepository {

    @Override
    public Optional<RiskBlacklist> findActive(String subjectType, String subjectValue, LocalDateTime now) {
        return baseMapper.selectList(activeQuery(now).
                        eq(RiskBlacklist::getSubjectType, subjectType).
                        eq(RiskBlacklist::getSubjectValue, subjectValue).
                        last("LIMIT 1")).
                stream().
                findFirst();
    }

    @Override
    public Optional<RiskBlacklist> findActive(List<Subject> subjects, LocalDateTime now) {
        if (subjects.isEmpty()) {
            return Optional.empty();
        }
        LambdaQueryWrapper<RiskBlacklist> query = activeQuery(now).and(group -> {
            for (int index = 0; index < subjects.size(); index++) {
                Subject subject = subjects.get(index);
                if (index == 0) {
                    group.nested(nested -> nested.
                            eq(RiskBlacklist::getSubjectType, subject.type()).
                            eq(RiskBlacklist::getSubjectValue, subject.value()));
                } else {
                    group.or(nested -> nested.
                            eq(RiskBlacklist::getSubjectType, subject.type()).
                            eq(RiskBlacklist::getSubjectValue, subject.value()));
                }
            }
        });
        List<RiskBlacklist> active = baseMapper.selectList(query);
        for (Subject subject : subjects) {
            Optional<RiskBlacklist> matched = active.stream().
                    filter(item -> subject.type().equals(item.getSubjectType())
                            && subject.value().equals(item.getSubjectValue())).
                    findFirst();
            if (matched.isPresent()) {
                return matched;
            }
        }
        return Optional.empty();
    }

    @Override
    public List<RiskBlacklist> findAll() {
        return baseMapper.selectList(Wrappers.<RiskBlacklist>lambdaQuery().
                orderByDesc(RiskBlacklist::getId));
    }

    @Override
    public void upsert(RiskBlacklist item) {
        item.setId(SnowflakeIdGenerator.getInstance().nextId());
        item.setReason(item.getReason() == null ? "" : item.getReason());
        item.setEnabled(true);
        baseMapper.upsert(item);
    }

    @Override
    public void deleteById(Long id) {
        baseMapper.physicalDelete(id);
    }

    private LambdaQueryWrapper<RiskBlacklist> activeQuery(LocalDateTime now) {
        return Wrappers.<RiskBlacklist>lambdaQuery().
                eq(RiskBlacklist::getEnabled, true).
                and(wrapper -> wrapper.isNull(RiskBlacklist::getExpireAt).
                        or().
                        gt(RiskBlacklist::getExpireAt, now));
    }
}
