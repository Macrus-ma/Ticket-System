package com.ticket.program.service.impl;

import com.ticket.api.program.dto.StockDeductRequest;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.program.dto.StockDeductOutcome;
import com.ticket.program.entity.Program;
import com.ticket.program.entity.ProgramShowTime;
import com.ticket.program.entity.StockLog;
import com.ticket.program.entity.TicketCategory;
import com.ticket.program.mapper.StockReservationMapper;
import com.ticket.program.repository.StockLogRepository;
import com.ticket.program.repository.TicketCategoryRepository;
import com.ticket.program.service.StockBatchDeductionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class StockBatchDeductionServiceImpl implements StockBatchDeductionService {

    private final StockInventory inventory;
    private final TicketCategoryRepository ticketCategoryRepository;
    private final StockLogRepository stockLogRepository;
    private final StockReservationMapper stockReservationMapper;
    private final ShowTimeResolver showTimes;

    /**
     * 同一票档的无座库存批量扣减。一次事务只锁一次票档行，把多个订单的余量扣减合并成一条 UPDATE，
     * 每条订单仍独立校验幂等、写库存流水并返回结果；单条业务失败不抛异常，只有事务级失败才抛异常回滚。
     * <p>调用方必须保证 requests 中订单号不重复；批量事务按订单号排序锁定库存行，避免与单笔请求或另一批请求死锁。</p>
     */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<StockDeductOutcome> deductBatch(List<StockDeductRequest> requests, SeatMode mode) {
        if (mode != SeatMode.NONE) {
            throw new IllegalArgumentException("批量库存扣减只支持无座订单");
        }
        if (requests.isEmpty()) {
            return List.of();
        }
        Long categoryId = requests.getFirst().categoryId();
        if (requests.stream().anyMatch(request -> !Objects.equals(request.categoryId(), categoryId))) {
            throw new IllegalArgumentException("批量库存扣减的票档必须一致");
        }

        List<String> orderNumbers = requests.stream().map(StockDeductRequest::orderNumber).sorted().toList();
        stockReservationMapper.lockBatch(orderNumbers);
        Set<String> released = new HashSet<>(stockReservationMapper.findReleased(orderNumbers));

        List<String> operationIds = new ArrayList<>(requests.size() * 2);
        for (StockDeductRequest request : requests) {
            operationIds.add(inventory.legacyOperation(request.orderNumber(), StockLog.TYPE_DEDUCT));
            operationIds.add(inventory.legacyOperation(request.orderNumber(), StockLog.TYPE_RELEASE));
        }
        Map<String, StockLog> existingLogs = new HashMap<>();
        for (StockLog log : stockLogRepository.findByOperationIds(operationIds)) {
            existingLogs.put(log.operationId(), log);
        }

        StockDeductOutcome[] outcomes = new StockDeductOutcome[requests.size()];
        List<PendingBatchItem> pending = new ArrayList<>();
        for (int index = 0; index < requests.size(); index++) {
            StockDeductRequest request = requests.get(index);
            String number = request.orderNumber();
            String releaseOperation = inventory.legacyOperation(number, StockLog.TYPE_RELEASE);
            if (released.contains(number) || existingLogs.containsKey(releaseOperation)) {
                outcomes[index] = StockDeductOutcome.failure(ResultCode.CONFLICT.getCode(), "该订单的库存已经释放");
                continue;
            }
            StockLog previous = existingLogs.get(inventory.legacyOperation(number, StockLog.TYPE_DEDUCT));
            if (previous != null) {
                try {
                    outcomes[index] = StockDeductOutcome.success(inventory.replay(previous, request, mode));
                } catch (BusinessException e) {
                    outcomes[index] = StockDeductOutcome.failure(e.getCode(), e.getMessage());
                }
                continue;
            }
            pending.add(new PendingBatchItem(index, request));
        }

        List<CandidateBatchItem> candidates = resolveCandidates(pending, outcomes);
        if (candidates.isEmpty()) {
            return Arrays.asList(outcomes);
        }

        TicketCategory category = ticketCategoryRepository.findByIdForUpdate(categoryId).orElse(null);
        if (category == null) {
            for (CandidateBatchItem candidate : candidates) {
                outcomes[candidate.index()] = StockDeductOutcome.failure(
                        ResultCode.PROGRAM_NOT_FOUND.getCode(), "票档不存在");
            }
        } else {
            allocateBatch(category, candidates, outcomes, mode);
        }
        return Arrays.asList(outcomes);
    }

    /** 锁定热点票档前批内复用节目和场次，单个无效订单不阻塞其他订单。 */
    private List<CandidateBatchItem> resolveCandidates(List<PendingBatchItem> pending,
                                                       StockDeductOutcome[] outcomes) {
        Map<Long, Program> programsById = new HashMap<>();
        Map<String, ProgramShowTime> shows = new HashMap<>();
        List<CandidateBatchItem> candidates = new ArrayList<>();
        for (PendingBatchItem item : pending) {
            StockDeductRequest request = item.request();
            try {
                Program program = programsById.computeIfAbsent(request.programId(), inventory::requireProgram);
                String showKey = request.programId() + ":" + request.showTimeId();
                ProgramShowTime show = shows.computeIfAbsent(showKey,
                        key -> showTimes.resolve(program.id(), request.showTimeId()));
                candidates.add(new CandidateBatchItem(item.index(), request, program, show));
            } catch (BusinessException e) {
                outcomes[item.index()] = StockDeductOutcome.failure(e.getCode(), e.getMessage());
            }
        }
        return candidates;
    }

    private void allocateBatch(TicketCategory category, List<CandidateBatchItem> candidates,
                               StockDeductOutcome[] outcomes, SeatMode mode) {
        int remain = category.remainStock() == null ? 0 : category.remainStock();
        int allocatedTotal = 0;
        List<CandidateBatchItem> allocated = new ArrayList<>();
        for (CandidateBatchItem candidate : candidates) {
            try {
                inventory.verifySale(category, candidate.program(), candidate.show());
            } catch (BusinessException e) {
                outcomes[candidate.index()] = StockDeductOutcome.failure(e.getCode(), e.getMessage());
                continue;
            }
            int quantity = candidate.request().quantity();
            if (remain < quantity) {
                outcomes[candidate.index()] = StockDeductOutcome.failure(
                        ResultCode.STOCK_NOT_ENOUGH.getCode(), ResultCode.STOCK_NOT_ENOUGH.getMessage());
                continue;
            }
            remain -= quantity;
            allocatedTotal += quantity;
            allocated.add(candidate);
        }
        if (allocatedTotal == 0) {
            return;
        }
        if (ticketCategoryRepository.deductStock(category.id(), allocatedTotal) == 0) {
            throw new IllegalStateException("批量扣减库存失败，票档余量在锁定后发生变化");
        }
        int allocatedRemain = category.remainStock();
        List<StockLog> newLogs = new ArrayList<>(allocated.size());
        for (CandidateBatchItem candidate : allocated) {
            int remainingAfter = allocatedRemain - candidate.request().quantity();
            StockLog log = new StockLog(SnowflakeIdGenerator.getInstance().nextId(), candidate.request().orderNumber(),
                    inventory.legacyOperation(candidate.request().orderNumber(), StockLog.TYPE_DEDUCT),
                    category.programId(), category.id(), candidate.request().quantity(), StockLog.TYPE_DEDUCT,
                    remainingAfter, mode.name(), "", null, candidate.show().id(), candidate.show().showTime(),
                    category.name(), category.price());
            newLogs.add(log);
            outcomes[candidate.index()] = StockDeductOutcome.success(inventory.result(log, mode, List.of()));
            allocatedRemain = remainingAfter;
        }
        // 仍在票档行锁事务内，但把逐单 INSERT 合并为一条多值 INSERT，显著缩短锁持有时间。
        stockLogRepository.insertAll(newLogs);
    }

    private record PendingBatchItem(int index, StockDeductRequest request) {
    }

    private record CandidateBatchItem(int index, StockDeductRequest request, Program program, ProgramShowTime show) {
    }
}
