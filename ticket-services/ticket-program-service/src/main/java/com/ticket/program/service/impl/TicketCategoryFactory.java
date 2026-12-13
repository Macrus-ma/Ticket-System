package com.ticket.program.service.impl;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.program.application.command.TicketCategoryCommand;
import com.ticket.program.application.converter.ProgramWriteConverter;
import com.ticket.program.domain.model.TicketCategory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
final class TicketCategoryFactory {

    private static final int CATEGORY_STATUS_ON_SALE = 1;
    private static final int CATEGORY_STATUS_OFF_SALE = 0;

    private final ProgramWriteConverter converter;

    TicketCategoryFactory(ProgramWriteConverter converter) {
        this.converter = converter;
    }

    List<TicketCategory> build(Long programId, Long showTimeId, List<TicketCategoryCommand> commands) {
        List<TicketCategory> categories = new ArrayList<>(commands.size());
        for (TicketCategoryCommand command : commands) {
            int totalStock = command.totalStock();
            int remainStock = command.remainStock() == null ? totalStock : command.remainStock();
            if (remainStock > totalStock) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "票档余量必须在 0~总库存之间");
            }
            int status = command.status() == null ? CATEGORY_STATUS_ON_SALE : command.status();
            if (status != CATEGORY_STATUS_ON_SALE && status != CATEGORY_STATUS_OFF_SALE) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "票档状态只支持 1 在售 / 0 停售");
            }
            categories.add(converter.createCategory(command, SnowflakeIdGenerator.getInstance().nextId(),
                    programId, showTimeId, remainStock, status));
        }
        return categories;
    }
}
