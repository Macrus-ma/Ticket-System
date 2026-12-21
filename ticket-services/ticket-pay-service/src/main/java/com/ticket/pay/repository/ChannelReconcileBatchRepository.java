package com.ticket.pay.repository;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.pay.entity.ChannelReconcileBatch;

import java.util.List;
import java.util.Optional;

public interface ChannelReconcileBatchRepository extends IService<ChannelReconcileBatch> {

    Optional<ChannelReconcileBatch> findBatchByNo(String batchNo);

    List<ChannelReconcileBatch> findRecentBatches(int limit);
}
