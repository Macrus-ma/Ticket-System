package com.ticket.trade.repository.impl.ticket;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.common.core.api.PageResult;
import com.ticket.trade.entity.ticket.TicketVerifyLog;
import com.ticket.trade.mapper.ticket.TicketVerifyLogMapper;
import com.ticket.trade.repository.ticket.TicketVerifyLogRepository;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

import java.util.Optional;

@Repository
public class TicketVerifyLogRepositoryImpl extends ServiceImpl<TicketVerifyLogMapper, TicketVerifyLog>
        implements TicketVerifyLogRepository {

    @Override
    public Optional<TicketVerifyLog> findLatestSuccessVerify(Long ticketId) {
        return Optional.ofNullable(baseMapper.selectOne(Wrappers.<TicketVerifyLog>lambdaQuery().
                eq(TicketVerifyLog::getTicketId, ticketId).
                eq(TicketVerifyLog::getAction, TicketVerifyLog.ACTION_VERIFY).
                eq(TicketVerifyLog::getResult, TicketVerifyLog.RESULT_SUCCESS).
                orderByDesc(TicketVerifyLog::getId).
                last("LIMIT 1")));
    }

    @Override
    public PageResult<TicketVerifyLog> page(String ticketCode, String result, Long operatorId, int page, int size) {
        LambdaQueryWrapper<TicketVerifyLog> wrapper = Wrappers.<TicketVerifyLog>lambdaQuery().
                eq(StringUtils.hasText(ticketCode), TicketVerifyLog::getTicketCode,
                        ticketCode == null ? null : ticketCode.trim()).
                eq(StringUtils.hasText(result), TicketVerifyLog::getResult,
                        result == null ? null : result.trim()).
                eq(operatorId != null, TicketVerifyLog::getOperatorId, operatorId).
                orderByDesc(TicketVerifyLog::getCreateTime).
                orderByDesc(TicketVerifyLog::getId);
        Page<TicketVerifyLog> resultPage = baseMapper.selectPage(new Page<>(page, size), wrapper);
        return PageResult.of(resultPage.getRecords(), resultPage.getTotal(), page, size);
    }
}
