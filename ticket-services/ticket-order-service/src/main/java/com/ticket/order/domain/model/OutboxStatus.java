package com.ticket.order.domain.model;

/**
 * 下单事件发件箱（outbox）状态。
 * <p>
 * 异步落单走 {@link #PENDING} → {@link #SENT} → {@link #CONSUMED}；
 * 本地落单订单已提交，走 {@link #LOCAL_PENDING} → {@link #CONSUMED}，无需消费者再次落库。
 * 投递失败重试耗尽或超过最大存活时间进入 {@link #DEAD}。
 * 落库用数字编码，便于运维 SQL 直接按状态统计，也不受枚举声明顺序变化影响。
 * </p>
 */
public enum OutboxStatus {

    /** 已写入发件箱、尚未成功投递（进程崩溃、broker 不可达时会停留在此状态） */
    PENDING(0),

    /** 已投递到 broker，等待消费者落库 */
    SENT(1),

    /** 消费者已落库（正常落单或积压判废落单都算消费完成） */
    CONSUMED(2),

    /** 重试耗尽或超时未落单：库存与幂等键已补偿，事件不再重投 */
    DEAD(3),

    /** 订单已在请求线程本地落单：巡检只需投递 Kafka 事件，成功后可直接确认消费 */
    LOCAL_PENDING(4);

    private final int code;

    OutboxStatus(int code) {
        this.code = code;
    }

    public int getCode() {
        return code;
    }

    public static OutboxStatus of(int code) {
        for (OutboxStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知的发件箱状态: " + code);
    }
}
