package com.ticket.admin.application;

/**
 * 一条监控告警事件。
 * <p>
 * 只在实例状态发生“变化”时产生（首次发现非 UP、或从非 UP 恢复到 UP），
 * 持续异常不会重复产生，避免告警风暴。
 * </p>
 *
 * @param timestamp  事件产生时的巡检时间（毫秒时间戳）
 * @param time       便于页面直接展示的格式化时间
 * @param serviceId  所属服务名
 * @param instanceId 实例 ID
 * @param type       DOWN=进入异常，RECOVERY=恢复
 * @param message    可直接推送 webhook / 展示的告警文案
 */
public record AlertEvent(long timestamp, String time, String serviceId, String instanceId,
                         Type type, String message) {

    /** 事件类型：DOWN 覆盖 UP→非 UP 以及首次观察即非 UP；RECOVERY 只覆盖非 UP→UP */
    public enum Type {
        DOWN, RECOVERY
    }
}
