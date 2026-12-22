package com.ticket.user.service.impl.account;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.exception.NotFoundException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.user.dto.command.account.CreateTicketUserCommand;
import com.ticket.user.entity.account.TicketUser;
import com.ticket.user.repository.account.TicketUserRepository;
import com.ticket.user.rule.account.IdNumberMasker;
import com.ticket.user.rule.account.TicketUserPolicy;
import com.ticket.user.service.account.TicketUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 购票人管理：列表只返回脱敏证件号；内部接口才返回解密后的明文。
 */
@Service
@RequiredArgsConstructor
public class TicketUserServiceImpl implements TicketUserService {

    private final TicketUserRepository ticketUserRepository;

    @Override
    public List<TicketUser> listMine() {
        return ticketUserRepository.listByUserId(UserContext.requireUserId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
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

    @Override
    @Transactional(rollbackFor = Exception.class)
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

    @Override
    public List<TicketUser> listSelected(Long userId, List<Long> ids) {
        if (new HashSet<>(ids).size() != ids.size()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "购票人不能重复");
        }
        Map<Long, TicketUser> selected = ticketUserRepository.listByUserIdAndIds(userId, ids).stream().
                collect(Collectors.toMap(TicketUser::id, Function.identity()));
        if (selected.size() != ids.size()) {
            throw new BusinessException(ResultCode.TICKET_USER_NOT_FOUND, "购票人不存在或不属于当前用户");
        }

        // SQL IN 不保证返回顺序，出票时必须按下单顺序绑定座位。
        return ids.stream().map(selected::get).toList();
    }

    /** 内部接口：供 Agent 展示可选购票人。 */
    @Override
    public List<TicketUser> listByUserId(Long userId) {
        return ticketUserRepository.listByUserId(userId);
    }
}
