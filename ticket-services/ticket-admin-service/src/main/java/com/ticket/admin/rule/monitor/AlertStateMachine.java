package com.ticket.admin.rule.monitor;

import com.ticket.admin.dto.monitor.AlertEvent;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 告警状态机：把“每轮巡检的实例状态集合”转换成“需要发送的告警事件”。
 * <p>
 * 设计成纯 Java 类、不依赖 Spring，是为了能用普通 JUnit 覆盖全部状态迁移；
 * 告警逻辑最怕“发多了”或“该发不发”，放在框架外更容易测准。
 * </p>
 *
 * <p>语义（与需求一致）：</p>
 * <ul>
 *   <li>UP → 非 UP：发一条 DOWN；</li>
 *   <li>首次观察到的实例就是非 UP：也发一条 DOWN（新实例上线即异常要能报出来）；</li>
 *   <li>非 UP → UP：发一条 RECOVERY，并带上本轮异常持续时长；</li>
 *   <li>持续非 UP / 持续 UP：不发；</li>
 *   <li>实例从注册中心消失：不发任何事件（否则会被误报成恢复），连续缺席 {@code absenceTolerance}
 *       轮后清理状态，避免 Map 无限增长；重新注册时按新实例重新判定。</li>
 * </ul>
 *
 * <p>线程安全：方法整体加锁，实例状态只在本类内部维护，调用方无需额外同步。</p>
 */
public final class AlertStateMachine {

    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private static final String STATUS_UP = "UP";

    private static final String STATUS_UNKNOWN = "UNKNOWN";

    /**
     * 判定所需的实例快照。
     *
     * @param detail 实例详情（如 actuator 不可达原因），只用于拼接告警文案
     */
    public record InstanceSnapshot(String serviceId, String instanceId, String status, String detail) {
    }

    /** 连续缺席多少轮后清理状态；小于 1 时按 1 处理 */
    private final int absenceTolerance;

    /** instanceKey -> 最近一次观察到的状态 */
    private final Map<String, String> lastStatus = new HashMap<>();

    /** instanceKey -> 连续缺席轮数（只对“上轮还出现过”的实例有意义） */
    private final Map<String, Integer> missedRounds = new HashMap<>();

    /** instanceKey -> 进入异常的时间戳，用于恢复事件里计算不可用时长 */
    private final Map<String, Long> downSince = new HashMap<>();

    public AlertStateMachine(int absenceTolerance) {
        this.absenceTolerance = Math.max(absenceTolerance, 1);
    }

    public AlertStateMachine(int absenceTolerance, State previous) {
        this(absenceTolerance);
        lastStatus.putAll(previous.lastStatus());
        missedRounds.putAll(previous.missedRounds());
        downSince.putAll(previous.downSince());
    }

    public record State(Map<String, String> lastStatus, Map<String, Integer> missedRounds, Map<String, Long> downSince) {
        public static State empty() {
            return new State(Map.of(), Map.of(), Map.of());
        }
    }

    public State state() {
        return new State(Map.copyOf(lastStatus), Map.copyOf(missedRounds), Map.copyOf(downSince));
    }

