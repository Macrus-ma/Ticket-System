package com.ticket.api.program.enums;

/**
 * 选座模式。NONE 表示不选座（按票档余票下单），SPECIFIC 表示指定座位，AUTO 表示由服务端自动配座。
 */
public enum SeatMode {

    /** 不选座：沿用票档库存扣减逻辑 */
    NONE,
    /** 指定座位：客户端提交座位号列表 */
    SPECIFIC,
    /** 自动配座：服务端从未售座位中优先选择同排连续座位 */
    AUTO
}
