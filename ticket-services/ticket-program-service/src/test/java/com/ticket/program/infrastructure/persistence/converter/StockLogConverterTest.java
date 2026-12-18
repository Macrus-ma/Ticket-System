package com.ticket.program.infrastructure.persistence.converter;

import com.ticket.program.domain.model.StockLog;
import com.ticket.program.infrastructure.persistence.po.StockLogPO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class StockLogConverterTest {

    private final StockLogConverter converter = Mappers.getMapper(StockLogConverter.class);

    @Test
    @DisplayName("写库映射保留快照字段，新增审计字段留给 MyBatis-Plus 自动填充")
    void mapsStockSnapshotAndLeavesInsertAuditFieldsForMyBatisPlus() {
        LocalDateTime createdAt = LocalDateTime.of(2026, 12, 12, 10, 30);
        LocalDateTime showTime = createdAt.plusDays(1);
        StockLog log = new StockLog(1L, "202612120001", "202612120001:1", 2L, 3L, 4, StockLog.TYPE_DEDUCT, 15,
                "SPECIFIC", "A-01,A-02,A-03,A-04", createdAt, 5L, showTime, "看台票", new BigDecimal("180.00"));

        StockLogPO po = converter.toPO(log);

        assertThat(po.getCreateTime()).isNull();
        assertThat(po.getUpdateTime()).isNull();
        assertThat(po.getDeleted()).isNull();
        assertThat(po.getShowTimeId()).isEqualTo(5L);
        assertThat(po.getUnitPrice()).isEqualByComparingTo("180.00");

        po.setCreateTime(createdAt);
        assertThat(converter.toDomain(po)).isEqualTo(log);
    }

    @Test
    @DisplayName("兼容历史行：缺少场次与票价快照时对应字段为空")
    void readsLegacyRowsWithMissingShowAndPriceSnapshot() {
        StockLogPO po = new StockLogPO();
        po.setId(1L);
        po.setOrderNumber("202612120002");
        po.setOperationId("202612120002:2");
        po.setType(StockLog.TYPE_RELEASE);
        po.setCreateTime(LocalDateTime.of(2026, 12, 11, 10, 30));

        StockLog log = converter.toDomain(po);

        assertThat(log.orderNumber()).isEqualTo("202612120002");
        assertThat(log.type()).isEqualTo(StockLog.TYPE_RELEASE);
        assertThat(log.createTime()).isEqualTo(po.getCreateTime());
        assertThat(log.showTimeId()).isNull();
        assertThat(log.showTime()).isNull();
        assertThat(log.categoryName()).isNull();
        assertThat(log.unitPrice()).isNull();
    }
}
