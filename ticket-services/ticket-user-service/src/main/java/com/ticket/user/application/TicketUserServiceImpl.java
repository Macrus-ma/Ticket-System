package com.ticket.user.application;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.exception.NotFoundException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.user.application.command.CreateTicketUserCommand;
import com.ticket.user.domain.model.TicketUser;
import com.ticket.user.domain.repository.TicketUserRepository;
import com.ticket.user.domain.service.IdNumberMasker;
import com.ticket.user.domain.service.TicketUserPolicy;
import com.ticket.user.application.TicketUserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 购票人管理：列表只返回脱敏证件号；内部接口才返回解密后的明文。
 */
@Service
public class TicketUserServiceImpl implements TicketUserService {

    private final TicketUserRepository ticketUserRepository;

    public TicketUserServiceImpl(TicketUserRepository ticketUserRepository) {
        this.ticketUserRepository = ticketUserRepository;
    }

    @Override
    public List<TicketUser> listMine() {
        return ticketUserRepository.listByUserId(UserContext.requireUserId());
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public TicketUser create(CreateTicketUserCommand command) {
        Long userId = UserContext.requireUserId();
        int currentCount = ticketUserRepository.countByUserId(userId);
        if (!TicketUserPolicy.canAddMore(currentCount)) {
            throw new BusinessException(ResultCode.CONFLICT,
                    "最多只能添加 " + TicketUserPolicy.MAX_COUNT + " 个购票人，请先删除不再使用的购票人");
        }

        String idNumber = command.idNumber().trim();
        TicketUser ticketUser = new TicketUser(
                SnowflakeIdGenerator.getInstance().nextId(),
                userId,
                command.name().trim(),
                command.idType(),
                idNumber,
                IdNumberMasker.mask(idNumber),
                command.mobile() == null ? "" : command.mobile().trim());
        ticketUserRepository.save(ticketUser);
        return ticketUser;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public void delete(Long id) {
        Long userId = UserContext.requireUserId();
        int affected = ticketUserRepository.deleteByIdAndUserId(id, userId);
        if (affected == 0) {
            throw new BusinessException(ResultCode.TICKET_USER_NOT_FOUND, "购票人不存在或不属于当前用户");
        }
    }

    /** 内部接口：下单需要完整证件号做快照，因此这里返回明文 */
    @Override
    public TicketUser getById(Long id) {
        return ticketUserRepository.findById(id).
                orElseThrow(() -> new NotFoundException(ResultCode.TICKET_USER_NOT_FOUND));
    }

    /** 内部接口：按用户查询全部购票人（订单服务校验归属） */
    @Override
    public List<TicketUser> listByUserId(Long userId) {
        return ticketUserRepository.listByUserId(userId);
    }
}
