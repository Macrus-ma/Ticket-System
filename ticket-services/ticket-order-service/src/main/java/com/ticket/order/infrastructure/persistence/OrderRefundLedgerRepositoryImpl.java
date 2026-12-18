package com.ticket.order.infrastructure.persistence;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.order.domain.model.OrderRefundLedger;
import com.ticket.order.domain.repository.OrderRefundLedgerRepository;
import com.ticket.order.infrastructure.persistence.mapper.OrderRefundLedgerMapper;
import com.ticket.order.infrastructure.persistence.po.OrderRefundLedgerPO;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class OrderRefundLedgerRepositoryImpl implements OrderRefundLedgerRepository {

    private final OrderRefundLedgerMapper ledgers;

    public OrderRefundLedgerRepositoryImpl(OrderRefundLedgerMapper ledgers) {
        this.ledgers = ledgers;
    }

    @Override
    public Optional<OrderRefundLedger> findByTicketRefundNo(String ticketRefundNo) {
        return Optional.ofNullable(ledgers.selectOne(Wrappers.<OrderRefundLedgerPO>lambdaQuery().
                        eq(OrderRefundLedgerPO::getTicketRefundNo, ticketRefundNo))).
                map(this::toDomain);
    }

    @Override
    public void insert(OrderRefundLedger ledger) {
        OrderRefundLedgerPO po = new OrderRefundLedgerPO();
        po.setId(ledger.id() == null ? SnowflakeIdGenerator.getInstance().nextId() : ledger.id());
        po.setOrderNumber(ledger.orderNumber());
        po.setTicketRefundNo(ledger.ticketRefundNo());
        po.setTicketId(ledger.ticketId());
        po.setTicketCode(ledger.ticketCode());
        po.setRefundAmount(ledger.refundAmount());
        po.setFeeAmount(ledger.feeAmount());
        po.setRefundedAt(ledger.refundedAt());
        ledgers.insert(po);
    }

    private OrderRefundLedger toDomain(OrderRefundLedgerPO po) {
        return new OrderRefundLedger(po.getId(), po.getOrderNumber(), po.getTicketRefundNo(), po.getTicketId(),
                po.getTicketCode(), po.getRefundAmount(), po.getFeeAmount(), po.getRefundedAt(),
                po.getCreateTime());
    }
}
