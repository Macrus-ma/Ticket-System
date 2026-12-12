package com.ticket.program.application;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.program.application.command.TicketCategoryCommand;
import com.ticket.program.domain.model.TicketCategory;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

final class TicketCategoryFactory {

    private static final int CATEGORY_STATUS_ON_SALE = 1;
    private static final int CATEGORY_STATUS_OFF_SALE = 0;

    private TicketCategoryFactory() {
    }

    static List<TicketCategory> build(Long programId, Long showTimeId, List<TicketCategoryCommand> commands) {
        List<TicketCategory> categories = new ArrayList<>(commands.size());
        for (TicketCategoryCommand command : commands) {
            if (command == null || !StringUtils.hasText(command.name())) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "票档名称不能为空");
            }
            if (command.price() == null || command.price().compareTo(BigDecimal.ZERO) <= 0) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "票档价格必须大于 0");
            }
            if (command.totalStock() == null || command.totalStock() < 0) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "票档总库存不能小于 0");
            }
            int totalStock = command.totalStock();
            int remainStock = command.remainStock() == null ? totalStock : command.remainStock();
            if (remainStock < 0 || remainStock > totalStock) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "票档余量必须在 0~总库存之间");
            }
            int status = command.status() == null ? CATEGORY_STATUS_ON_SALE : command.status();
            if (status != CATEGORY_STATUS_ON_SALE && status != CATEGORY_STATUS_OFF_SALE) {
                throw new BusinessException(ResultCode.PARAM_INVALID, "票档状态只支持 1 在售 / 0 停售");
            }
            categories.add(new TicketCategory(
                    SnowflakeIdGenerator.getInstance().nextId(),
                    programId,
                    command.name().trim(),
                    command.price(),
                    totalStock,
                    remainStock,
                    0,
                    status,
                    showTimeId
            ));
        }
        return categories;
    }

}
