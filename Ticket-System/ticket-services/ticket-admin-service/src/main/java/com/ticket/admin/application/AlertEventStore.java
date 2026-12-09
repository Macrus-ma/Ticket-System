package com.ticket.admin.application;

import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * 告警事件内存存储：既给页面提供“最近告警列表”，也给巡检任务提供“待推送事件”。
 * <p>
 * 为什么分两个队列：页面刷新（读快照过期时也会触发巡检）和定时巡检都可能产生事件，
 * 只把事件记到列表里会让定时任务拿不到“这一轮新产生的事件”，从而漏推 webhook。
 * 因此新事件先进入 pending，由巡检任务原子取走并推送；recent 则保留最近
 * {@link #MAX_RETAINED_EVENTS} 条供 /alerts 查询。重启即失，属可接受的取舍。
 * </p>
 */
@Component
public class AlertEventStore {

    /** 内存里最多保留的告警条数（页面展示与待推送共用同一上限） */
    public static final int MAX_RETAINED_EVENTS = 200;

    /** 最近告警，最新的在最前面，供 /alerts 接口直接返回 */
    private final ArrayDeque<AlertEvent> recent = new ArrayDeque<>();

    /** 尚未被巡检任务取走推送的事件 */
    private final ArrayDeque<AlertEvent> pending = new ArrayDeque<>();

    /** 记录本轮状态机产生的事件；没有事件时什么都不做 */
    public synchronized void record(List<AlertEvent> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        for (AlertEvent event : events) {
            if (event == null) {
                continue;
            }
            recent.addFirst(event);
            while (recent.size() > MAX_RETAINED_EVENTS) {
                recent.removeLast();
            }
            pending.addLast(event);
            // 极端情况下（长时间没有巡检任务消费）只保留最近的事件，宁可漏推也不无限占用内存
            while (pending.size() > MAX_RETAINED_EVENTS) {
                pending.removeFirst();
            }
        }
    }

    /** 取走并清空待推送事件；巡检任务每轮调用一次 */
    public synchronized List<AlertEvent> drainPending() {
        if (pending.isEmpty()) {
            return List.of();
        }
        List<AlertEvent> drained = new ArrayList<>(pending);
        pending.clear();
        return drained;
    }

    /** 最近告警（最新在前），limit 会被限制在 1 ~ MAX_RETAINED_EVENTS */
    public synchronized List<AlertEvent> recent(int limit) {
        int max = Math.max(1, Math.min(limit, MAX_RETAINED_EVENTS));
        List<AlertEvent> result = new ArrayList<>(Math.min(max, recent.size()));
        for (AlertEvent event : recent) {
            if (result.size() >= max) {
                break;
            }
            result.add(event);
        }
        return result;
    }
}