    /**
     * 处理一轮巡检结果。
     *
     * @param current   本轮从注册中心看到的实例及其状态（顺序无关，内部按 serviceId+instanceId 排序保证结果稳定）
     * @param timestamp 本轮巡检时间（毫秒），会写入事件并用于计算持续时长
     * @return 本轮需要发送的事件；没有状态变化时返回空列表（调用方据此决定是否推送 webhook / 打日志）
     */
    public synchronized List<AlertEvent> evaluate(Collection<InstanceSnapshot> current, long timestamp) {
        Map<String, InstanceSnapshot> present = new TreeMap<>();
        if (current != null) {
            for (InstanceSnapshot snapshot : current) {
                if (snapshot == null || snapshot.serviceId() == null || snapshot.serviceId().isBlank()) {
                    continue;
                }
                present.put(keyOf(snapshot.serviceId(), snapshot.instanceId()), snapshot);
            }
        }

        List<AlertEvent> events = new ArrayList<>();
        for (Map.Entry<String, InstanceSnapshot> entry : present.entrySet()) {
            String key = entry.getKey();
            InstanceSnapshot snapshot = entry.getValue();
            missedRounds.remove(key);

            String previous = lastStatus.get(key);
            String status = normalizeStatus(snapshot.status());
            boolean currentlyUp = STATUS_UP.equals(status);

            if (previous == null) {
                // 新实例：只有首次观察就是非 UP 才报 DOWN，正常上线不打扰
                if (!currentlyUp) {
                    events.add(downEvent(snapshot, status, timestamp));
                    downSince.put(key, timestamp);
                }
            } else if (STATUS_UP.equals(previous) && !currentlyUp) {
                events.add(downEvent(snapshot, status, timestamp));
                downSince.put(key, timestamp);
            } else if (!STATUS_UP.equals(previous) && currentlyUp) {
                events.add(recoveryEvent(snapshot, previous, timestamp, downSince.get(key)));
                downSince.remove(key);
            }
            lastStatus.put(key, status);
        }

        // 本轮未出现的实例：不发事件（实例下线不等于恢复），只累计缺席次数，达到阈值后清理，
        // 既不误报恢复，也避免注册中心里已消失的实例长期占用内存。
        Iterator<String> tracked = lastStatus.keySet().iterator();
        while (tracked.hasNext()) {
            String key = tracked.next();
            if (present.containsKey(key)) {
                continue;
            }
            int missed = missedRounds.merge(key, 1, Integer::sum);
            if (missed >= absenceTolerance) {
                tracked.remove();
                missedRounds.remove(key);
                downSince.remove(key);
            }
        }
        return events;
    }

    /**
     * 当前仍在跟踪的实例数，仅供单测观察状态清理；生产代码不需要调用。
     */
    public synchronized int trackedInstanceCount() {
        return lastStatus.size();
    }

    private AlertEvent downEvent(InstanceSnapshot snapshot, String status, long timestamp) {
        String detail = snapshot.detail();
        String message = String.format("%s 实例 %s 状态异常：%s%s",
                snapshot.serviceId(), displayInstanceId(snapshot.instanceId()), status,
                (detail == null || detail.isBlank()) ? "" : "（" + detail + "）");
        return new AlertEvent(timestamp, formatTime(timestamp), snapshot.serviceId(), snapshot.instanceId(),
                AlertEvent.Type.DOWN, message);
    }

    private AlertEvent recoveryEvent(InstanceSnapshot snapshot, String previousStatus,
                                     long timestamp, Long downSinceTimestamp) {
        // downSince 缺失说明状态机上轮没见过该实例进入异常（如刚重启），此时不编造时长
        String duration = downSinceTimestamp == null
                ? "未知"
                : formatDuration(Math.max(0, timestamp - downSinceTimestamp) / 1000);
        String message = String.format("%s 实例 %s 已恢复：%s → UP，异常持续约 %s",
                snapshot.serviceId(), displayInstanceId(snapshot.instanceId()), previousStatus, duration);
        return new AlertEvent(timestamp, formatTime(timestamp), snapshot.serviceId(), snapshot.instanceId(),
                AlertEvent.Type.RECOVERY, message);
    }

    private static String keyOf(String serviceId, String instanceId) {
        return serviceId + "|" + (instanceId == null || instanceId.isBlank() ? "unknown" : instanceId);
    }

    private static String normalizeStatus(String status) {
        return status == null || status.isBlank() ? STATUS_UNKNOWN : status;
    }

    private static String displayInstanceId(String instanceId) {
        return instanceId == null || instanceId.isBlank() ? "unknown" : instanceId;
    }

    private static String formatTime(long timestamp) {
        return TIME_FORMATTER.format(Instant.ofEpochMilli(timestamp));
    }

    private static String formatDuration(long seconds) {
        if (seconds < 60) {
            return seconds + " 秒";
        }
        long minutes = seconds / 60;
        if (minutes < 60) {
            return minutes + " 分 " + (seconds % 60) + " 秒";
        }
        return (minutes / 60) + " 小时 " + (minutes % 60) + " 分";
    }
}
