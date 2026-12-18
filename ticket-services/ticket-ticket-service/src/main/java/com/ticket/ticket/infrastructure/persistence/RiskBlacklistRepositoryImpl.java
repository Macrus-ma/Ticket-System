package com.ticket.ticket.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.ticket.domain.model.RiskBlacklist;
import com.ticket.ticket.domain.repository.RiskBlacklistRepository;
import com.ticket.ticket.infrastructure.persistence.mapper.RiskBlacklistMapper;
import com.ticket.ticket.infrastructure.persistence.po.RiskBlacklistPO;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class RiskBlacklistRepositoryImpl implements RiskBlacklistRepository {

    private final RiskBlacklistMapper blacklist;

    public RiskBlacklistRepositoryImpl(RiskBlacklistMapper blacklist) {
        this.blacklist = blacklist;
    }

    @Override
    public Optional<RiskBlacklist> findActive(String subjectType, String subjectValue, LocalDateTime now) {
        return blacklist.selectList(activeQuery(now).
                        eq(RiskBlacklistPO::getSubjectType, subjectType).
                        eq(RiskBlacklistPO::getSubjectValue, subjectValue).
                        last("LIMIT 1")).
                stream().
                findFirst().
                map(this::toDomain);
    }

    @Override
    public Optional<RiskBlacklist> findActive(List<Subject> subjects, LocalDateTime now) {
        if (subjects.isEmpty()) {
            return Optional.empty();
        }
        LambdaQueryWrapper<RiskBlacklistPO> query = activeQuery(now).and(group -> {
            for (int index = 0; index < subjects.size(); index++) {
                Subject subject = subjects.get(index);
                if (index == 0) {
                    group.nested(nested -> nested.
                            eq(RiskBlacklistPO::getSubjectType, subject.type()).
                            eq(RiskBlacklistPO::getSubjectValue, subject.value()));
                } else {
                    group.or(nested -> nested.
                            eq(RiskBlacklistPO::getSubjectType, subject.type()).
                            eq(RiskBlacklistPO::getSubjectValue, subject.value()));
                }
            }
        });
        List<RiskBlacklist> active = blacklist.selectList(query).stream().map(this::toDomain).toList();
        for (Subject subject : subjects) {
            Optional<RiskBlacklist> matched = active.stream().
                    filter(item -> subject.type().equals(item.subjectType())
                            && subject.value().equals(item.subjectValue())).
                    findFirst();
            if (matched.isPresent()) {
                return matched;
            }
        }
        return Optional.empty();
    }

    @Override
    public List<RiskBlacklist> findAll() {
        return blacklist.selectList(Wrappers.<RiskBlacklistPO>lambdaQuery().
                        orderByDesc(RiskBlacklistPO::getId)).
                stream().
                map(this::toDomain).
                toList();
    }

    @Override
    public void upsert(RiskBlacklist item) {
        RiskBlacklistPO po = new RiskBlacklistPO();
        po.setId(SnowflakeIdGenerator.getInstance().nextId());
        po.setSubjectType(item.subjectType());
        po.setSubjectValue(item.subjectValue());
        po.setReason(item.reason() == null ? "" : item.reason());
        po.setExpireAt(item.expireAt());
        po.setEnabled(1);
        blacklist.upsert(po);
    }

    @Override
    public void deleteById(Long id) {
        blacklist.physicalDelete(id);
    }

    private RiskBlacklist toDomain(RiskBlacklistPO po) {
        return new RiskBlacklist(po.getId(), po.getSubjectType(), po.getSubjectValue(), po.getReason(),
                po.getExpireAt(), po.getEnabled() != null && po.getEnabled() == 1);
    }

    private LambdaQueryWrapper<RiskBlacklistPO> activeQuery(LocalDateTime now) {
        return Wrappers.<RiskBlacklistPO>lambdaQuery().
                eq(RiskBlacklistPO::getEnabled, 1).
                and(wrapper -> wrapper.isNull(RiskBlacklistPO::getExpireAt).
                        or().
                        gt(RiskBlacklistPO::getExpireAt, now));
    }
}
