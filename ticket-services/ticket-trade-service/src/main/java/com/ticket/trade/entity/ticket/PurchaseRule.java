package com.ticket.trade.entity.ticket;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 节目级购票/核销规则覆盖；空值表示使用全局默认。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_ticket_purchase_rule")
public class PurchaseRule {

    @TableId(value = "program_id", type = IdType.INPUT)
    private Long programId;
    private Integer maxPerAccount;
    private Integer maxPerId;
    private Integer verifyEarlyMinutes;
    private Integer verifyLateMinutes;
}
