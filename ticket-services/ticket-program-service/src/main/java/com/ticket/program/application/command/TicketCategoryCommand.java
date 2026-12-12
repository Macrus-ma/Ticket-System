package com.ticket.program.application.command;

import java.math.BigDecimal;

/**
 * 新增节目时携带的票档命令。库存初始化仍然懒加载，这里只落基础信息与总/余量。
 */
public record TicketCategoryCommand(
        String name,
        BigDecimal price,
        Integer totalStock,
        Integer remainStock,
        Integer status
) {
}
