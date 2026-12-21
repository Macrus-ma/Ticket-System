package com.ticket.pay.repository;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.pay.entity.ChannelReconcileFinding;

import java.util.List;

public interface ChannelReconcileFindingRepository extends IService<ChannelReconcileFinding> {

    List<ChannelReconcileFinding> findFindings(String batchNo, int limit);
}
