package com.ticket.trade.repository.ticket;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.trade.entity.ticket.QuotaHolder;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 实名限购额度仓储：占位记录与两个维度的原子计数。
 */
public interface QuotaRepository extends IService<QuotaHolder> {

    List<QuotaHolder> findByOrderNumber(String orderNumber);

    /** 账号维度增加用量，超过 limit 返回 false 且不修改数据 */
    boolean increaseAccountUsage(Long showTimeId, Long userId, int quantity, int limit);

    void decreaseAccountUsage(Long showTimeId, Long userId, int quantity);

    /** 证件维度增加用量，超过 limit 返回 false 且不修改数据 */
    boolean increaseIdentityUsage(Long showTimeId, String idHash, int quantity, int limit);

    void decreaseIdentityUsage(Long showTimeId, String idHash, int quantity);

    /** 仅当当前状态为 fromState 时更新为 toState，成功返回 true；用于释放/确认的并发幂等 */
    boolean transitionState(Long holderId, int fromState, int toState);

    /** 付费成功后强制把占位置为已确认（即使曾被过期回收），配合额度重新计入使用 */
    void forceConfirmed(Long holderId);

    /** 某证件的占用记录在窗口内关联到的不同账号数（包含已释放记录与当前账号），用于识别黄牛关联 */
    int countDistinctUsersByIdHashSince(String idHash, Long currentUserId, LocalDateTime since);

    /** 过期仍处于 HELD 的订单号（去重），供过期回收任务处理 */
    List<String> findExpiredHeldOrderNumbers(LocalDateTime now, int limit);

    int accountUsage(Long showTimeId, Long userId);

    int identityUsage(Long showTimeId, String idHash);

    /** 已确认占位迁移到目标场次，返回是否命中（并发/状态变化时 false） */
    boolean migrateHolderShowTime(Long holderId, Long fromShowTimeId, Long toShowTimeId);
}
