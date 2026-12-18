package com.ticket.ticket.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.ticket.domain.model.TicketVerifyLog;
import com.ticket.ticket.domain.repository.TicketVerifyLogRepository;
import com.ticket.ticket.infrastructure.persistence.mapper.TicketVerifyLogMapper;
import com.ticket.ticket.infrastructure.persistence.po.TicketVerifyLogPO;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

import java.util.Optional;

@Repository
public class TicketVerifyLogRepositoryImpl implements TicketVerifyLogRepository {

    private final TicketVerifyLogMapper logs;

    public TicketVerifyLogRepositoryImpl(TicketVerifyLogMapper logs) {
        this.logs = logs;
    }

    @Override
    public void insert(TicketVerifyLog log) {
        TicketVerifyLogPO po = new TicketVerifyLogPO();
        po.setId(log.id() == null ? SnowflakeIdGenerator.getInstance().nextId() : log.id());
        po.setTicketId(log.ticketId());
        po.setTicketCode(nullToEmpty(log.ticketCode()));
        po.setOrderNumber(nullToEmpty(log.orderNumber()));
        po.setOperatorId(log.operatorId());
        po.setAction(log.action());
        po.setResult(log.result());
        po.setFailureCode(nullToEmpty(log.failureCode()));
        po.setReason(nullToEmpty(log.reason()));
        po.setRelatedLogId(log.relatedLogId());
        po.setClientIp(nullToEmpty(log.clientIp()));
        po.setCreateTime(log.createTime() == null ? java.time.LocalDateTime.now() : log.createTime());
        logs.insert(po);
    }

    @Override
    public Optional<TicketVerifyLog> findLatestSuccessVerify(Long ticketId) {
        return Optional.ofNullable(logs.selectOne(Wrappers.<TicketVerifyLogPO>lambdaQuery().
                eq(TicketVerifyLogPO::getTicketId, ticketId).
                eq(TicketVerifyLogPO::getAction, TicketVerifyLog.ACTION_VERIFY).
                eq(TicketVerifyLogPO::getResult, TicketVerifyLog.RESULT_SUCCESS).
                orderByDesc(TicketVerifyLogPO::getId).
                last("LIMIT 1"))).map(this::toDomain);
    }

    @Override
    public PageResult<TicketVerifyLog> page(String ticketCode, String result, Long operatorId, int page, int size) {
        LambdaQueryWrapper<TicketVerifyLogPO> wrapper = Wrappers.<TicketVerifyLogPO>lambdaQuery().
                eq(StringUtils.hasText(ticketCode), TicketVerifyLogPO::getTicketCode,
                        ticketCode == null ? null : ticketCode.trim()).
                eq(StringUtils.hasText(result), TicketVerifyLogPO::getResult,
                        result == null ? null : result.trim()).
                eq(operatorId != null, TicketVerifyLogPO::getOperatorId, operatorId).
                orderByDesc(TicketVerifyLogPO::getCreateTime).
                orderByDesc(TicketVerifyLogPO::getId);
        Page<TicketVerifyLogPO> resultPage = logs.selectPage(new Page<>(page, size), wrapper);
        return PageResult.of(resultPage.getRecords().stream().map(this::toDomain).toList(),
                resultPage.getTotal(), page, size);
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private TicketVerifyLog toDomain(TicketVerifyLogPO po) {
        return new TicketVerifyLog(po.getId(), po.getTicketId(), po.getTicketCode(), po.getOrderNumber(),
                po.getOperatorId(), po.getAction(), po.getResult(), po.getFailureCode(), po.getReason(),
                po.getRelatedLogId(), po.getClientIp(), po.getCreateTime());
    }
}
