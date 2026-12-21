package com.ticket.trade.entity.ticket;

import com.baomidou.mybatisplus.annotation.TableName;
import com.ticket.common.mybatis.domain.BasePO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 电子票领域模型。票码是入场唯一凭据，证件号只保留后 4 位与带密钥哈希。
 * 改签会更新当前场次/票档/座位快照与 changeCount；状态 1可入场 2已核销 3退款中 4已退款。
 */
@Getter
@Setter
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@TableName("d_ticket")
public class Ticket extends BasePO {

    private String ticketCode;
    private String orderNumber;
    private Long ticketUserId;
    private Long userId;
    private Long programId;
    private Long showTimeId;
    private Long categoryId;
    @Builder.Default
    private String categoryName = "";
    @Builder.Default
    private String programTitle = "";
    @Builder.Default
    private String venueName = "";
    private LocalDateTime showTime;
    private String seatNo;
    @Builder.Default
    private String seatInfo = "";
    private BigDecimal price;
    @Builder.Default
    private String holderName = "";
    @Builder.Default
    private Integer idType = 1;
    @Builder.Default
    private String idLast4 = "";
    private String idHash;
    private Integer status;
    @Builder.Default
    private Integer changeCount = 0;
    private LocalDateTime issuedAt;
    private LocalDateTime usedAt;
    private LocalDateTime refundedAt;

    public static final int STATUS_VALID = 1;
    public static final int STATUS_USED = 2;
    public static final int STATUS_REFUNDING = 3;
    public static final int STATUS_REFUNDED = 4;
    public static final int STATUS_CHANGING = 5;

    public static String statusDescription(Integer status) {
        if (status == null) {
            return "未知状态";
        }
        return switch (status) {
            case STATUS_VALID -> "可入场";
            case STATUS_USED -> "已核销";
            case STATUS_REFUNDING -> "退款中";
            case STATUS_REFUNDED -> "已退款";
            case STATUS_CHANGING -> "改签处理中";
            default -> "未知状态";
        };
    }
}
